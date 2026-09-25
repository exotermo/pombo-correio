import { useCallback, useEffect, useRef, useState } from "react";
import { friendlyError } from "../lib/errors";

interface State<T> { key: string; data?: T; error?: string }

/**
 * Loads data for a set of dependencies. `loading` is derived (the stored result belongs to an older key), so the effect never
 * calls setState synchronously; previous data stays on screen while a refetch runs.
 */
export function useResource<T>(load: () => Promise<T>, deps: readonly unknown[]) {
  const [tick, setTick] = useState(0);
  const [state, setState] = useState<State<T>>();
  const loader = useRef(load);
  useEffect(() => { loader.current = load; });
  const key = `${tick}:${JSON.stringify(deps)}`;
  useEffect(() => {
    let cancelled = false;
    loader.current()
      .then((data) => { if (!cancelled) setState({ key, data }); })
      .catch((cause: unknown) => { if (!cancelled) setState((previous) => ({ key, data: previous?.data, error: friendlyError(cause) })); });
    return () => { cancelled = true; };
  }, [key]);
  const reload = useCallback(() => setTick((value) => value + 1), []);
  return { data: state?.data, error: state?.key === key ? state.error ?? null : null, loading: state?.key !== key, reload };
}
