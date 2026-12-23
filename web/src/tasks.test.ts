import assert from 'node:assert/strict';
import test from 'node:test';
import { readFileSync } from 'node:fs';
import { ApiError } from './api.ts';
import { createPoller } from './polling.ts';
import {
  createJob,
  getJob,
  getJobs,
  getModules,
  getWorkers,
  jobSubmission,
  submissionError,
  validateJob,
} from './tasks.ts';
import type { Job, JobDraft } from './tasks.ts';
const draft: JobDraft = { steps: '1001', parts: '3', maxWorkers: '1', nodeIds: ['node-a'] };
const valid = () => validateJob(draft, ['node-a']).value!;
const fixture = (name: string): Job =>
  JSON.parse(readFileSync(`../docs/examples/task-job-${name}.json`, 'utf8'));

test('strict integers reject fractions, scientific notation, rounding and overflow', () => {
  for (const steps of [
    '',
    '0',
    '-1',
    '1.1',
    '1e3',
    'NaN',
    'Infinity',
    '1000000001',
    '9007199254740993',
    '3,5',
    '+2',
  ]) {
    const result = validateJob({ ...draft, steps }, ['node-a']);
    assert.ok(result.errors.steps, steps);
    assert.equal(result.value, undefined);
  }
  assert.equal(
    validateJob({ ...draft, steps: ' 1000000000 ', parts: '128' }, ['node-a']).value?.steps,
    1e9,
  );
  assert.equal(validateJob({ ...draft, steps: '1', parts: '1' }, ['node-a']).value?.parts, 1);
});
test('K cannot exceed N or 128, with no silent coercion', () => {
  for (const [steps, parts] of [
    ['3', '4'],
    ['1000', '129'],
    ['10', '1.5'],
    ['10', '0'],
    ['10', '2e0'],
  ])
    assert.ok(validateJob({ ...draft, steps, parts }, ['node-a']).errors.parts);
});
test('selected nodes are existing, unique, bounded and sufficient for workers', () => {
  for (const nodeIds of [[], ['unknown'], ['node-a', 'node-a'], Array(129).fill('node-a')])
    assert.ok(validateJob({ ...draft, nodeIds }, ['node-a']).errors.nodeIds);
  for (const maxWorkers of ['0', '3', '1.5', '2'])
    assert.ok(validateJob({ ...draft, maxWorkers }, ['node-a']).errors.maxWorkers);
  assert.equal(
    validateJob({ ...draft, maxWorkers: '2', nodeIds: ['node-a', 'node-b'] }, ['node-a', 'node-b'])
      .value?.maxWorkers,
    2,
  );
  assert.deepEqual(valid(), {
    moduleId: 'pi-midpoint',
    moduleVersion: '1',
    steps: 1001,
    parts: 3,
    maxWorkers: 1,
    nodeIds: ['node-a'],
  });
});
test('API paths and POST body follow C contract, one request per invocation', async (t) => {
  const original = globalThis.fetch;
  t.after(() => {
    globalThis.fetch = original;
  });
  const calls: Array<[string, RequestInit | undefined]> = [];
  globalThis.fetch = async (input, init) => {
    calls.push([String(input), init]);
    return new Response(JSON.stringify(fixture('queued')), {
      status: init?.method === 'POST' ? 201 : 200,
    });
  };
  const signal = new AbortController().signal;
  await getModules(signal);
  await getWorkers(signal);
  await getJobs(signal);
  await getJob('id /', signal);
  await createJob(valid(), signal);
  assert.deepEqual(
    calls.map((c) => c[0]),
    [
      '/api/v1/modules',
      '/api/v1/workers?limit=100',
      '/api/v1/jobs?limit=20',
      '/api/v1/jobs/id%20%2F',
      '/api/v1/jobs',
    ],
  );
  assert.equal(calls[4][1]?.method, 'POST');
  assert.deepEqual(JSON.parse(String(calls[4][1]?.body)), valid());
  assert.equal(
    (calls[4][1]?.headers as Record<string, string>)['Content-Type'],
    'application/json',
  );
});
test('HTTP errors preserve server code; transport/invalid response are never retried', async (t) => {
  const original = globalThis.fetch;
  t.after(() => {
    globalThis.fetch = original;
  });
  let calls = 0;
  globalThis.fetch = async () => {
    calls++;
    return new Response(
      JSON.stringify({ code: 'NODE_NOT_FOUND', message: 'Node does not exist' }),
      { status: 404 },
    );
  };
  await assert.rejects(
    createJob(valid(), new AbortController().signal),
    (e) => e instanceof ApiError && e.code === 'NODE_NOT_FOUND' && e.status === 404,
  );
  assert.equal(calls, 1);
  globalThis.fetch = async () => {
    calls++;
    throw new TypeError('network');
  };
  await assert.rejects(createJob(valid(), new AbortController().signal));
  assert.equal(calls, 2);
  globalThis.fetch = async () => {
    calls++;
    return new Response('<html>');
  };
  await assert.rejects(
    createJob(valid(), new AbortController().signal),
    (e) => e instanceof ApiError && e.code === 'INVALID_RESPONSE',
  );
  assert.equal(calls, 3);
  assert.match(submissionError(new TypeError('network')), /могла быть создана/);
  assert.match(submissionError(new ApiError(500, 'INTERNAL_ERROR', 'error')), /могла быть создана/);
  assert.doesNotMatch(
    submissionError(new ApiError(400, 'INVALID_STEPS', 'bad')),
    /могла быть создана/,
  );
});
test('POST blocks double submit, allows explicit retry after failure and suppresses response after unmount', async () => {
  let calls = 0,
    complete!: (value: Job) => void,
    fail!: (error: Error) => void;
  let signal!: AbortSignal;
  const seen: unknown[] = [];
  const submitter = jobSubmission(
    async (_, current) => {
      calls++;
      signal = current;
      return new Promise((resolve, reject) => {
        complete = resolve;
        fail = reject;
      });
    },
    (job) => seen.push(job),
    (error) => seen.push(error),
  );
  const first = submitter.submit(valid());
  await submitter.submit(valid());
  assert.equal(calls, 1);
  fail(new Error('response lost'));
  await first;
  assert.equal(seen.length, 1);
  const retry = submitter.submit(valid());
  assert.equal(calls, 2);
  submitter.stop();
  assert.equal(signal.aborted, true);
  complete(fixture('succeeded'));
  await retry;
  assert.equal(seen.length, 1);
});
test('polling follows queued/running/terminal snapshots, preserves last data on error, aborts on stop', async () => {
  let next = fixture('queued'),
    fail = false;
  let last: Job | undefined, lastError: unknown;
  const poller = createPoller(
    async () => {
      if (fail) throw new Error('offline');
      return next;
    },
    (state) => {
      last = state.data;
      lastError = state.error;
    },
  );
  poller.setAuto(false);
  await poller.refresh();
  assert.equal(last?.status, 'QUEUED');
  next = { ...next, status: 'RUNNING', completedParts: 1 };
  await poller.refresh();
  assert.equal(last?.completedParts, 1);
  next = fixture('succeeded');
  await poller.refresh();
  assert.equal(last?.result, next.result);
  fail = true;
  await poller.refresh();
  assert.equal(last?.status, 'SUCCEEDED');
  assert.ok(lastError);
  fail = false;
  next = fixture('failed');
  await poller.refresh();
  assert.equal(last?.error?.code, 'COMPUTATION_FAILED');
  poller.stop();
  let requestSignal!: AbortSignal;
  const pending = createPoller(
    async (signal) => {
      requestSignal = signal;
      return new Promise<Job>(() => {});
    },
    () => {},
  );
  void pending.refresh();
  pending.stop();
  assert.equal(requestSignal.aborted, true);
});
