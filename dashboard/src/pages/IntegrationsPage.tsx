import { useEffect, useMemo, useState, type FormEvent } from "react";
import { BASE_URL, createIntegration, listCallbacks, listIntegrationEvents, listIntegrations, registerCallback, revokeIntegration, rotateIntegrationSecret,
  getOfflineReplies, setIntegrationStatus, setOfflineReplies, testCallback, updateIntegration, type CallbackSubscription, type Integration, type IntegrationType } from "../api/client";
import { useAuth } from "../auth/AuthContext";
import { formatDateTime, relativeTime } from "../lib/format";
import { friendlyError } from "../lib/errors";
import { oauthCurlExample } from "../lib/oauth";
import { can } from "../lib/permissions";
import { ConfirmDialog, Dialog } from "../ui/Dialog";
import { CopyButton } from "../ui/CopyButton";
import { Badge, EmptyState, ErrorBanner, Notice, PageHeader, Skeleton } from "../ui/Feedback";
import { Pagination } from "../ui/Pagination";
import { SecretDialog } from "../ui/SecretDialog";
import { useResource } from "../ui/useResource";

const ALL_SCOPES = ["messages:read", "messages:send", "messages:receive", "channels:read", "channels:manage", "contacts:read", "groups:read", "callbacks:receive", "audit:read", "tasks:read", "tasks:create", "tasks:execute"];
const AI_FORBIDDEN = ["channels:manage", "audit:read"];
const AI_AGENT_SCOPES = ["messages:read", "messages:send", "messages:receive", "callbacks:receive", "tasks:read", "tasks:create", "tasks:execute"];
const TYPE_ICON: Record<IntegrationType, string> = { AI_AGENT: "IA", CRM: "C", ERP: "E", AUTOMATION: "A", CUSTOM: "✦" };
const PAGE_SIZE = 12;

type Secret = { title: string; lines: { label: string; value: string }[] } | null;
type Pending = { kind: "rotate" | "disable" | "revoke"; item: Integration } | null;

