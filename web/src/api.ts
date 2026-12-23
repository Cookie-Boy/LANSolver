import type { History, HistoryWindow, NodeDetail, NodeList, StoredMeasurement } from './model.ts';

export class ApiError extends Error {
  status: number;
  code: string;
  constructor(status: number, code: string, message: string) {
    super(message);
    this.status = status;
    this.code = code;
  }
}
export async function getJson<T>(path: string, signal: AbortSignal): Promise<T> {
  return requestJson<T>(path, signal);
}
export async function requestJson<T>(
  path: string,
  signal: AbortSignal,
  init: RequestInit = {},
): Promise<T> {
  const request = new AbortController();
  const abort = () => request.abort();
  signal.addEventListener('abort', abort, { once: true });
  if (signal.aborted) request.abort();
  const timeout = setTimeout(abort, 8000);
  try {
    const response = await fetch(path, {
      ...init,
      signal: request.signal,
      headers: { Accept: 'application/json', ...init.headers },
      cache: 'no-store',
    });
    const body = await response.json().catch(() => null);
    if (!response.ok)
      throw new ApiError(
        response.status,
        body?.code ?? 'HTTP_ERROR',
        body?.message ?? 'Сервер вернул ошибку',
      );
    if (body === null)
      throw new ApiError(0, 'INVALID_RESPONSE', 'Не удалось прочитать ответ сервера');
    return body as T;
  } finally {
    clearTimeout(timeout);
    signal.removeEventListener('abort', abort);
  }
}
export const getNodes = (signal: AbortSignal) => getJson<NodeList>('/api/v1/nodes', signal);
export const getNode = (id: string, signal: AbortSignal) =>
  getJson<NodeDetail>(`/api/v1/nodes/${encodeURIComponent(id)}`, signal);
export type PageLoader = (path: string, signal: AbortSignal) => Promise<History>;
const MAX_ITEMS = 20000;
export async function loadHistory(
  id: string,
  minutes: number,
  signal: AbortSignal,
  page: PageLoader = getJson<History>,
  now = Date.now(),
): Promise<HistoryWindow> {
  if (![15, 60, 1440].includes(minutes)) throw new Error('Недопустимый период');
  const from = new Date(now - minutes * 60000).toISOString(),
    to = new Date(now).toISOString();
  // Все страницы используют одно UTC-окно, включая повтор после истечения cursor.
  for (let attempt = 0; attempt < 2; attempt++) {
    const found = new Map<string, StoredMeasurement>();
    const cursors = new Set<string>();
    let cursor: string | null = null;
    let restart = false;
    for (let pages = 0; pages < 20; pages++) {
      signal.throwIfAborted();
      const params = new URLSearchParams({ from, to, limit: '1000' });
      if (cursor !== null) params.set('cursor', cursor);
      let result: History;
      try {
        result = await page(
          `/api/v1/nodes/${encodeURIComponent(id)}/measurements?${params}`,
          signal,
        );
      } catch (error) {
        if (error instanceof ApiError && error.status === 400 && cursor !== null && attempt === 0) {
          restart = true;
          break;
        }
        throw error;
      }
      signal.throwIfAborted();
      for (const item of result.items)
        if (found.size < MAX_ITEMS) found.set(item.measurement.measurementId, item);
      const items = [...found.values()].sort(
        (a, b) =>
          Date.parse(a.receivedAt) - Date.parse(b.receivedAt) ||
          (a.measurement.measurementId < b.measurement.measurementId
            ? -1
            : a.measurement.measurementId > b.measurement.measurementId
              ? 1
              : 0),
      );
      if (result.nextCursor === null) return { from, to, items, truncated: false };
      if (found.size >= MAX_ITEMS || pages === 19) return { from, to, items, truncated: true };
      if (cursors.has(result.nextCursor))
        throw new ApiError(
          0,
          'PAGINATION',
          'Сервер повторил страницу истории. Попробуйте обновить данные.',
        );
      cursors.add(result.nextCursor);
      cursor = result.nextCursor;
    }
    if (!restart) break;
  }
  throw new ApiError(
    400,
    'CURSOR',
    'Не удалось прочитать историю целиком. Попробуйте обновить данные.',
  );
}

