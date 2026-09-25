import { useState, type FormEvent } from "react";
import { exportAuditEvents, searchAuditEvents, type AuditEvent } from "../api/client";
import { useAuth } from "../auth/AuthContext";
import { friendlyError } from "../lib/errors";
import { formatDateTime, humanize } from "../lib/format";
import { maskIp, maskSensitive, shortId } from "../lib/mask";
import { auditQuery, EMPTY_AUDIT_FILTERS, type AuditFilters } from "../lib/query";
import { Dialog } from "../ui/Dialog";
import { Badge, EmptyState, ErrorBanner, Notice, PageHeader, Skeleton } from "../ui/Feedback";
import { Pagination } from "../ui/Pagination";
import { useResource } from "../ui/useResource";

const PAGE_SIZE = 25;
const RESOURCE_TYPES = ["CHANNEL", "CONTACT", "GROUP", "PRINTER", "INTEGRATION", "CALLBACK", "USER", "SESSION", "MESSAGE", "ENDPOINT"];

export function AuditPage() {
  const { token } = useAuth();
  const [draft, setDraft] = useState<AuditFilters>(EMPTY_AUDIT_FILTERS);
  const [applied, setApplied] = useState<AuditFilters>(EMPTY_AUDIT_FILTERS);
  const [page, setPage] = useState(0);
  const [notice, setNotice] = useState<string | null>(null);
  const [selected, setSelected] = useState<AuditEvent | null>(null);
  const [revealed, setRevealed] = useState(false);
  const [exporting, setExporting] = useState(false);
  const list = useResource(() => searchAuditEvents(token!, { ...auditQuery(applied), page, size: PAGE_SIZE }), [token, applied, page]);

  function update<K extends keyof AuditFilters>(key: K, value: string) { setDraft((current) => ({ ...current, [key]: value })); }
  function apply(event: FormEvent) { event.preventDefault(); setPage(0); setApplied(draft); }
  function clear() { setDraft(EMPTY_AUDIT_FILTERS); setApplied(EMPTY_AUDIT_FILTERS); setPage(0); }

  async function download(format: "csv" | "json") {
    if (!token) return;
    setExporting(true);
    try {
      const blob = await exportAuditEvents(token, auditQuery(applied), format);
      const url = URL.createObjectURL(blob);
      const link = document.createElement("a");
      link.href = url; link.download = `rastreabilidade-${new Date().toISOString().slice(0, 10)}.${format}`;
      document.body.append(link); link.click(); link.remove(); URL.revokeObjectURL(url);
      setNotice(`Exportação ${format.toUpperCase()} concluída (até 5.000 registros mais recentes do filtro atual).`);
    } catch (cause) { setNotice(friendlyError(cause)); } finally { setExporting(false); }
  }

  const items = list.data?.items ?? [];
  const activeFilters = Object.values(applied).filter(Boolean).length;
  return <div>
    <PageHeader title="Rastreabilidade" description="Histórico imutável (append-only) de tudo que muda na sua operação: quem, o quê, quando, de onde e com que resultado."
      actions={<><button onClick={() => void download("csv")} disabled={exporting}>Exportar CSV</button><button onClick={() => void download("json")} disabled={exporting}>Exportar JSON</button></>} />
    <form className="filter-panel" onSubmit={apply} aria-label="Filtros de rastreabilidade">
      <label>Buscar<input type="search" value={draft.q} placeholder="ação, ator, recurso, detalhes" onChange={(event) => update("q", event.target.value)} /></label>
      <label>De<input type="date" value={draft.from} onChange={(event) => update("from", event.target.value)} /></label>
      <label>Até<input type="date" value={draft.to} onChange={(event) => update("to", event.target.value)} /></label>
      <label>Tipo (ação)<input value={draft.action} placeholder="ex.: INTEGRATION_CREATED" onChange={(event) => update("action", event.target.value.toUpperCase())} /></label>
      <label>Ator<input value={draft.actor} placeholder="id do usuário ou client_id" onChange={(event) => update("actor", event.target.value)} /></label>
      <label>Integração (id)<input value={draft.integrationId} placeholder="UUID" onChange={(event) => update("integrationId", event.target.value)} /></label>
      <label>Recurso<select value={draft.resourceType} onChange={(event) => update("resourceType", event.target.value)}><option value="">Todos</option>{RESOURCE_TYPES.map((type) => <option key={type}>{type}</option>)}</select></label>
      <label>ID do recurso<input value={draft.resourceId} onChange={(event) => update("resourceId", event.target.value)} /></label>
      <label>Resultado<select value={draft.result} onChange={(event) => update("result", event.target.value)}><option value="">Todos</option><option value="SUCCESS">Sucesso</option><option value="FAILURE">Falha</option><option value="DENIED">Negado</option></select></label>
      <label>Request ID<input value={draft.requestId} placeholder="UUID do X-Request-Id" onChange={(event) => update("requestId", event.target.value)} /></label>
      <div className="filter-actions"><button className="primary">Aplicar filtros</button><button type="button" onClick={clear}>Limpar</button></div>
    </form>
    <Notice message={notice} />
    <ErrorBanner message={list.error} onRetry={list.reload} />
    <p className="muted" aria-live="polite">{list.loading ? "Carregando…" : `${list.data?.total ?? 0} evento(s)${activeFilters ? ` com ${activeFilters} filtro(s)` : ""}`}</p>
    {list.loading && !list.data ? <Skeleton rows={6} label="Carregando eventos" /> : items.length === 0
      ? <EmptyState title="Nenhum evento encontrado">{activeFilters ? "Ajuste ou limpe os filtros." : "As ações administrativas aparecerão aqui conforme forem realizadas."}</EmptyState> :
      <div className="table-wrap"><table><caption className="sr-only">Eventos de auditoria</caption>
        <thead><tr><th scope="col">Quando</th><th scope="col">Ação</th><th scope="col">Resultado</th><th scope="col">Ator</th><th scope="col">Recurso</th><th scope="col">Detalhes</th><th scope="col"><span className="sr-only">Abrir</span></th></tr></thead>
        <tbody>{items.map((event) => <tr key={event.id}>
          <td>{formatDateTime(event.createdAt)}</td><td><strong>{humanize(event.action)}</strong></td><td><Badge value={event.result} /></td>
          <td className="mono">{shortId(event.actorId) || "—"}</td><td>{event.resourceType}{event.resourceId && <><br /><small className="muted mono">{shortId(event.resourceId)}</small></>}</td>
          <td className="details-cell">{maskSensitive(event.details)}</td>
          <td><button onClick={() => { setSelected(event); setRevealed(false); }} aria-label={`Ver detalhes de ${humanize(event.action)}`}>Ver</button></td>
        </tr>)}</tbody></table></div>}
    <Pagination page={page} size={PAGE_SIZE} total={list.data?.total ?? 0} onPage={setPage} loading={list.loading} />

    <Dialog open={selected !== null} title="Detalhe do evento" onClose={() => setSelected(null)} wide>
      {selected && <>
        <dl className="detail-list">
          <div><dt>Ação</dt><dd>{selected.action}</dd></div><div><dt>Resultado</dt><dd><Badge value={selected.result} /></dd></div>
          <div><dt>Quando</dt><dd>{formatDateTime(selected.createdAt)}</dd></div><div><dt>Recurso</dt><dd>{selected.resourceType} {revealed ? selected.resourceId : shortId(selected.resourceId)}</dd></div>
          <div><dt>Ator</dt><dd className="mono">{revealed ? selected.actorId : shortId(selected.actorId)}</dd></div><div><dt>Integração</dt><dd className="mono">{selected.integrationId ? (revealed ? selected.integrationId : shortId(selected.integrationId)) : "—"}</dd></div>
          <div><dt>Request ID</dt><dd className="mono">{selected.requestId ?? "—"}</dd></div><div><dt>Origem (IP)</dt><dd className="mono">{revealed ? selected.ip : maskIp(selected.ip)}</dd></div>
          <div className="span-2"><dt>Detalhes</dt><dd>{revealed ? selected.details : maskSensitive(selected.details)}</dd></div>
          {selected.error && <div className="span-2"><dt>Erro (sanitizado)</dt><dd>{revealed ? selected.error : maskSensitive(selected.error)}</dd></div>}
        </dl>
        <p className="muted">Dados pessoais e trechos parecidos com credenciais ficam mascarados por padrão. Segredos nunca são gravados na trilha.</p>
        <div className="dialog-actions"><button onClick={() => setRevealed((value) => !value)} aria-pressed={revealed}>{revealed ? "Mascarar dados" : "Revelar dados"}</button>
          {selected.requestId && <button onClick={() => { update("requestId", selected.requestId!); setApplied({ ...applied, requestId: selected.requestId! }); setPage(0); setSelected(null); }}>Ver eventos desta requisição</button>}
          <button className="primary" onClick={() => setSelected(null)}>Fechar</button></div></>}
    </Dialog>
  </div>;
}
