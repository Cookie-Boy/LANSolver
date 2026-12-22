import type { Filesystem, NodeState } from './model.ts';
import type { LimitInputs, Limits } from './analysis.ts';
import { currentProblem } from './analysis.ts';
import { bytes, percent } from './format.ts';

export type SortMode = 'name' | 'cpu' | 'memory' | 'updated';
export interface WarningSettings {
  thresholds: LimitInputs;
  disks: Record<string, Record<string, boolean>>;
}
export const defaultSettings: WarningSettings = {
  thresholds: { cpu: '80', ram: '2', disk: '10' },
  disks: {},
};
export const settingsKey = 'lansolver.warning-settings.v1';
export function readSettings(raw: string | null): WarningSettings {
  if (!raw) return defaultSettings;
  try {
    const parsed: unknown = JSON.parse(raw);
    if (!parsed || typeof parsed !== 'object') return defaultSettings;
    const p = parsed as WarningSettings;
    if (
      !p.thresholds ||
      !['cpu', 'ram', 'disk'].every(
        (k) => typeof p.thresholds[k as keyof LimitInputs] === 'string',
      ) ||
      !p.disks ||
      typeof p.disks !== 'object' ||
      Array.isArray(p.disks)
    )
      return defaultSettings;
    const disks: WarningSettings['disks'] = {};
    for (const [id, rules] of Object.entries(p.disks)) {
      if (
        !/^[0-9a-f-]{36}$/.test(id) ||
        !rules ||
        typeof rules !== 'object' ||
        Array.isArray(rules)
      )
        continue;
      disks[id] = Object.fromEntries(
        Object.entries(rules).filter(
          ([mount, enabled]) => mount.length > 0 && typeof enabled === 'boolean',
        ),
      );
    }
    return { thresholds: p.thresholds, disks };
  } catch {
    return defaultSettings;
  }
}
export function isServiceVolume(node: NodeState, volume: Filesystem): boolean {
  const mount = volume.mountPoint.replace(/\/+$/, '');
  return (
    node.info.os === 'linux' &&
    ['/boot/efi', '/efi'].includes(mount) &&
    /^(vfat|fat|fat32|msdos)$/i.test(volume.fsType ?? '')
  );
}
export function diskWarningEnabled(
  settings: WarningSettings,
  node: NodeState,
  volume: Filesystem,
): boolean {
  const rules = settings.disks[node.nodeId];
  return rules && Object.hasOwn(rules, volume.mountPoint)
    ? rules[volume.mountPoint]
    : !isServiceVolume(node, volume);
}
export function warnings(
  node: NodeState,
  limits: Limits,
  settings: WarningSettings,
  now: number,
  staleSeconds: number,
  failed: boolean,
): string[] {
  if (currentProblem(node, now, staleSeconds, failed)) return [];
  const m = node.latest!.measurement,
    result: string[] = [];
  if (limits.cpuMax !== null && m.cpu.usagePercent !== null && m.cpu.usagePercent > limits.cpuMax)
    result.push(`Высокая загрузка CPU — ${percent(m.cpu.usagePercent)}`);
  if (
    limits.ramMinBytes !== null &&
    m.memory.availableBytes !== null &&
    m.memory.availableBytes < limits.ramMinBytes
  )
    result.push(`Мало памяти — доступно ${bytes(m.memory.availableBytes)}`);
  for (const f of m.filesystems ?? [])
    if (
      limits.diskMinBytes !== null &&
      f.availableBytes !== null &&
      f.availableBytes < limits.diskMinBytes &&
      diskWarningEnabled(settings, node, f)
    )
      result.push(`Мало места на ${f.mountPoint} — осталось ${bytes(f.availableBytes)}`);
  return result;
}
export function effectiveNode(node: NodeState, now: number, staleSeconds: number): NodeState {
  return node.freshness === 'fresh' &&
    node.lastReceivedAt &&
    now - Date.parse(node.lastReceivedAt) > staleSeconds * 1000
    ? { ...node, freshness: 'stale' }
    : node;
}
export function sortNodes(nodes: NodeState[], mode: SortMode, failed = false): NodeState[] {
  const name = (a: NodeState, b: NodeState) =>
    a.info.hostname.localeCompare(b.info.hostname, 'ru', { numeric: true, sensitivity: 'base' }) ||
    a.nodeId.localeCompare(b.nodeId);
  const value = (n: NodeState): number | null =>
    mode === 'updated'
      ? n.lastReceivedAt
        ? Date.parse(n.lastReceivedAt)
        : null
      : failed || n.freshness !== 'fresh'
        ? null
        : mode === 'cpu'
          ? (n.latest?.measurement.cpu.usagePercent ?? null)
          : (n.latest?.measurement.memory.availableBytes ?? null);
  return [...nodes].sort((a, b) => {
    if (mode === 'name') return name(a, b);
    const av = value(a),
      bv = value(b);
    return av === null ? (bv === null ? name(a, b) : 1) : bv === null ? -1 : bv - av || name(a, b);
  });
}
// Сохраняем порядок при автообновлении до явной смены сортировки.
export function stableOrder(previous: string[], sorted: NodeState[], reset: boolean): string[] {
  if (reset) return sorted.map((n) => n.nodeId);
  const ids = new Set(sorted.map((n) => n.nodeId)),
    kept = previous.filter((id) => ids.has(id)),
    seen = new Set(kept);
  return [...kept, ...sorted.filter((n) => !seen.has(n.nodeId)).map((n) => n.nodeId)];
}
export function searchNodes(nodes: NodeState[], search: string) {
  const text = search.trim().toLocaleLowerCase('ru');
  return nodes.filter((n) => n.info.hostname.toLocaleLowerCase('ru').includes(text));
}
export function selectedPointId(ids: string[], selected: string | null): string | null {
  return selected !== null && ids.includes(selected)
    ? selected
    : selected === null
      ? null
      : (ids[0] ?? null);
}
