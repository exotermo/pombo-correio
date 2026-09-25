import { useState } from "react";

export function CopyButton({ text, label = "Copiar" }: { text: string; label?: string }) {
  const [copied, setCopied] = useState(false);
  async function copy() {
    try { await navigator.clipboard.writeText(text); setCopied(true); window.setTimeout(() => setCopied(false), 2000); }
    catch { setCopied(false); window.prompt("Copie manualmente (Ctrl+C):", text); }
  }
  return <button type="button" onClick={() => void copy()} aria-live="polite">{copied ? "Copiado ✓" : label}</button>;
}
