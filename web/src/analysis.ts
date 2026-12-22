import type { NodeState } from './model.ts';

export interface Limits {
  cpuMax: number | null;
  ramMinBytes: number | null;
  diskMinBytes: number | null;
}
export interface LimitInputs {
  cpu: string;
  ram: string;
  disk: string;
}
export type MatchStatus = 'idle' | 'fits' | 'fails' | 'unknown';
export interface Match {
  status: MatchStatus;
  reasons: string[];
  volumes: string[];
}
export const matchLabels: Record<MatchStatus, string> = {
  idle: 'Нет условий',
  fits: 'Подходит',
  fails: 'Не подходит',
  unknown: 'Нельзя оценить',
};
export function parseLimits(input: LimitInputs) {
  const errors: Partial<Record<keyof LimitInputs, string>> = {};
  function value(key: keyof LimitInputs, multiplier: number, max: number): number | null {
    const text = input[key].trim();
    if (!text) return null;
    const number = Number(text.replace(',', '.'));
    if (
      !/^(?:\d+(?:[.,]\d*)?|[.,]\d+)$/.test(text) ||
      !Number.isFinite(number) ||
      number < 0 ||
      number > max
    ) {
      errors[key] =
        `Введите число от 0 до ${max.toLocaleString('ru-RU', { maximumFractionDigits: 3 })}`;
      return null;
    }
    return number * multiplier;
  }
  const limits: Limits = {
    cpuMax: value('cpu', 1, 100),
    ramMinBytes: value('ram', 1000 ** 3, (2 ** 53 - 1) / 1000 ** 3),
    diskMinBytes: value('disk', 1000 ** 3, (2 ** 53 - 1) / 1000 ** 3),
  };
  return { limits, errors, valid: Object.keys(errors).length === 0 };
}
export function currentProblem(
  node: NodeState,
  now: number,
  staleSeconds: number,
  updateFailed: boolean,
): string | null {
  if (updateFailed) return 'Обновление не подтверждено: проверьте связь с сервером';
  if (node.freshness === 'no_data' || !node.latest || node.lastReceivedAt === null)
    return 'Измерений ещё нет';
  if (node.freshness === 'stale' || now - Date.parse(node.lastReceivedAt) > staleSeconds * 1000)
    return 'Нет свежих данных';
  return null;
}
/** Известное нарушение достаточно для отказа; неизвестное активное условие не позволяет подтвердить соответствие. */
export function matchNode(
  node: NodeState,
  limits: Limits,
  now: number,
  staleSeconds: number,
  updateFailed = false,
): Match {
  if (Object.values(limits).every((value) => value === null))
    return { status: 'idle', reasons: ['Задайте хотя бы одно ограничение'], volumes: [] };
  const problem = currentProblem(node, now, staleSeconds, updateFailed);
  if (problem) return { status: 'unknown', reasons: [problem], volumes: [] };
  const m = node.latest!.measurement,
    failures: string[] = [],
    unknown: string[] = [],
    volumes: string[] = [];
  if (limits.cpuMax !== null) {
    if (m.cpu.usagePercent === null) unknown.push('Загрузка CPU неизвестна');
    else if (m.cpu.usagePercent > limits.cpuMax) failures.push('Загрузка CPU выше максимума');
  }
  if (limits.ramMinBytes !== null) {
    if (m.memory.availableBytes === null) unknown.push('Доступная память неизвестна');
    else if (m.memory.availableBytes < limits.ramMinBytes)
      failures.push('Доступной памяти меньше минимума');
  }
  if (limits.diskMinBytes !== null) {
    if (m.filesystems === null) unknown.push('Сведения о дисках неизвестны');
    else {
      for (const volume of m.filesystems)
        if (volume.availableBytes !== null && volume.availableBytes >= limits.diskMinBytes)
          volumes.push(volume.mountPoint);
      if (!volumes.length) {
        if (m.filesystems.some((volume) => volume.availableBytes === null))
          unknown.push('Подходящий диск не найден; доступное место на части дисков неизвестно');
        else
          failures.push(
            m.filesystems.length
              ? 'Ни на одном диске нет требуемого места'
              : 'Локальных дисков нет',
          );
      }
    }
  }
  return {
    status: failures.length ? 'fails' : unknown.length ? 'unknown' : 'fits',
    reasons: [...failures, ...unknown],
    volumes,
  };
}
export function thresholdState(
  value: number | null | undefined,
  threshold: number | null,
  kind: 'max' | 'min',
  problem: string | null,
) {
  if (threshold === null) return 'disabled';
  if (problem || value == null) return 'unknown';
  return (kind === 'max' ? value > threshold : value < threshold) ? 'warning' : 'normal';
}
