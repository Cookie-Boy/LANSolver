export interface QueryState<T> {
  data?: T;
  error?: unknown;
  loading: boolean;
  confirmedAt?: number;
  confirmedMonotonic?: number;
}
/** Остановка подавляет поздний результат даже загрузчика, игнорирующего abort. */
export function createPoller<T>(
  load: (signal: AbortSignal) => Promise<T>,
  publish: (state: QueryState<T>) => void,
  initial: QueryState<T> = { loading: false },
  interval = 10000,
) {
  let state = initial,
    stopped = false,
    auto = true;
  let active: AbortController | null = null;
  let timer: ReturnType<typeof setTimeout> | undefined;
  const schedule = () => {
    if (!stopped && auto) timer = setTimeout(refresh, interval);
  };
  async function refresh() {
    if (stopped || active) return;
    clearTimeout(timer);
    const controller = new AbortController();
    active = controller;
    state = { ...state, loading: true };
    publish(state);
    try {
      const data = await load(controller.signal);
      if (!stopped && !controller.signal.aborted)
        state = {
          data,
          loading: false,
          confirmedAt: Date.now(),
          confirmedMonotonic: performance.now(),
        };
    } catch (error) {
      if (!stopped && !controller.signal.aborted) state = { ...state, error, loading: false };
    } finally {
      active = null;
      if (!stopped) {
        publish(state);
        schedule();
      }
    }
  }
  return {
    refresh,
    setAuto(value: boolean) {
      auto = value;
      clearTimeout(timer);
      if (auto && !active) schedule();
    },
    stop() {
      stopped = true;
      clearTimeout(timer);
      active?.abort();
    },
  };
}

export function querySummary(queries: QueryState<unknown>[]) {
  const confirmed = queries.every((q) => q.confirmedMonotonic !== undefined);
  return {
    loading: queries.some((q) => q.loading),
    error: queries.some((q) => q.error != null),
    confirmedMonotonic: confirmed
      ? Math.min(...queries.map((q) => q.confirmedMonotonic!))
      : undefined,
  };
}