export function IntegrationsPage() {
  const { token, role } = useAuth();
  const canManage = can(role, "integrations:manage");
  const canWebhooks = can(role, "callbacks:manage");
  const [status, setStatus] = useState("");
  const [search, setSearch] = useState("");
  const [page, setPage] = useState(0);
  const [notice, setNotice] = useState<string | null>(null);
  const [secret, setSecret] = useState<Secret>(null);
  const [pending, setPending] = useState<Pending>(null);
  const [creating, setCreating] = useState(false);
  const [editing, setEditing] = useState<Integration | null>(null);
  const [eventsOf, setEventsOf] = useState<Integration | null>(null);
  const [webhookFor, setWebhookFor] = useState<Integration | null>(null);

  const list = useResource(() => listIntegrations(token!, { status, q: search, page, size: PAGE_SIZE }), [token, status, search, page]);
  const callbacks = useResource(() => listCallbacks(token!, { size: 100 }), [token]);
  const byIntegration = useMemo(() => {
    const map = new Map<string, CallbackSubscription>();
    for (const callback of callbacks.data?.items ?? []) if (callback.integrationId) map.set(callback.integrationId, callback);
    return map;
  }, [callbacks.data]);

  function refresh() { list.reload(); callbacks.reload(); }

  async function runPending() {
    if (!pending || !token) return;
    const { kind, item } = pending;
    if (kind === "rotate") {
      const result = await rotateIntegrationSecret(token, item.id);
      setSecret({ title: `Novo secret de ${item.name}`, lines: [{ label: "client_id", value: result.clientId }, { label: "client_secret", value: result.clientSecret }] });
      setNotice("Secret rotacionado: o anterior deixou de funcionar imediatamente.");
    } else if (kind === "disable") { await setIntegrationStatus(token, item.id, false); setNotice(`${item.name} desativada. Ela não consegue mais emitir tokens.`); }
    else { await revokeIntegration(token, item.id); setNotice(`${item.name} revogada permanentemente.`); }
    setPending(null); refresh();
  }

  async function enable(item: Integration) {
    if (!token) return;
    try { await setIntegrationStatus(token, item.id, true); setNotice(`${item.name} ativada.`); refresh(); }
    catch (cause) { setNotice(friendlyError(cause)); }
  }

  async function sendTest(item: Integration, callback: CallbackSubscription) {
    if (!token) return;
    try { await testCallback(token, callback.id); setNotice(`Evento de teste enfileirado para ${item.name}. Acompanhe o resultado em “Eventos de webhook”.`); }
    catch (cause) { setNotice(friendlyError(cause)); }
  }

  const items = list.data?.items ?? [];
  return <div>
    <PageHeader title="Integrações" description="Conecte agentes de IA, CRM, ERP e automações com credenciais e permissões isoladas por tenant."
      actions={<><button onClick={refresh} disabled={list.loading}>{list.loading ? "Atualizando…" : "Atualizar"}</button>{canManage && <button className="primary" onClick={() => setCreating(true)}>Nova integração</button>}</>} />
    <form className="toolbar" role="search" onSubmit={(event) => event.preventDefault()}>
      <label>Buscar<input type="search" value={search} placeholder="Nome ou slug" onChange={(event) => { setSearch(event.target.value); setPage(0); }} /></label>
      <label>Status<select value={status} onChange={(event) => { setStatus(event.target.value); setPage(0); }}>
        <option value="">Todos</option><option value="ACTIVE">Ativas</option><option value="DISABLED">Desativadas</option><option value="REVOKED">Revogadas</option></select></label>
    </form>
    <Notice message={notice} />
    <ErrorBanner message={list.error} onRetry={list.reload} />
    {list.loading && !list.data ? <Skeleton rows={4} label="Carregando integrações" /> : items.length === 0
      ? <EmptyState title="Nenhuma integração encontrada">{canManage ? "Crie a primeira para conectar um agente de IA ou outro sistema." : "Peça a um administrador para criar uma integração."}</EmptyState>
      : <div className="integration-grid">{items.map((item) => {
        const callback = byIntegration.get(item.id);
        const active = item.status === "ACTIVE";
        return <article className="integration-card" key={item.id} aria-labelledby={`int-${item.id}`}>
          <div className="integration-card-head">
            <div className="integration-icon" aria-hidden="true">{TYPE_ICON[item.integrationType]}</div>
            <div><h3 id={`int-${item.id}`}>{item.name}</h3><small className="muted">{item.integrationType} · {item.slug}</small></div>
            <Badge value={item.status} />
          </div>
          <p>{item.description || "Sem descrição cadastrada."}</p>
          <div className="scope-chips" aria-label="Permissões">{item.scopes.length ? item.scopes.map((scope) => <span key={scope}>{scope}</span>) : <span>sem permissões</span>}</div>
          <dl className="stats">
            <div><dt>Última atividade</dt><dd title={formatDateTime(item.lastSeenAt)}>{relativeTime(item.lastSeenAt)}</dd></div>
            <div><dt>Eventos</dt><dd>{item.eventCount}</dd></div>
            <div><dt>Falhas</dt><dd className={item.failureCount ? "text-danger" : undefined}>{item.failureCount}</dd></div>
          </dl>
          {callback && <p className="callback-line">Webhook: <Badge value={callback.status} /> <span className="muted">contrato v{callback.contractVersion}</span>{callback.deadDeliveries ? <span className="text-danger"> · {callback.deadDeliveries} falhas</span> : null}</p>}
          <div className="integration-actions">
            <CopyButton text={oauthCurlExample(BASE_URL, item.clientId)} label="Copiar exemplo OAuth" />
            <button onClick={() => setEventsOf(item)}>Eventos</button>
            {canManage && active && <button onClick={() => setPending({ kind: "rotate", item })}>Rotacionar secret</button>}
            {canManage && item.status !== "REVOKED" && (active ? <button onClick={() => setPending({ kind: "disable", item })}>Desativar</button> : <button onClick={() => void enable(item)}>Ativar</button>)}
            {canManage && item.status !== "REVOKED" && <button onClick={() => setEditing(item)}>Editar</button>}
            {canWebhooks && active && !callback && <button onClick={() => setWebhookFor(item)}>Configurar callback</button>}
            {canWebhooks && active && callback && <button onClick={() => void sendTest(item, callback)} disabled={callback.status !== "ACTIVE"}>Testar callback</button>}
            {canManage && item.status !== "REVOKED" && <button className="danger-button" onClick={() => setPending({ kind: "revoke", item })}>Revogar</button>}
          </div>
        </article>;
      })}</div>}
    <Pagination page={page} size={PAGE_SIZE} total={list.data?.total ?? 0} onPage={setPage} loading={list.loading} />

    <ConfirmDialog open={pending !== null} title={pending?.kind === "rotate" ? "Rotacionar secret?" : pending?.kind === "disable" ? "Desativar integração?" : "Revogar integração?"}
      danger={pending?.kind !== "rotate"} confirmLabel={pending?.kind === "rotate" ? "Rotacionar" : pending?.kind === "disable" ? "Desativar" : "Revogar permanentemente"}
      message={pending?.kind === "rotate" ? <p>O secret atual de <strong>{pending.item.name}</strong> deixará de funcionar <strong>imediatamente</strong>. Atualize o sistema conectado com o novo valor.</p>
        : pending?.kind === "disable" ? <p><strong>{pending.item.name}</strong> não poderá mais emitir tokens (os já emitidos expiram em até 15 minutos). Você pode reativá-la depois.</p>
        : <p>Ação <strong>irreversível</strong>: a credencial de <strong>{pending?.item.name}</strong> será destruída e ela nunca mais poderá se autenticar.</p>}
      onConfirm={runPending} onCancel={() => setPending(null)} />
    <SecretDialog secret={secret} onClose={() => setSecret(null)} />
    {creating && <CreateDialog onClose={() => setCreating(false)} onCreated={(created) => {
      setCreating(false); refresh();
      setSecret({ title: `Credenciais de ${created.integration.name}`, lines: [{ label: "client_id", value: created.clientId }, { label: "client_secret", value: created.clientSecret }] });
    }} />}
    {editing && <EditDialog item={editing} onClose={() => setEditing(null)} onSaved={() => { setEditing(null); setNotice("Integração atualizada."); refresh(); }} />}
    {eventsOf && <EventsDialog item={eventsOf} onClose={() => setEventsOf(null)} />}
    {webhookFor && <WebhookDialog item={webhookFor} onClose={() => setWebhookFor(null)} onCreated={(created) => {
      setWebhookFor(null); refresh();
      setSecret({ title: "Secret de assinatura do webhook", lines: [{ label: "id do callback", value: created.id }, { label: "secret (HMAC-SHA256)", value: created.secret ?? "" }] });
    }} />}
  </div>;
}

