import { useEffect, useId, useRef, useState, type ReactNode } from "react";
import { friendlyError } from "../lib/errors";

/** Modal built on the native <dialog>: focus is trapped, Esc closes, and focus returns to the trigger. */
export function Dialog({ open, title, onClose, children, wide = false }: { open: boolean; title: string; onClose: () => void; children: ReactNode; wide?: boolean }) {
  const ref = useRef<HTMLDialogElement>(null);
  const titleId = useId();
  useEffect(() => {
    const dialog = ref.current;
    if (!dialog) return;
    if (open && !dialog.open) dialog.showModal();
    if (!open && dialog.open) dialog.close();
  }, [open]);
  return <dialog ref={ref} className={wide ? "dialog dialog-wide" : "dialog"} aria-labelledby={titleId} onClose={onClose}
    onClick={(event) => { if (event.target === ref.current) onClose(); }}>
    {open && <div className="dialog-body"><div className="dialog-head"><h3 id={titleId}>{title}</h3><button className="icon-button" aria-label="Fechar" onClick={onClose}>×</button></div>{children}</div>}
  </dialog>;
}

/** Confirmation for destructive or hard-to-reverse actions. The confirm button reports progress and shows the error inline. */
export function ConfirmDialog({ open, title, message, confirmLabel, danger = false, onConfirm, onCancel }:
  { open: boolean; title: string; message: ReactNode; confirmLabel: string; danger?: boolean; onConfirm: () => Promise<void>; onCancel: () => void }) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  async function confirm() {
    setBusy(true); setError(null);
    try { await onConfirm(); }
    catch (cause) { setError(friendlyError(cause)); }
    finally { setBusy(false); }
  }
  return <Dialog open={open} title={title} onClose={() => { if (!busy) { setError(null); onCancel(); } }}>
    <div className="dialog-content">{message}</div>
    {error && <p className="error" role="alert">{error}</p>}
    <div className="dialog-actions">
      <button onClick={onCancel} disabled={busy}>Cancelar</button>
      <button className={danger ? "danger-solid" : "primary"} onClick={() => void confirm()} disabled={busy}>{busy ? "Aguarde…" : confirmLabel}</button>
    </div>
  </Dialog>;
}
