import { useState, type FormEvent } from "react";
import { changeDashboardUserRole, deleteDashboardUser, inviteDashboardUser, listDashboardUsers, setDashboardUserEnabled, type DashboardUser, type DashboardUserRole } from "../api/client";
import { useAuth } from "../auth/AuthContext";
import { friendlyError } from "../lib/errors";
import { formatDateTime, relativeTime } from "../lib/format";
import { assignableRoles, canManageUser, ROLE_LABELS, DASHBOARD_ROLES } from "../lib/permissions";
import { ConfirmDialog, Dialog } from "../ui/Dialog";
import { Badge, EmptyState, ErrorBanner, Notice, PageHeader, Skeleton } from "../ui/Feedback";
import { Pagination } from "../ui/Pagination";
import { useResource } from "../ui/useResource";

const PAGE_SIZE = 20;
type Pending = { kind: "disable" | "enable" | "delete"; user: DashboardUser } | null;

export function UsersPage() {
  const { token, role, userId } = useAuth();
  const [page, setPage] = useState(0);
  const [search, setSearch] = useState("");
  const [roleFilter, setRoleFilter] = useState("");
  const [statusFilter, setStatusFilter] = useState("");
  const [notice, setNotice] = useState<string | null>(null);
  const [inviting, setInviting] = useState(false);
  const [pending, setPending] = useState<Pending>(null);
  const list = useResource(() => listDashboardUsers(token!, { q: search, role: roleFilter, status: statusFilter, page, size: PAGE_SIZE, sort: "createdAt,asc" }), [token, search, roleFilter, statusFilter, page]);
  const grantable = assignableRoles(role);

  async function changeRole(user: DashboardUser, next: DashboardUserRole) {
    if (!token || next === user.role) return;
    try { await changeDashboardUserRole(token, user.id, next); setNotice(`Papel de ${user.email} alterado para ${ROLE_LABELS[next]}. As sessões dele foram encerradas.`); list.reload(); }
    catch (cause) { setNotice(friendlyError(cause)); list.reload(); }
  }
  async function runPending() {
    if (!pending || !token) return;
    const { kind, user } = pending;
    if (kind === "delete") await deleteDashboardUser(token, user.id); else await setDashboardUserEnabled(token, user.id, kind === "enable");
    setNotice(kind === "delete" ? `${user.email} removido.` : kind === "enable" ? `${user.email} reativado.` : `${user.email} desativado e desconectado.`);
    setPending(null); list.reload();
  }

  const items = list.data?.items ?? [];
  return <div>
    <PageHeader title="Usuários" description="Quem acessa o console deste tenant, com papéis e permissões. O login exige senha e autenticador (TOTP)."
      actions={<>{grantable.length > 0 && <button className="primary" onClick={() => setInviting(true)}>Convidar usuário</button>}</>} />
    <form className="toolbar" role="search" onSubmit={(event) => event.preventDefault()}>
      <label>Buscar por e-mail<input type="search" value={search} onChange={(event) => { setSearch(event.target.value); setPage(0); }} /></label>
      <label>Papel<select value={roleFilter} onChange={(event) => { setRoleFilter(event.target.value); setPage(0); }}><option value="">Todos</option>{DASHBOARD_ROLES.map((value) => <option key={value} value={value}>{ROLE_LABELS[value]}</option>)}</select></label>
      <label>Status<select value={statusFilter} onChange={(event) => { setStatusFilter(event.target.value); setPage(0); }}><option value="">Todos</option><option value="ACTIVE">Ativos</option><option value="INVITED">Convidados</option><option value="DISABLED">Desativados</option></select></label>
    </form>
    <Notice message={notice} />
    <ErrorBanner message={list.error} onRetry={list.reload} />
    {list.loading && !list.data ? <Skeleton label="Carregando usuários" /> : items.length === 0 ? <EmptyState title="Nenhum usuário encontrado" /> :
      <div className="table-wrap"><table><caption className="sr-only">Usuários do tenant</caption>
        <thead><tr><th scope="col">E-mail</th><th scope="col">Papel</th><th scope="col">Status</th><th scope="col">MFA</th><th scope="col">Último acesso</th><th scope="col">Ações</th></tr></thead>
        <tbody>{items.map((user) => {
          const manageable = canManageUser(role, user.role) && user.id !== userId;
          return <tr key={user.id}>
            <td>{user.email}{user.id === userId && <small className="muted"> (você)</small>}</td>
            <td>{manageable ? <label className="inline-select"><span className="sr-only">Papel de {user.email}</span>
              <select value={user.role} onChange={(event) => void changeRole(user, event.target.value as DashboardUserRole)}>
                {[...new Set([user.role, ...grantable])].map((value) => <option key={value} value={value} disabled={!grantable.includes(value) && value !== user.role}>{ROLE_LABELS[value]}</option>)}</select></label> : ROLE_LABELS[user.role]}</td>
            <td><Badge value={user.status} /></td><td>{user.mfaEnabled ? "ativo" : "pendente"}</td>
            <td title={formatDateTime(user.lastLoginAt)}>{relativeTime(user.lastLoginAt)}</td>
            <td className="table-actions">{manageable ? <>
              {user.status === "DISABLED" ? <button onClick={() => setPending({ kind: "enable", user })}>Reativar</button> : <button onClick={() => setPending({ kind: "disable", user })}>Desativar</button>}
              <button className="danger-button" onClick={() => setPending({ kind: "delete", user })}>Remover</button></> : <span className="muted">—</span>}</td>
          </tr>;
        })}</tbody></table></div>}
    <Pagination page={page} size={PAGE_SIZE} total={list.data?.total ?? 0} onPage={setPage} loading={list.loading} />
    {inviting && <InviteDialog roles={grantable} onClose={() => setInviting(false)} onInvited={(email) => { setInviting(false); setNotice(`Convite enviado para ${email}. O link expira em 24 horas.`); list.reload(); }} />}
    <ConfirmDialog open={pending !== null} danger={pending?.kind !== "enable"}
      title={pending?.kind === "delete" ? "Remover usuário?" : pending?.kind === "disable" ? "Desativar usuário?" : "Reativar usuário?"}
      confirmLabel={pending?.kind === "delete" ? "Remover definitivamente" : pending?.kind === "disable" ? "Desativar" : "Reativar"}
      message={pending?.kind === "delete" ? <p><strong>{pending.user.email}</strong> será removido e desconectado. O histórico de auditoria é preservado. Esta ação não pode ser desfeita.</p>
        : pending?.kind === "disable" ? <p><strong>{pending.user.email}</strong> perde o acesso e todas as sessões dele são encerradas na hora.</p> : <p><strong>{pending?.user.email}</strong> poderá entrar novamente.</p>}
      onConfirm={runPending} onCancel={() => setPending(null)} />
  </div>;
}