function ScopePicker({ selected, onChange, type }: { selected: string[]; onChange: (next: string[]) => void; type: IntegrationType }) {
  return <fieldset className="scope-picker"><legend>Permissões</legend>
    {ALL_SCOPES.map((scope) => {
      const forbidden = type === "AI_AGENT" && AI_FORBIDDEN.includes(scope);
      return <label className="check-row" key={scope}><input type="checkbox" disabled={forbidden} checked={selected.includes(scope)}
        onChange={(event) => onChange(event.target.checked ? [...selected, scope] : selected.filter((value) => value !== scope))} />
        <span>{scope}{forbidden && <small className="muted"> (não permitido para agentes de IA)</small>}</span></label>;
    })}
  </fieldset>;
}

function CreateDialog({ onClose, onCreated }: { onClose: () => void; onCreated: (created: Awaited<ReturnType<typeof createIntegration>>) => void }) {
  const { token } = useAuth();
  const [form, setForm] = useState({ slug: "", name: "", description: "", integrationType: "CUSTOM" as IntegrationType, scopes: [] as string[], aiAgent: false });
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  function applyAiAgentPreset() { setForm({ ...form, integrationType: "AI_AGENT", scopes: AI_AGENT_SCOPES, aiAgent: true }); }
  async function submit(event: FormEvent) {
    event.preventDefault();
    if (!token) return;
    setBusy(true); setError(null);
    try {
      onCreated(await createIntegration(token, { slug: form.slug, name: form.name, description: form.description, integrationType: form.integrationType, requestedScopes: form.scopes, ...(form.aiAgent ? { preset: "AI_AGENT" as const } : {}) }));
    } catch (cause) { setError(friendlyError(cause)); } finally { setBusy(false); }
  }
  return <Dialog open title="Nova integração" onClose={onClose} wide>
    <form onSubmit={(event) => void submit(event)}>
      <button type="button" onClick={applyAiAgentPreset}>Usar preset de agente de IA</button>
      <div className="form-grid">
        <label>Nome<input required maxLength={200} value={form.name} onChange={(event) => setForm({ ...form, name: event.target.value })} /></label>
        <label>Slug<input required pattern="[a-z0-9][a-z0-9\-]{1,62}" title="letras minúsculas, números e hífen (2–63)" value={form.slug} onChange={(event) => setForm({ ...form, slug: event.target.value })} /></label>
        <label>Tipo<select value={form.integrationType} onChange={(event) => setForm({ ...form, integrationType: event.target.value as IntegrationType, aiAgent: false })}>{Object.keys(TYPE_ICON).map((type) => <option key={type}>{type}</option>)}</select></label>
      </div>
      <label>Descrição<textarea value={form.description} maxLength={2000} onChange={(event) => setForm({ ...form, description: event.target.value })} /></label>
      <ScopePicker selected={form.scopes} type={form.integrationType} onChange={(scopes) => setForm({ ...form, scopes, aiAgent: false })} />
      {error && <p className="error" role="alert">{error}</p>}
      <div className="dialog-actions"><button type="button" onClick={onClose}>Cancelar</button><button className="primary" disabled={busy || !form.name || !form.slug}>{busy ? "Criando…" : "Criar integração"}</button></div>
    </form>
  </Dialog>;
}

