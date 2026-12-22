import type { StoredMeasurement } from './model.ts';
export const timeZone = Intl.DateTimeFormat().resolvedOptions().timeZone;
export function bytes(value: number | null | undefined): string {
  if (value == null || !Number.isFinite(value) || value < 0) return 'Нет данных';
  if (value === 0) return '0 B';
  const units = ['B', 'KB', 'MB', 'GB', 'TB', 'PB'];
  const power = Math.min(
    Math.max(0, Math.floor(Math.log(value) / Math.log(1000))),
    units.length - 1,
  );
  return `${new Intl.NumberFormat('ru-RU', { maximumFractionDigits: 2 }).format(value / 1000 ** power)} ${units[power]}`;
}
export function percent(value: number | null | undefined): string {
  return value == null || !Number.isFinite(value)
    ? 'Нет данных'
    : `${new Intl.NumberFormat('ru-RU', { maximumFractionDigits: 1 }).format(value)} %`;
}
export function dateTime(value: string | null | undefined, short = false): string {
  if (value == null || !Number.isFinite(Date.parse(value))) return 'Нет данных';
  return new Intl.DateTimeFormat(
    'ru-RU',
    short
      ? { hour: '2-digit', minute: '2-digit', second: '2-digit' }
      : {
          day: '2-digit',
          month: 'short',
          year: 'numeric',
          hour: '2-digit',
          minute: '2-digit',
          second: '2-digit',
        },
  ).format(new Date(value));
}
export function availableRatio(
  available: number | null | undefined,
  total: number | null | undefined,
) {
  return available == null || total == null || total <= 0 ? null : (available / total) * 100;
}
export interface Point {
  at: number;
  value: number | null;
}
export function series(items: StoredMeasurement[], metric: 'cpu' | 'ram'): Point[] {
  return items.map((item) => ({
    at: Date.parse(item.receivedAt),
    value:
      metric === 'cpu'
        ? item.measurement.cpu.usagePercent
        : item.measurement.memory.availableBytes === null
          ? null
          : item.measurement.memory.availableBytes / 1000 ** 3,
  }));
}
export function segments(points: Point[], gapMs: number): Point[][] {
  const result: Point[][] = [];
  let current: Point[] = [];
  for (const point of points) {
    if (
      point.value === null ||
      (current.length && point.at - current[current.length - 1].at > gapMs)
    ) {
      if (current.length) result.push(current);
      current = [];
    }
    if (point.value !== null) current.push(point);
  }
  if (current.length) result.push(current);
  return result;
}

// Отсчитываем окно от времени сервера с поправкой на монотонное время браузера.
export function serverNow(
  evaluatedAt: string,
  confirmedMonotonic: number,
  monotonicNow: number,
): number {
  return Date.parse(evaluatedAt) + Math.max(0, monotonicNow - confirmedMonotonic);
}

export function elapsedText(milliseconds: number): string {
  const seconds = Math.max(0, Math.floor(milliseconds / 1000));
  if (seconds < 5) return 'только что';
  const [value, forms] =
    seconds < 60
      ? [seconds, ['секунду', 'секунды', 'секунд']]
      : seconds < 3600
        ? [Math.floor(seconds / 60), ['минуту', 'минуты', 'минут']]
        : seconds < 86400
          ? [Math.floor(seconds / 3600), ['час', 'часа', 'часов']]
          : [Math.floor(seconds / 86400), ['день', 'дня', 'дней']];
  const n = value as number,
    words = forms as string[];
  const unit =
    n % 100 >= 11 && n % 100 <= 14
      ? words[2]
      : n % 10 === 1
        ? words[0]
        : n % 10 >= 2 && n % 10 <= 4
          ? words[1]
          : words[2];
  return `${n} ${unit} назад`;
}
export function relativeTime(value: string | null | undefined, now: number): string {
  return value == null || !Number.isFinite(Date.parse(value))
    ? 'измерений ещё нет'
    : elapsedText(now - Date.parse(value));
}
export function exactTime(value: string | null | undefined) {
  return `${dateTime(value)} · ${timeZone}`;
}
export function measurementCount(value: number): string {
  const noun =
    value % 100 >= 11 && value % 100 <= 14
      ? 'измерений'
      : value % 10 === 1
        ? 'измерение'
        : value % 10 >= 2 && value % 10 <= 4
          ? 'измерения'
          : 'измерений';
  return `${value} ${noun}`;
}
