import { useCallback, useEffect, useState, type FormEvent } from "react";
import { deletePrinter, listPrinters, registerPrinter, testPrinter, type NetworkPrinter } from "../api/client";
import { useAuth } from "../auth/AuthContext";
import { can } from "../lib/permissions";

export function PrintersPage() {
  const { token, role } = useAuth();
  const canManage = can(role, "printers:manage");
  const [printers, setPrinters] = useState<NetworkPrinter[]>([]);
  const [name, setName] = useState("");
  const [uri, setUri] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const refresh = useCallback(async () => {
    if (!token) return;
    try { setPrinters(await listPrinters(token)); setError(null); }
    catch (cause) { setError(cause instanceof Error ? cause.message : "Não foi possível listar impressoras"); }
  }, [token]);
  useEffect(() => {
    if (!token) return;
    let cancelled = false;
    void listPrinters(token).then((items) => { if (!cancelled) setPrinters(items); })
      .catch((cause: unknown) => { if (!cancelled) setError(cause instanceof Error ? cause.message : "Não foi possível listar impressoras"); });
    return () => { cancelled = true; };
  }, [token]);
  async function add(event: FormEvent) {
    event.preventDefault(); if (!token) return;
    setBusy(true); setError(null); setNotice(null);
    try { await registerPrinter(token,name,uri); setName(""); setUri(""); await refresh(); }
    catch (cause) { setError(cause instanceof Error ? cause.message : "Falha ao cadastrar impressora"); }
    finally { setBusy(false); }
  }
  async function test(printer: NetworkPrinter) {
    if (!token || !window.confirm(`Imprimir uma página de teste em ${printer.name}?`)) return;
    setBusy(true); setError(null); setNotice(null);
    try { await testPrinter(token,printer.id); setNotice(`Página de teste enviada para ${printer.name}.`); }
    catch (cause) { setError(cause instanceof Error ? cause.message : "Falha na impressão"); }
    finally { setBusy(false); }
  }
  async function remove(printer: NetworkPrinter) {
    if (!token || !window.confirm(`Remover ${printer.name} do catálogo?`)) return;
    setBusy(true); setError(null);
    try { await deletePrinter(token,printer.id); await refresh(); }
    catch (cause) { setError(cause instanceof Error ? cause.message : "Falha ao remover impressora"); }
    finally { setBusy(false); }
  }
  return <div>
    <div className="page-header"><h2>Impressoras de rede</h2><span className="muted">IPP / IPPS</span></div>
    {canManage && <form className="card channel-form" onSubmit={(event) => void add(event)}>
      <h3>Adicionar impressora</h3>
      <p className="muted">O administrador do servidor precisa liberar o host em MESSAGING_PRINTER_ALLOWED_HOSTS. A impressora deve aceitar PDF.</p>
      <label>Nome<input value={name} maxLength={120} onChange={(event) => setName(event.target.value)} required /></label>
      <label>URI IPP<input value={uri} maxLength={512} onChange={(event) => setUri(event.target.value)} placeholder="ipps://impressora.local:631/ipp/print" required /></label>
      <button disabled={busy}>Cadastrar</button>
    </form>}
    {error && <p className="error" role="alert">{error}</p>}
    {notice && <p role="status">{notice}</p>}
    <table><thead><tr><th>Nome</th><th>URI</th><th>Ações</th></tr></thead><tbody>
      {printers.map((printer) => <tr key={printer.id}><td>{printer.name}</td><td className="mono">{printer.ippUri}</td><td>
        <button disabled={!canManage || busy} onClick={() => void test(printer)}>Página de teste</button>{" "}
        <button disabled={!canManage || busy} onClick={() => void remove(printer)}>Remover</button>
      </td></tr>)}
      {!printers.length && <tr><td colSpan={3} className="muted">Nenhuma impressora cadastrada.</td></tr>}
    </tbody></table>
  </div>;
}