function EditDialog({ item, onClose, onSaved }: { item: Integration; onClose: () => void; onSaved: () => void }) {
  const { token } = useAuth();
  const [name, setName] = useState(item.name);
  const [description, setDescription] = useState(item.description);
  const [scopes, setScopes] = useState(item.scopes);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // "Quando a integração não responde": o próprio pombo responde a pessoa (vazio = desligado)
  const [offline, setOffline] = useState("");
  const [dead, setDead] = useState("");
  const [repliesLoaded, setRepliesLoaded] = useState(false);
  useEffect(() => {
    if (!token) return;
    getOfflineReplies(token, item.id)
      .then((r) => { setOffline(r.offline ?? ""); setDead(r.dead ?? ""); setRepliesLoaded(true); })
      .catch(() => setRepliesLoaded(true));
  }, [token, item.id]);
  async function submit(event: FormEvent) {
    event.preventDefault();
    if (!token) return;
    setBusy(true); setError(null);
    try {
      await updateIntegration(token, item.id, { name, description, requestedScopes: scopes });
      if (repliesLoaded) await setOfflineReplies(token, item.id, { offline: offline.trim() || null, dead: dead.trim() || null });
      onSaved();
    }
    catch (cause) { setError(friendlyError(cause)); } finally { setBusy(false); }
  }
  return <Dialog open title={`Editar ${item.name}`} onClose={onClose} wide>
    <form onSubmit={(event) => void submit(event)}>
      <label>Nome<input required value={name} onChange={(event) => setName(event.target.value)} /></label>
      <label>Descrição<textarea value={description} onChange={(event) => setDescription(event.target.value)} /></label>
      <ScopePicker selected={scopes} type={item.integrationType} onChange={setScopes} />
      <p className="muted">Mudanças de permissão valem para novos tokens; os já emitidos expiram em até 15 minutos.</p>
      <fieldset>
        <legend>Quando a integração não responde</legend>
        <p className="muted">Se o callback desta integração falhar (sistema reiniciando ou fora do ar), o pombo responde a pessoa com estes textos. Vazio = não responde.</p>
        <label>Na primeira falha (no máximo 1 vez a cada 10 min por contato)
          <textarea maxLength={500} value={offline} disabled={!repliesLoaded} onChange={(event) => setOffline(event.target.value)}
            placeholder="⚠️ O sistema está reiniciando. Guardei sua mensagem e respondo assim que ele voltar." /></label>
        <label>Quando desistir de entregar
          <textarea maxLength={500} value={dead} disabled={!repliesLoaded} onChange={(event) => setDead(event.target.value)}
            placeholder="⚠️ Não consegui entregar sua mensagem. Tente de novo em alguns minutos." /></label>
      </fieldset>
      {error && <p className="error" role="alert">{error}</p>}
      <div className="dialog-actions"><button type="button" onClick={onClose}>Cancelar</button><button className="primary" disabled={busy}>{busy ? "Salvando…" : "Salvar"}</button></div>
    </form>
  </Dialog>;
}