export const windowParams = (from: string, to: string) => new URLSearchParams({ from, to });
export const getAnalysis = (id: string, from: string, to: string, signal: AbortSignal) =>
  getJson<import('./model.ts').AnalysisResult>(
    `/api/v1/nodes/${encodeURIComponent(id)}/analysis?${windowParams(from, to)}`,
    signal,
  );

export interface CsvDownload {
  blob: Blob;
  filename: string;
  measurements: number;
  filesystems: number;
}
/** Выгрузка не ограничена страницами графика; сохраняем только полный ответ. */
export async function downloadCsv(
  id: string,
  from: string,
  to: string,
  signal: AbortSignal,
  progress: (loaded: number, total: number | null) => void,
): Promise<CsvDownload> {
  const request = new AbortController();
  const abort = () => request.abort();
  signal.addEventListener('abort', abort, { once: true });
  if (signal.aborted) request.abort();
  const timeout = setTimeout(abort, 120000);
  try {
    const response = await fetch(
      `/api/v1/nodes/${encodeURIComponent(id)}/history.csv?${windowParams(from, to)}`,
      { signal: request.signal, cache: 'no-store', headers: { Accept: 'text/csv' } },
    );
    if (!response.ok) {
      const error = await response.json().catch(() => null);
      throw new ApiError(
        response.status,
        error?.code ?? 'HTTP_ERROR',
        error?.message ?? 'Не удалось выгрузить CSV',
      );
    }
    if (!response.headers.get('content-type')?.startsWith('text/csv') || !response.body)
      throw new Error('Сервер не вернул CSV');
    const length = response.headers.get('content-length'),
      total = length === null ? null : Number(length);
    const reader = response.body.getReader(),
      chunks: Uint8Array<ArrayBuffer>[] = [];
    let loaded = 0;
    try {
      for (;;) {
        signal.throwIfAborted();
        request.signal.throwIfAborted();
        const part = await reader.read();
        if (part.done) break;
        chunks.push(new Uint8Array(part.value));
        loaded += part.value.byteLength;
        progress(loaded, total);
      }
    } finally {
      reader.releaseLock();
    }
    signal.throwIfAborted();
    request.signal.throwIfAborted();
    if (total !== null && loaded !== total)
      throw new Error('CSV получен не полностью; файл не сохранён');
    const count = (name: string) => {
      const raw = response.headers.get(name);
      if (raw === null || !/^\d+$/.test(raw)) throw new Error('Нет подтверждения полноты CSV');
      return Number(raw);
    };
    const filename =
      response.headers.get('content-disposition')?.match(/filename="([a-zA-Z0-9._-]+)"/)?.[1] ??
      `lansolver-${id}.csv`;
    return {
      blob: new Blob(chunks, { type: 'text/csv;charset=utf-8' }),
      filename,
      measurements: count('X-LANmeter-Measurement-Count'),
      filesystems: count('X-LANmeter-Filesystem-Count'),
    };
  } catch (error) {
    if (signal.aborted) throw error;
    if (request.signal.aborted) throw new Error('Истекло время ожидания CSV');
    if (error instanceof TypeError) throw new Error('Не удалось связаться с сервером');
    throw error;
  } finally {
    clearTimeout(timeout);
    signal.removeEventListener('abort', abort);
  }
}

export async function loadResources(
  id: string,
  minutes: number,
  signal: AbortSignal,
  now: number,
): Promise<import('./model.ts').ResourceBundle> {
  const history = await loadHistory(id, minutes, signal, undefined, now);
  const analysis = await getAnalysis(id, history.from, history.to, signal);
  return { history, analysis };
}
