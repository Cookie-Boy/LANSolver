import test from 'node:test';
import assert from 'node:assert/strict';
import { availableRatio, bytes, dateTime, percent, segments, series, serverNow } from './format.ts';
import { ApiError, loadHistory } from './api.ts';
import { createPoller } from './polling.ts';
import type { StoredMeasurement } from './model.ts';
const signal = () => new AbortController().signal;
function item(
  id: string,
  received = '2026-12-18T03:00:00.000Z',
  value: number | null = 0,
): StoredMeasurement {
  return {
    receivedAt: received,
    measurement: {
      measurementId: id,
      measuredAt: '2000-01-01T00:00:00.000Z',
      cpu: { usagePercent: value, sampleDurationMs: 5000 },
      memory: { totalBytes: 1024 ** 3, availableBytes: value === null ? null : 0, freeBytes: null },
      filesystems: null,
    },
  };
}
test('unknown differs from zero; decimal units and unavailable time', () => {
  assert.equal(bytes(null), 'Нет данных');
  assert.equal(bytes(undefined), 'Нет данных');
  assert.equal(bytes(0), '0 B');
  assert.equal(bytes(1000 ** 3), '1 GB');
  assert.equal(percent(0), '0 %');
  assert.equal(percent(null), 'Нет данных');
  assert.equal(availableRatio(0, 100), 0);
  assert.equal(availableRatio(null, 100), null);
  assert.equal(availableRatio(20, null), null);
  assert.equal(dateTime(null), 'Нет данных');
  assert.equal(dateTime('invalid'), 'Нет данных');
});
test('receivedAt axis, null and long gaps break lines without losing zero', () => {
  const values = [
    item('a'),
    item('b', '2026-12-18T03:00:05.000Z', null),
    item('c', '2026-12-18T03:00:10.000Z', 20),
    item('d', '2026-12-18T03:00:50.000Z', 30),
  ];
  const cpu = series(values, 'cpu');
  assert.equal(cpu[0].at, Date.parse(values[0].receivedAt));
  assert.notEqual(cpu[0].at, Date.parse(values[0].measurement.measuredAt));
  assert.deepEqual(
    segments(cpu, 30000).map((s) => s.map((p) => p.value)),
    [[0], [20], [30]],
  );
  assert.deepEqual(
    series(values, 'ram').map((p) => p.value),
    [0, null, 0, 0],
  );
});
test('all pages keep one UTC window and limit, sort ties and deduplicate', async () => {
  const calls: URLSearchParams[] = [];
  const result = await loadHistory(
    'node',
    1440,
    signal(),
    async (path) => {
      const query = new URL(path, 'http://test').searchParams;
      calls.push(query);
      return query.has('cursor')
        ? { nodeId: 'node', items: [item('b'), item('a')], nextCursor: null }
        : { nodeId: 'node', items: [item('b')], nextCursor: 'next' };
    },
    Date.parse('2026-12-18T04:00:00Z'),
  );
  assert.equal(calls.length, 2);
  assert.equal(calls[0].get('from'), calls[1].get('from'));
  assert.equal(calls[0].get('to'), calls[1].get('to'));
  assert.equal(calls[1].get('cursor'), 'next');
  assert.equal(calls[1].get('limit'), '1000');
  assert.equal(Date.parse(result.to) - Date.parse(result.from), 86400000);
  assert.deepEqual(
    result.items.map((x) => x.measurement.measurementId),
    ['a', 'b'],
  );
  assert.equal(result.truncated, false);
});
test('expired cursor restarts once; partial history is not returned as complete', async () => {
  let calls = 0;
  await assert.rejects(
    loadHistory('node', 15, signal(), async (path) => {
      calls++;
      if (new URL(path, 'http://test').searchParams.has('cursor'))
        throw new ApiError(400, 'BAD_REQUEST', 'cursor expired');
      return { nodeId: 'node', items: [item('a')], nextCursor: 'next' };
    }),
    (error: unknown) => error instanceof ApiError && error.status === 400,
  );
  assert.equal(calls, 4);
});
test('cursor cycle rejected, explicit UI cap, cancellation between pages', async () => {
  await assert.rejects(
    loadHistory('node', 15, signal(), async () => ({
      nodeId: 'node',
      items: [item('a')],
      nextCursor: 'same',
    })),
    /повторил страницу/,
  );
  let pages = 0;
  const capped = await loadHistory('node', 60, signal(), async () => {
    pages++;
    return {
      nodeId: 'node',
      items: Array.from({ length: 1000 }, (_, i) => item(`${pages}-${i}`)),
      nextCursor: `page${pages}`,
    };
  });
  assert.equal(capped.items.length, 20000);
  assert.equal(capped.truncated, true);
  assert.equal(pages, 20);
  const controller = new AbortController();
  let requested = 0;
  await assert.rejects(
    loadHistory('node', 15, controller.signal, async () => {
      requested++;
      controller.abort();
      return { nodeId: 'node', items: [], nextCursor: 'more' };
    }),
  );
  assert.equal(requested, 1);
});
test('serial refresh preserves last data after failure and recovers', async (t) => {
  let resolve!: (value: string) => void;
  let reject!: (reason: Error) => void;
  let calls = 0;
  const states: Array<{ data?: string; error?: unknown; loading: boolean }> = [];
  const poller = createPoller(
    () => {
      calls++;
      return new Promise<string>((ok, fail) => {
        resolve = ok;
        reject = fail;
      });
    },
    (state) => states.push({ ...state }),
  );
  poller.setAuto(false);
  t.after(() => poller.stop());
  const first = poller.refresh();
  void poller.refresh();
  assert.equal(calls, 1);
  resolve('last known');
  await first;
  const failure = poller.refresh();
  reject(new Error('offline'));
  await failure;
  assert.equal(states.at(-1)?.data, 'last known');
  assert.ok(states.at(-1)?.error);
  const recovery = poller.refresh();
  resolve('recovered');
  await recovery;
  assert.equal(states.at(-1)?.data, 'recovered');
  assert.equal(states.at(-1)?.error, undefined);
});
test('unmount/node/period change suppresses late response even when abort is ignored', async () => {
  let resolve!: (value: string) => void;
  const seen: string[] = [];
  const old = createPoller(
    () =>
      new Promise<string>((ok) => {
        resolve = ok;
      }),
    (state) => {
      if (state.data) seen.push(state.data);
    },
  );
  const request = old.refresh();
  old.stop();
  resolve('past node or period');
  await request;
  assert.deepEqual([...seen], []);
  const current = createPoller(
    async () => 'current',
    (state) => {
      if (state.data) seen.push(state.data);
    },
  );
  current.setAuto(false);
  await current.refresh();
  current.stop();
  assert.deepEqual([...seen], ['current']);
});
test('automatic failures have a pause instead of an intensive retry loop', async (t) => {
  let calls = 0;
  const poller = createPoller(
    async () => {
      calls++;
      throw new Error('offline');
    },
    () => {},
    undefined,
    40,
  );
  t.after(() => poller.stop());
  await poller.refresh();
  assert.equal(calls, 1);
  await new Promise((resolve) => setTimeout(resolve, 55));
  assert.equal(calls, 2);
});

test('history window follows server time and monotonic elapsed, independently of client clock', () => {
  assert.equal(
    serverNow('2026-12-18T03:00:00.000Z', 100, 1100),
    Date.parse('2026-12-18T03:00:01.000Z'),
  );
  assert.equal(
    serverNow('2026-12-18T03:00:00.000Z', 200, 100),
    Date.parse('2026-12-18T03:00:00.000Z'),
  );
});