function InviteDialog({ roles, onClose, onInvited }: { roles: readonly DashboardUserRole[]; onClose: () => void; onInvited: (email: string) => void }) {
  const { token } = useAuth();
  const [email, setEmail] = useState("");
  const [role, setRole] = useState<DashboardUserRole>(roles.includes("VIEWER") ? "VIEWER" : roles[0]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  async function submit(event: FormEvent) {
    event.preventDefault();
    if (!token) return;
    setBusy(true); setError(null);
    try { await inviteDashboardUser(token, email, role); onInvited(email); }
    catch (cause) { setError(friendlyError(cause)); } finally { setBusy(false); }
  }
  return <Dialog open title="Convidar usuário" onClose={onClose}>
    <form onSubmit={(event) => void submit(event)}>
      <label>E-mail<input type="email" required autoComplete="off" value={email} onChange={(event) => setEmail(event.target.value)} /></label>
      <label>Papel<select value={role} onChange={(event) => setRole(event.target.value as DashboardUserRole)}>{roles.map((value) => <option key={value} value={value}>{ROLE_LABELS[value]}</option>)}</select></label>
      <p className="muted">O convidado recebe um link de uso único por e-mail para definir a senha e configurar o autenticador.</p>
      {error && <p className="error" role="alert">{error}</p>}
      <div className="dialog-actions"><button type="button" onClick={onClose}>Cancelar</button><button className="primary" disabled={busy || !email}>{busy ? "Enviando…" : "Enviar convite"}</button></div>
    </form>
  </Dialog>;
}
