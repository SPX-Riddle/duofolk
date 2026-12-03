import { useState } from 'react';
import type { AdminRuntime } from './runtime';
import type { AdminCommand } from './OperationPanel';
// Keep an uncertain operation's ID across page navigation, but never across login generations.
export function useCommand(runtime: AdminRuntime, key: string) {
  const [command, update] = useState<AdminCommand | undefined>(() => runtime.commands.get(key));
  const setCommand = (value: AdminCommand) => {
    runtime.commands.set(key, value);
    update(value);
  };
  return [command, setCommand] as const;
}