function EventsDialog({ item, onClose }: { item: Integration; onClose: () => void }) {
  const { token } = useAuth();
  const [page, setPage] = useState(0);
  const events = useResource(() => listIntegrationEvents(token!, item.id, page, 10), [token, item.id, page]);
  return <Dialog open title={`Eventos de ${item.name}`} onClose={onClose} wide>
    <ErrorBanner message={events.error} onRetry={events.reload} />
    {events.loading && !events.data ? <Skeleton rows={4} /> : (events.data?.items.length ?? 0) === 0 ? <EmptyState title="Nenhum evento ainda" /> :
      <div className="table-wrap"><table><caption className="sr-only">Eventos da integração</caption><thead><tr><th scope="col">Quando</th><th scope="col">Evento</th><th scope="col">Resultado</th><th scope="col">Detalhes</th></tr></thead>
        <tbody>{events.data!.items.map((event) => <tr key={event.id}><td>{formatDateTime(event.createdAt)}</td><td>{event.eventType}</td><td><Badge value={event.result} /></td><td>{event.details}</td></tr>)}</tbody></table></div>}
    <Pagination page={page} size={10} total={events.data?.total ?? 0} onPage={setPage} loading={events.loading} />
  </Dialog>;
}

function WebhookDialog({ item, onClose, onCreated }: { item: Integration; onClose: () => void; onCreated: (created: CallbackSubscription) => void }) {
  const { token } = useAuth();
  const [url, setUrl] = useState(item.webhookUrl ?? "");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  async function submit(event: FormEvent) {
    event.preventDefault();
    if (!token) return;
    setBusy(true); setError(null);
    try { onCreated(await registerCallback(token, url, { integrationId: item.id, description: `Webhook de ${item.name}`, contractVersion: 2 })); }
    catch (cause) { setError(friendlyError(cause)); } finally { setBusy(false); }
  }
  return <Dialog open title={`Configurar callback de ${item.name}`} onClose={onClose}>
    <form onSubmit={(event) => void submit(event)}>
      <p className="muted">A integração recebe eventos <code>MESSAGE_RECEIVED</code> assinados (contrato v2) somente enquanto estiver ativa e tiver as permissões <code>messages:receive</code> e <code>callbacks:receive</code>.</p>
      <label>URL do webhook<input type="url" required placeholder="https://seu-sistema/webhook" value={url} onChange={(event) => setUrl(event.target.value)} /></label>
      {error && <p className="error" role="alert">{error}</p>}
      <div className="dialog-actions"><button type="button" onClick={onClose}>Cancelar</button><button className="primary" disabled={busy || !url}>{busy ? "Registrando…" : "Registrar"}</button></div>
    </form>
  </Dialog>;
}
