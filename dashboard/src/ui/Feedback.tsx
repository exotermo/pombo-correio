import type { ReactNode } from "react";

export function ErrorBanner({ message, onRetry }: { message: string | null; onRetry?: () => void }) {
  if (!message) return null;
  return <div className="alert alert-error" role="alert"><span>{message}</span>{onRetry && <button onClick={onRetry}>Tentar novamente</button>}</div>;
}

export function Notice({ message }: { message: string | null }) {
  return <div className="sr-live" role="status" aria-live="polite">{message && <div className="alert alert-ok">{message}</div>}</div>;
}

export function EmptyState({ title, children }: { title: string; children?: ReactNode }) {
  return <div className="empty-state"><h3>{title}</h3>{children && <p>{children}</p>}</div>;
}

/** Placeholder rows with an accessible loading announcement; use instead of a blank screen. */
export function Skeleton({ rows = 5, label = "Carregando" }: { rows?: number; label?: string }) {
  return <div className="skeleton-block" role="status" aria-live="polite" aria-busy="true">
    <span className="sr-only">{label}…</span>
    {Array.from({ length: rows }, (_, index) => <div className="skeleton-row" key={index} aria-hidden="true" />)}
  </div>;
}

export function PageHeader({ title, description, actions }: { title: string; description?: string; actions?: ReactNode }) {
  return <div className="page-header"><div><h2 id="page-title" tabIndex={-1}>{title}</h2>{description && <p className="muted">{description}</p>}</div><div className="page-actions">{actions}</div></div>;
}

export function Badge({ value, kind }: { value: string; kind?: string }) {
  return <span className={`badge badge-${(kind ?? value).toLowerCase()}`}>{value}</span>;
}
