import { useEffect, useState } from "react";
import { listCallbacks, listDeliveries, listDeliveryAttempts, retryCallback, type CallbackDelivery } from "../api/client";
import { useAuth } from "../auth/AuthContext";
import { friendlyError } from "../lib/errors";
import { formatDateTime } from "../lib/format";
import { shortId } from "../lib/mask";
import { can } from "../lib/permissions";
import { Dialog } from "../ui/Dialog";
import { Badge, EmptyState, ErrorBanner, Notice, PageHeader, Skeleton } from "../ui/Feedback";
import { Pagination } from "../ui/Pagination";
import { useResource } from "../ui/useResource";

const PAGE_SIZE = 25;
const ALL_STATUSES = ["PENDING", "RETRY", "DONE", "DEAD", "FAILED"];

/** Same table for two screens: every webhook event (mode "events") or only what needs attention (mode "failures"). */
export function DeliveriesPage({ mode }: { mode: "events" | "failures" }) {
  const { token, role } = useAuth();
  const canRetry = can(role, "callbacks:manage");
  const failures = mode === "failures";
  const [status, setStatus] = useState(failures ? "" : "");
  const [callbackId, setCallbackId] = useState("");
  const [page, setPage] = useState(0);
  const [notice, setNotice] = useState<string | null>(null);
  const [inspect, setInspect] = useState<CallbackDelivery | null>(null);
  const effectiveStatuses = failures ? ["DEAD", "RETRY", "FAILED"] : ALL_STATUSES;
  const callbacks = useResource(() => listCallbacks(token!, { size: 100 }), [token]);
  // "failures" without a chosen status shows dead letters first; RETRY/FAILED are selectable from the filter.
  const shownStatus = status || (failures ? "DEAD" : "");
  const list = useResource(() => listDeliveries(token!, { status: shownStatus, page, size: PAGE_SIZE }, callbackId || undefined), [token, shownStatus, callbackId, page]);
  const labelOf = (id: string) => callbacks.data?.items.find((callback) => callback.id === id)?.description || shortId(id);

  async function retry(delivery: CallbackDelivery) {
    if (!token) return;
    try { const result = await retryCallback(token, delivery.callbackId, delivery.id); setNotice(`${result.requeued} entrega recolocada na fila.`); list.reload(); }
    catch (cause) { setNotice(friendlyError(cause)); }
  }

  const items = list.data?.items ?? [];
  const waiting = items.some((delivery) => delivery.status === "PENDING" || delivery.status === "RETRY" || delivery.status === "CLAIMED" || delivery.status === "RUNNING");
  const { reload } = list;
  // While anything is still in flight the table refreshes itself, so a queued test shows its outcome without a manual reload.
  useEffect(() => {
    if (!waiting) return;
    const timer = window.setInterval(reload, 5000);
    return () => window.clearInterval(timer);
  }, [waiting, reload]);
  return <div>
    <PageHeader title={failures ? "Falhas e retries" : "Eventos de webhook"}
      description={failures ? "Entregas que falharam ou estão em nova tentativa. Corrija o destino e reenvie; após o limite de tentativas a entrega vai para dead-letter." : "Histórico de tudo que foi enviado aos seus webhooks, com status e tentativas."}
      actions={<button onClick={list.reload} disabled={list.loading}>{list.loading ? "Atualizando…" : "Atualizar"}</button>} />
    <form className="toolbar" onSubmit={(event) => event.preventDefault()}>
      <label>Status<select value={status} onChange={(event) => { setStatus(event.target.value); setPage(0); }}>
        <option value="">{failures ? "Dead-letter (padrão)" : "Todos"}</option>{effectiveStatuses.map((value) => <option key={value}>{value}</option>)}</select></label>
      <label>Webhook<select value={callbackId} onChange={(event) => { setCallbackId(event.target.value); setPage(0); }}>
        <option value="">Todos</option>{callbacks.data?.items.map((callback) => <option key={callback.id} value={callback.id}>{callback.description || callback.url}</option>)}</select></label>
    </form>
    <Notice message={notice} />
    <ErrorBanner message={list.error} onRetry={list.reload} />
    {list.loading && !list.data ? <Skeleton label="Carregando entregas" /> : items.length === 0 ? <EmptyState title={failures ? "Nenhuma falha 🎉" : "Nenhum evento enviado ainda"}>{failures ? "Todas as entregas recentes foram concluídas." : "Os eventos aparecem aqui quando mensagens chegam e há um webhook ativo."}</EmptyState> :
      <div className="table-wrap"><table><caption className="sr-only">Entregas de webhook</caption>
        <thead><tr><th scope="col">Criado</th><th scope="col">Webhook</th><th scope="col">Evento</th><th scope="col">Status</th><th scope="col">Tentativas</th><th scope="col">Último erro</th><th scope="col">Ações</th></tr></thead>
        <tbody>{items.map((delivery) => <tr key={delivery.id}>
          <td>{formatDateTime(delivery.createdAt)}</td><td>{labelOf(delivery.callbackId)}</td><td>{delivery.eventType}<br /><small className="muted mono">{shortId(delivery.id)}</small></td>
          <td><Badge value={delivery.status} />{delivery.nextAttemptAt && <small className="muted"><br />próxima: {formatDateTime(delivery.nextAttemptAt)}</small>}</td>
          <td>{delivery.attempt}/{delivery.maxAttempts}{delivery.lastStatusCode ? <small className="muted"> · HTTP {delivery.lastStatusCode}</small> : null}</td>
          <td>{delivery.lastError ?? "—"}</td>
          <td className="table-actions"><button onClick={() => setInspect(delivery)}>Tentativas</button>
            {canRetry && (delivery.status === "DEAD" || delivery.status === "FAILED") && <button onClick={() => void retry(delivery)}>Reenviar</button>}</td>
        </tr>)}</tbody></table></div>}
    <Pagination page={page} size={PAGE_SIZE} total={list.data?.total ?? 0} onPage={setPage} loading={list.loading} />
    {inspect && <AttemptsDialog delivery={inspect} onClose={() => setInspect(null)} />}
  </div>;
}

function AttemptsDialog({ delivery, onClose }: { delivery: CallbackDelivery; onClose: () => void }) {
  const { token } = useAuth();
  const attempts = useResource(() => listDeliveryAttempts(token!, delivery.id), [token, delivery.id]);
  return <Dialog open title="Histórico de tentativas" onClose={onClose} wide>
    <p className="muted">Entrega <span className="mono">{delivery.id}</span> · evento {delivery.eventType}</p>
    <ErrorBanner message={attempts.error} onRetry={attempts.reload} />
    {attempts.loading && !attempts.data ? <Skeleton rows={3} /> : (attempts.data?.length ?? 0) === 0 ? <EmptyState title="Nenhuma tentativa registrada" /> :
      <div className="table-wrap"><table><caption className="sr-only">Tentativas de envio</caption><thead><tr><th scope="col">#</th><th scope="col">Quando</th><th scope="col">Resultado</th><th scope="col">HTTP</th><th scope="col">Duração</th><th scope="col">Erro</th></tr></thead>
        <tbody>{attempts.data!.map((attempt) => <tr key={`${attempt.attempt}-${attempt.startedAt}`}><td>{attempt.attempt}</td><td>{formatDateTime(attempt.startedAt)}</td><td><Badge value={attempt.outcome} /></td><td>{attempt.httpStatus ?? "—"}</td><td>{attempt.durationMs} ms</td><td>{attempt.error ?? "—"}</td></tr>)}</tbody></table></div>}
    <div className="dialog-actions"><button className="primary" onClick={onClose}>Fechar</button></div>
  </Dialog>;
}
