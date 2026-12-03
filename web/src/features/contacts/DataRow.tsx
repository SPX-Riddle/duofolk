import { type ReactNode } from 'react';

export function DataRow({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="cbook-data-row">
      <span>{label}</span>
      {children}
    </div>
  );
}
