import { createContext, useContext } from 'react';
import type { Runtime } from './runtime';
export const RuntimeContext = createContext<Runtime | null>(null);
export function useRuntime() {
  const value = useContext(RuntimeContext);
  if (!value) throw new Error('Application runtime is missing');
  return value;
}
