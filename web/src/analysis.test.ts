import test from 'node:test';
import assert from 'node:assert/strict';
import { matchNode, parseLimits, currentProblem, thresholdState } from './analysis.ts';
import { downloadCsv, getAnalysis } from './api.ts';
import type { NodeState } from './model.ts';
const at = Date.parse('2026-12-18T03:00:00Z');
function node(): NodeState {
  return {
    nodeId: 'n',
    info: {
      hostname: 'test',
      os: 'linux',
      osVersion: null,
      architecture: 'amd64',
      logicalCpuCount: 1,
      collectorVersion: 'test',
    },
    registeredAt: new Date(at).toISOString(),
    lastSourceAddress: null,
    lastReceivedAt: new Date(at).toISOString(),
    freshness: 'fresh',
    latest: {
      receivedAt: new Date(at).toISOString(),
      measurement: {
        measurementId: 'm',
        measuredAt: new Date(at).toISOString(),
        cpu: { usagePercent: 80, sampleDurationMs: 10000 },
        memory: { availableBytes: 2 * 1000 ** 3, totalBytes: null, freeBytes: null },
        filesystems: [
          {
            mountPoint: '/',
            device: null,
            fsType: null,
            totalBytes: null,
            freeBytes: null,
            availableBytes: 10 * 1000 ** 3,
          },
        ],
      },
    },
  };
}
const limits = { cpuMax: 80, ramMinBytes: 2 * 1000 ** 3, diskMinBytes: 10 * 1000 ** 3 };
test('current constraints include equal boundaries; no total/free requirement and zero is known', () => {
  const n = node();
  assert.equal(matchNode(n, limits, at, 30).status, 'fits');
  n.latest!.measurement.cpu.usagePercent = 0;
  n.latest!.measurement.memory.availableBytes = 0;
  assert.equal(
    matchNode(n, { cpuMax: 0, ramMinBytes: 0, diskMinBytes: null }, at, 30).status,
    'fits',
  );
  assert.equal(matchNode(n, limits, at, 30).status, 'fails');
  n.latest!.measurement.memory.availableBytes = null;
  assert.equal(
    matchNode(n, { cpuMax: 0, ramMinBytes: null, diskMinBytes: null }, at, 30).status,
    'fits',
  );
  assert.equal(
    matchNode(n, { cpuMax: null, ramMinBytes: 0, diskMinBytes: null }, at, 30).status,
    'unknown',
  );
});
test('one concrete volume, mixed unknown volumes, empty and unknown enumeration', () => {
  const n = node(),
    fs = n.latest!.measurement.filesystems!;
  fs[0].availableBytes = 6 * 1000 ** 3;
  fs.push({ ...fs[0], mountPoint: '/other' });
  assert.equal(matchNode(n, limits, at, 30).status, 'fails'); // Два тома по 6 GB не заменяют один на 10 GB.
  fs[1].availableBytes = null;
  assert.equal(matchNode(n, limits, at, 30).status, 'unknown');
  fs[0].availableBytes = 10 * 1000 ** 3;
  const match = matchNode(n, limits, at, 30);
  assert.equal(match.status, 'fits');
  assert.deepEqual(match.volumes, ['/']);
  n.latest!.measurement.filesystems = [];
  assert.equal(matchNode(n, limits, at, 30).status, 'fails');
  n.latest!.measurement.filesystems = null;
  assert.equal(matchNode(n, limits, at, 30).status, 'unknown');
});
test('stale/no_data, failed refresh and elapsed freshness never produce a positive match/threshold', () => {
  const n = node();
  assert.equal(matchNode(n, limits, at + 30000, 30).status, 'fits');
  assert.equal(matchNode(n, limits, at + 30001, 30).status, 'unknown');
  assert.equal(matchNode(n, limits, at, 30, true).status, 'unknown');
  for (const freshness of ['stale', 'no_data'] as const) {
    n.freshness = freshness;
    assert.equal(matchNode(n, limits, at, 30).status, 'unknown');
  }
  assert.equal(
    matchNode(n, { cpuMax: null, ramMinBytes: null, diskMinBytes: null }, at, 30).status,
    'idle',
  );
  assert.equal(thresholdState(100, 80, 'max', currentProblem(n, at, 30, false)), 'unknown');
  assert.equal(thresholdState(80, 80, 'max', null), 'normal');
  assert.equal(thresholdState(80.1, 80, 'max', null), 'warning');
  assert.equal(thresholdState(0, 0, 'min', null), 'normal');
  assert.equal(thresholdState(0, 1, 'min', null), 'warning');
  assert.equal(thresholdState(null, 0, 'min', null), 'unknown');
});
test('input parsing: decimal units, comma decimal, empty disabled, malformed input blocks positives', () => {
  assert.deepEqual(parseLimits({ cpu: '0', ram: '1,5', disk: '' }).limits, {
    cpuMax: 0,
    ramMinBytes: 1500000000,
    diskMinBytes: null,
  });
  for (const cpu of ['-1', '101', 'NaN', 'Infinity', '1e2'])
    assert.equal(parseLimits({ cpu, ram: '', disk: '' }).valid, false);
});
test('analysis request uses fixed window and cancellable same-origin API', async (t) => {
  const saved = globalThis.fetch;
  t.after(() => {
    globalThis.fetch = saved;
  });
  let called = '';
  globalThis.fetch = async (input, init) => {
    called = String(input);
    assert.ok(init?.signal);
    return new Response('{"complete":true}', { headers: { 'Content-Type': 'application/json' } });
  };
  await getAnalysis(
    'node',
    '2026-12-18T03:00:00Z',
    '2026-12-18T03:01:00Z',
    new AbortController().signal,
  );
  const url = new URL(called, 'http://same-origin');
  assert.equal(url.pathname, '/api/v1/nodes/node/analysis');
  assert.equal(url.searchParams.get('to'), '2026-12-18T03:01:00Z');
});
test('CSV only returns after complete download; counts, progress, errors and cancellation', async (t) => {
  const saved = globalThis.fetch;
  t.after(() => {
    globalThis.fetch = saved;
  });
  const csv = '\ufeffheader\r\nsummary\r\n',
    length = new TextEncoder().encode(csv).length;
  const headers = {
    'content-type': 'text/csv;charset=UTF-8',
    'content-length': String(length),
    'X-LANmeter-Measurement-Count': '20001',
    'X-LANmeter-Filesystem-Count': '0',
    'content-disposition': 'attachment; filename="lansolver-test.csv"',
  };
  globalThis.fetch = async () => new Response(csv, { headers });
  const progress: number[] = [];
  const result = await downloadCsv('node', 'from', 'to', new AbortController().signal, (loaded) =>
    progress.push(loaded),
  );
  assert.equal(result.measurements, 20001);
  assert.equal(result.filename, 'lansolver-test.csv');
  assert.equal(result.blob.size, length);
  assert.equal(progress.at(-1), length);
  globalThis.fetch = async () =>
    new Response(csv, { headers: { ...headers, 'content-length': String(length + 1) } });
  await assert.rejects(
    downloadCsv('n', 'f', 't', new AbortController().signal, () => {}),
    /не полностью/,
  );
  globalThis.fetch = async () =>
    new Response('{"code":"INTERNAL_ERROR","message":"Database failed"}', { status: 500 });
  await assert.rejects(
    downloadCsv('n', 'f', 't', new AbortController().signal, () => {}),
    /Database failed/,
  );
  globalThis.fetch = async () => {
    throw new TypeError('Failed to fetch');
  };
  await assert.rejects(
    downloadCsv('n', 'f', 't', new AbortController().signal, () => {}),
    /Не удалось связаться/,
  );
  const controller = new AbortController();
  globalThis.fetch = async () => {
    controller.abort();
    return new Response(csv, { headers });
  };
  await assert.rejects(downloadCsv('n', 'f', 't', controller.signal, () => {}));
});
