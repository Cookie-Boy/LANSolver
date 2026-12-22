import test from 'node:test';
import assert from 'node:assert/strict';
import { bytes, measurementCount, relativeTime, elapsedText, series } from './format.ts';
import { matchNode, parseLimits } from './analysis.ts';
import {
  defaultSettings,
  diskWarningEnabled,
  effectiveNode,
  isServiceVolume,
  readSettings,
  searchNodes,
  selectedPointId,
  sortNodes,
  stableOrder,
  warnings,
} from './presentation.ts';
import { createPoller, querySummary } from './polling.ts';
import { loadResources } from './api.ts';
import type { Filesystem, NodeState } from './model.ts';
const at = Date.parse('2026-12-20T12:00:00Z');
const disk = (mount = '/', available: number | null = 8000000000): Filesystem => ({
  mountPoint: mount,
  device: null,
  fsType: 'ext4',
  totalBytes: 100000000000,
  freeBytes: available,
  availableBytes: available,
});
function node(id = '00000000-0000-4000-8000-000000000001', name = 'ПК 1'): NodeState {
  return {
    nodeId: id,
    info: {
      hostname: name,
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
        memory: { availableBytes: 1300000000, totalBytes: 8000000000, freeBytes: 0 },
        filesystems: [disk()],
      },
    },
  };
}
test('decimal sizes really convert, including GiB source values, small fractions and zero', () => {
  assert.equal(bytes(1000), '1 KB');
  assert.equal(bytes(1000000), '1 MB');
  assert.equal(bytes(1000000000), '1 GB');
  assert.equal(bytes(1000000000000), '1 TB');
  assert.equal(bytes(1.44 * 1024 ** 3), '1,55 GB');
  assert.equal(measurementCount(1), '1 измерение');
  assert.equal(measurementCount(22), '22 измерения');
  assert.equal(measurementCount(111), '111 измерений');
  assert.equal(bytes(0.5), '0,5 B');
  assert.equal(bytes(0), '0 B');
  assert.equal(bytes(null), 'Нет данных');
  assert.equal(bytes(-1), 'Нет данных');
  const n = node();
  assert.equal(series([n.latest!], 'ram')[0].value, 1.3);
});
test('decimal requirement boundaries use raw bytes without rounding to display precision', () => {
  const n = node(),
    limits = parseLimits({ cpu: '', ram: '1,3', disk: '8' }).limits;
  assert.equal(limits.ramMinBytes, 1300000000);
  assert.equal(limits.diskMinBytes, 8000000000);
  assert.equal(matchNode(n, limits, at, 30).status, 'fits');
  n.latest!.measurement.memory.availableBytes!--;
  assert.equal(matchNode(n, limits, at, 30).status, 'fails'); // Отображение округляется до 1,3 GB.
});
test('service classification is conservative; exclusions only affect this computer/volume warnings', () => {
  const n = node(),
    efi = { ...disk('/boot/efi', 100000000), fsType: 'vfat', totalBytes: 200000000 };
  n.latest!.measurement.filesystems!.push(efi);
  assert.equal(isServiceVolume(n, efi), true);
  assert.equal(isServiceVolume(n, { ...efi, mountPoint: '/small-data' }), false);
  assert.equal(isServiceVolume({ ...n, info: { ...n.info, os: 'windows' } }, efi), false);
  assert.equal(diskWarningEnabled(defaultSettings, n, efi), false);
  const limits = parseLimits(defaultSettings.thresholds).limits;
  const before = JSON.stringify(n.latest);
  const enabled = { ...defaultSettings, disks: { [n.nodeId]: { '/boot/efi': true, '/': false } } };
  assert.ok(
    warnings(n, limits, defaultSettings, at, 30, false).some((w) => w.includes('Мало места на /')),
  );
  assert.ok(
    !warnings(n, limits, defaultSettings, at, 30, false).some((w) => w.includes('/boot/efi')),
  );
  assert.ok(warnings(n, limits, enabled, at, 30, false).some((w) => w.includes('/boot/efi')));
  assert.equal(diskWarningEnabled(enabled, { ...n, nodeId: 'other' }, disk()), true);
  assert.equal(JSON.stringify(n.latest), before);
  // Отключение предупреждений не исключает служебный том из отбора.
  n.latest!.measurement.filesystems = [efi];
  assert.equal(
    matchNode(n, { cpuMax: null, ramMinBytes: null, diskMinBytes: 100000000 }, at, 30).status,
    'fits',
  );
  for (const failed of [false, true])
    assert.deepEqual(warnings({ ...n, freshness: 'stale' }, limits, enabled, at, 30, failed), []);
});
test('only violations are warnings: equal bounds, null and 0 retain their meaning', () => {
  const n = node(),
    limits = { cpuMax: 80, ramMinBytes: 1300000000, diskMinBytes: 8000000000 };
  assert.deepEqual(warnings(n, limits, defaultSettings, at, 30, false), []);
  n.latest!.measurement.cpu.usagePercent = 81;
  assert.deepEqual(warnings(n, limits, defaultSettings, at, 30, false), [
    'Высокая загрузка CPU — 81 %',
  ]);
  n.latest!.measurement.cpu.usagePercent = null;
  n.latest!.measurement.memory.availableBytes = 0;
  assert.ok(warnings(n, limits, defaultSettings, at, 30, false)[0].includes('0 B'));
  assert.deepEqual(warnings(n, limits, defaultSettings, at, 30, true), []);
});
test('search, sorting, unknown-last and stable order cooperate without polling jumps', () => {
  const a = node('a', 'ПК 2'),
    b = node('b', 'ПК 10'),
    c = node('c', 'Архив');
  a.latest!.measurement.cpu.usagePercent = 10;
  b.latest!.measurement.cpu.usagePercent = 90;
  c.freshness = 'stale';
  assert.deepEqual(
    sortNodes([c, b, a], 'name').map((n) => n.nodeId),
    ['c', 'a', 'b'],
  );
  assert.deepEqual(
    sortNodes([a, c, b], 'cpu').map((n) => n.nodeId),
    ['b', 'a', 'c'],
  );
  assert.deepEqual(
    searchNodes([c, b, a], ' пК ').map((n) => n.nodeId),
    ['b', 'a'],
  );
  assert.deepEqual(searchNodes([a], 'нет такого'), []);
  assert.deepEqual(stableOrder(['a', 'b'], [b, a, c], false), ['a', 'b', 'c']);
  assert.deepEqual(stableOrder(['a', 'b'], [b, a, c], true), ['b', 'a', 'c']);
  assert.equal(effectiveNode(a, at + 30001, 30).freshness, 'stale');
});
test('relative time and persisted settings have safe defaults', () => {
  assert.equal(elapsedText(0), 'только что');
  assert.equal(elapsedText(5000), '5 секунд назад');
  assert.equal(elapsedText(60000), '1 минуту назад');
  assert.equal(elapsedText(7 * 3600000), '7 часов назад');
  assert.equal(relativeTime(null, at), 'измерений ещё нет');
  assert.equal(elapsedText(-1000), 'только что');
  assert.deepEqual(readSettings('{bad'), defaultSettings);
  assert.deepEqual(readSettings(null), defaultSettings);
  assert.deepEqual(readSettings(JSON.stringify(defaultSettings)), defaultSettings);
  assert.equal(selectedPointId(['new', 'old', 'last'], 'old'), 'old');
  assert.equal(selectedPointId(['new'], 'expired'), 'new');
});
test('header reports failure of any required query, and minimum complete confirmation', () => {
  assert.equal(
    querySummary([
      { loading: false, confirmedMonotonic: 200 },
      { loading: false, confirmedMonotonic: 100, error: 'history failed' },
    ]).error,
    true,
  );
  assert.equal(
    querySummary([
      { loading: false, confirmedMonotonic: 200 },
      { loading: false, confirmedMonotonic: 100 },
    ]).confirmedMonotonic,
    100,
  );
  assert.equal(
    querySummary([{ loading: false, confirmedMonotonic: 200 }, { loading: true }])
      .confirmedMonotonic,
    undefined,
  );
});
test('same period refresh retains coherent old packet during loading and errors; stop suppresses late replacement', async () => {
  let finish!: (value: string) => void;
  let fail!: (error: Error) => void;
  const states: Array<{ data?: string; loading: boolean; error?: unknown }> = [];
  const poller = createPoller(
    () =>
      new Promise<string>((ok, no) => {
        finish = ok;
        fail = no;
      }),
    (s) => states.push({ ...s }),
    { data: 'old-window+old-mean', loading: false },
  );
  poller.setAuto(false);
  const update = poller.refresh();
  assert.equal(states.at(-1)?.data, 'old-window+old-mean');
  assert.equal(states.at(-1)?.loading, true);
  fail(new Error('analysis failed'));
  await update;
  assert.equal(states.at(-1)?.data, 'old-window+old-mean');
  assert.ok(states.at(-1)?.error);
  const next = poller.refresh();
  poller.stop();
  finish('late packet');
  await next;
  assert.equal(states.at(-1)?.data, 'old-window+old-mean');
});
test('resource bundle shares a fixed window; failure never publishes mismatched new history and old means', async (t) => {
  const saved = globalThis.fetch;
  t.after(() => {
    globalThis.fetch = saved;
  });
  let historyWindow: URLSearchParams;
  globalThis.fetch = async (path) => {
    const url = new URL(String(path), 'http://test');
    if (url.pathname.endsWith('/measurements')) {
      historyWindow = url.searchParams;
      return new Response('{"items":[],"nextCursor":null}');
    }
    assert.equal(url.searchParams.get('from'), historyWindow.get('from'));
    assert.equal(url.searchParams.get('to'), historyWindow.get('to'));
    return new Response('{"message":"failed"}', { status: 500 });
  };
  await assert.rejects(loadResources('n', 15, new AbortController().signal, at), /failed/);
});

