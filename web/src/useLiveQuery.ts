import { useEffect, useRef, useState } from 'react';
import { createPoller } from './polling.ts';
import type { QueryState } from './polling.ts';

export function useLiveQuery<T>(
  key: string | null,
  load: (signal: AbortSignal) => Promise<T>,
  auto: boolean,
) {
  const loadRef = useRef(load);
  loadRef.current = load;
  const [snapshot, setSnapshot] = useState<{ key: string | null; state: QueryState<T> }>({
    key,
    state: { loading: key !== null },
  });
  const poller = useRef<ReturnType<typeof createPoller<T>> | null>(null);
  useEffect(() => {
    if (key === null) {
      poller.current = null;
      return;
    }
    const current = createPoller<T>(
      (signal) => loadRef.current(signal),
      (state) => setSnapshot({ key, state }),
    );
    poller.current = current;
    current.setAuto(auto);
    void current.refresh();
    return () => {
      current.stop();
    };
    // Ключ задаёт срок жизни запроса, loadRef предоставляет актуальную реализацию.
  }, [key]);
  useEffect(() => {
    poller.current?.setAuto(auto);
  }, [auto]);
  const state = snapshot.key === key ? snapshot.state : { loading: key !== null };
  return {
    ...state,
    refresh: () => {
      void poller.current?.refresh();
    },
  };
}
