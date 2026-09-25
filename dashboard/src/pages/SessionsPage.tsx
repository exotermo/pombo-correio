import { useState } from "react";
import { listDashboardSessions, revokeAllDashboardSessions, revokeDashboardSession } from "../api/client";
import { useAuth } from "../auth/AuthContext";
import { friendlyError } from "../lib/errors";
import { formatDateTime, relativeTime } from "../lib/format";
import { maskIp } from "../lib/mask";
import { ConfirmDialog } from "../ui/Dialog";
import { Badge, EmptyState, ErrorBanner, Notice, PageHeader, Skeleton } from "../ui/Feedback";
import { Pagination } from "../ui/Pagination";
import { useResource } from "../ui/useResource";

const PAGE_SIZE = 20;

export function SessionsPage() {
  const { token } = useAuth();
  const [page, setPage] = useState(0);
  const [includeInactive, setIncludeInactive] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  const [confirmAll, setConfirmAll] = useState(false);
  const [now] = useState(() => Date.now());
  const list = useResource(() => listDashboardSessions(token!, { includeInactive, page, size: PAGE_SIZE }), [token, includeInactive, page]);

  async function revoke(id: string) {
    if (!token) return;
    try { await revokeDashboardSession(token, id); setNotice("Sessão encerrada."); list.reload(); }
    catch (cause) { setNotice(friendlyError(cause)); }
  }
  const items = list.data?.items ?? [];
  return <div>
    <PageHeader title="Sessões" description="Acessos ativos ao console. Encerrar uma sessão a invalida em poucos segundos, em qualquer dispositivo."
      actions={<><button onClick={list.reload} disabled={list.loading}>Atualizar</button><button className="danger-solid" onClick={() => setConfirmAll(true)}>Encerrar todas as outras sessões</button></>} />
    <div className="toolbar"><label className="check-row"><input type="checkbox" checked={includeInactive} onChange={(event) => { setIncludeInactive(event.target.checked); setPage(0); }} />Mostrar encerradas e expiradas</label></div>
    <Notice message={notice} />
    <ErrorBanner message={list.error} onRetry={list.reload} />
    {list.loading && !list.data ? <Skeleton label="Carregando sessões" /> : items.length === 0 ? <EmptyState title="Nenhuma sessão" /> :
      <div className="table-wrap"><table><caption className="sr-only">Sessões do console</caption>
        <thead><tr><th scope="col">Usuário</th><th scope="col">Origem</th><th scope="col">Navegador</th><th scope="col">Iniciada</th><th scope="col">Última atividade</th><th scope="col">Estado</th><th scope="col">Ações</th></tr></thead>
        <tbody>{items.map((session) => <tr key={session.id}>
          <td>{session.email}</td><td className="mono">{maskIp(session.ip)}</td><td className="ua">{session.userAgent ?? "—"}</td>
          <td>{formatDateTime(session.createdAt)}</td><td title={formatDateTime(session.lastSeenAt)}>{relativeTime(session.lastSeenAt)}</td>
          <td>{session.current ? <Badge value="ESTA SESSÃO" kind="active" /> : session.revokedAt ? <Badge value="ENCERRADA" kind="revoked" /> : new Date(session.expiresAt).getTime() < now ? <Badge value="EXPIRADA" kind="disabled" /> : <Badge value="ATIVA" kind="active" />}</td>
          <td>{!session.current && !session.revokedAt && <button onClick={() => void revoke(session.id)}>Encerrar</button>}</td>
        </tr>)}</tbody></table></div>}
    <Pagination page={page} size={PAGE_SIZE} total={list.data?.total ?? 0} onPage={setPage} loading={list.loading} />
    <ConfirmDialog open={confirmAll} danger title="Encerrar todas as outras sessões?" confirmLabel="Encerrar sessões"
      message={<p>Todos os outros usuários (e os seus outros dispositivos) serão desconectados e precisarão entrar de novo. A sua sessão atual é mantida.</p>}
      onCancel={() => setConfirmAll(false)} onConfirm={async () => { if (!token) return; const result = await revokeAllDashboardSessions(token, { keepCurrent: true }); setConfirmAll(false); setNotice(`${result.revoked} sessão(ões) encerrada(s).`); list.reload(); }} />
  </div>;
}