test('rendered averages retain old values and window on refresh/error, with calculation details collapsed', async () => {
  const { createElement } = await import('react');
  const { renderToStaticMarkup } = await import('react-dom/server');
  const { Averages } = await import('./AnalysisPanels.tsx');
  const metric = {
    mean: 25,
    knownCount: 2,
    unknownCount: 0,
    status: 'observed' as const,
    firstReceivedAt: new Date(at).toISOString(),
    lastReceivedAt: new Date(at + 10000).toISOString(),
  };
  const data = {
    nodeId: 'n',
    from: new Date(at - 60000).toISOString(),
    to: new Date(at + 20000).toISOString(),
    generatedAt: new Date(at + 21000).toISOString(),
    complete: true as const,
    totalMeasurements: 2,
    firstReceivedAt: metric.firstReceivedAt,
    lastReceivedAt: metric.lastReceivedAt,
    gapCount: 0,
    maxGapSeconds: 10,
    gapThresholdSeconds: 30,
    cpu: metric,
    ramAvailable: { ...metric, mean: 1550000000 },
  };
  for (const props of [{ updating: true }, { updating: false, error: 'failed' }]) {
    const html = renderToStaticMarkup(createElement(Averages, { ...props, data, period: 15 }));
    assert.match(html, /1,55 GB/);
    assert.match(html, /25 %/);
    assert.match(html, /Показано прежнее окно/);
    assert.doesNotMatch(html, /Рассчитываем/);
    assert.match(html, /aria-expanded="false"/);
  }
});
