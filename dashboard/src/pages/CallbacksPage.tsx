import { useState, type FormEvent } from "react";
import { callbackAction, listCallbacks, registerCallback, retryCallback, testCallback, updateCallback, setCallbackCloudflareAccess, deleteCallbackCloudflareAccess, type CallbackSubscription } from "../api/client";
import { useAuth } from "../auth/AuthContext";
import { friendlyError } from "../lib/errors";
import { formatDateTime, relativeTime } from "../lib/format";
import { WEBHOOK_VERIFY_SNIPPET } from "../lib/oauth";
import { can } from "../lib/permissions";
import { ConfirmDialog, Dialog } from "../ui/Dialog";
import { CopyButton } from "../ui/CopyButton";
import { Badge, EmptyState, ErrorBanner, Notice, PageHeader, Skeleton } from "../ui/Feedback";
import { Pagination } from "../ui/Pagination";
import { SecretDialog } from "../ui/SecretDialog";
import { useResource } from "../ui/useResource";

const PAGE_SIZE = 20;
type Secret = { title: string; lines: { label: string; value: string }[] } | null;

export function CallbacksPage() {
  const { token, role } = useAuth();
  const canManage = can(role, "callbacks:manage");
  const [page, setPage] = useState(0);
  const [status, setStatus] = useState("");
  const [notice, setNotice] = useState<string | null>(null);
  const [creating, setCreating] = useState(false);
  const [secret, setSecret] = useState<Secret>(null);
  const [rotate, setRotate] = useState<CallbackSubscription | null>(null);
  const [upgrade, setUpgrade] = useState<CallbackSubscription | null>(null);
  const [access, setAccess] = useState<CallbackSubscription | null>(null);
  const [showGuide, setShowGuide] = useState(false);
  const list = useResource(() => listCallbacks(token!, { status, page, size: PAGE_SIZE }), [token, status, page]);

  async function act(item: CallbackSubscription, action: "pause" | "resume" | "test" | "retry") {
    if (!token) return;
    try {
      if (action === "pause" || action === "resume") { await callbackAction(token, item.id, action); setNotice(action === "pause" ? "Webhook pausado: os eventos ficam na fila." : "Webhook retomado."); }
      else if (action === "test") { await testCallback(token, item.id); setNotice("Evento de teste enfileirado. Veja o resultado em “Eventos de webhook”."); }
      else { const result = await retryCallback(token, item.id); setNotice(`${result.requeued} entrega(s) recolocada(s) na fila.`); }
      list.reload();
    } catch (cause) { setNotice(friendlyError(cause)); }
  }

  const items = list.data?.items ?? [];
  return <div>
    <PageHeader title="Webhooks" description="Receba eventos assinados (HMAC-SHA256) quando chegam mensagens. Entregas assíncronas, com retry exponencial, dead-letter e pausa automática."
      actions={<>{canManage && <button className="primary" onClick={() => setCreating(true)}>Novo webhook</button>}<button onClick={() => setShowGuide(true)}>Como validar a assinatura</button></>} />
    <div className="toolbar"><label>Status<select value={status} onChange={(event) => { setStatus(event.target.value); setPage(0); }}><option value="">Todos</option><option value="ACTIVE">Ativos</option><option value="PAUSED">Pausados</option></select></label></div>
    <Notice message={notice} />
    <ErrorBanner message={list.error} onRetry={list.reload} />
    {list.loading && !list.data ? <Skeleton label="Carregando webhooks" /> : items.length === 0 ? <EmptyState title="Nenhum webhook cadastrado">{canManage ? "Cadastre uma URL para receber eventos de mensagens." : "Peça a um administrador para cadastrar um webhook."}</EmptyState> :
      <div className="table-wrap"><table><caption className="sr-only">Webhooks cadastrados</caption>
        <thead><tr><th scope="col">Destino</th><th scope="col">Status</th><th scope="col">Contrato</th><th scope="col">Fila</th><th scope="col">Última entrega</th><th scope="col">Ações</th></tr></thead>
        <tbody>{items.map((item) => <tr key={item.id}>
          <td><strong>{item.description || "Webhook"}</strong><br /><span className="mono">{item.url}</span>{item.integrationId && <><br /><small className="muted">vinculado a uma integração</small></>}</td>
          <td><Badge value={item.status} />{item.status === "PAUSED" && <small className="muted"><br />{item.pausedReason === "AUTO_CONSECUTIVE_FAILURES" ? "pausado automaticamente após falhas" : "pausado manualmente"}</small>}</td>
          <td>v{item.contractVersion}{item.contractVersion === 1 && canManage && <><br /><button className="link-button" onClick={() => setUpgrade(item)}>atualizar para v2</button></>}</td>
          <td>{item.pendingDeliveries ?? 0} pendentes<br /><span className={item.deadDeliveries ? "text-danger" : "muted"}>{item.deadDeliveries ?? 0} com falha</span></td>
          <td title={formatDateTime(item.lastDeliveredAt)}>{relativeTime(item.lastDeliveredAt)}</td>
          <td className="table-actions">{canManage ? <>
            {item.status === "ACTIVE" ? <button onClick={() => void act(item, "pause")}>Pausar</button> : <button onClick={() => void act(item, "resume")}>Retomar</button>}
            <button onClick={() => void act(item, "test")} disabled={item.status !== "ACTIVE"}>Testar</button>
            {(item.deadDeliveries ?? 0) > 0 && <button onClick={() => void act(item, "retry")}>Reenviar falhas</button>}
            <button onClick={() => setAccess(item)}>Cloudflare Access</button>
            <button onClick={() => setRotate(item)}>Rotacionar secret</button></> : <span className="muted">somente leitura</span>}</td>
        </tr>)}</tbody></table></div>}
    <Pagination page={page} size={PAGE_SIZE} total={list.data?.total ?? 0} onPage={setPage} loading={list.loading} />

    {creating && <CreateWebhook onClose={() => setCreating(false)} onCreated={(created) => { setCreating(false); list.reload();
      setSecret({ title: "Secret de assinatura do webhook", lines: [{ label: "id", value: created.id }, { label: "secret (HMAC-SHA256)", value: created.secret ?? "" }] }); }} />}
    {access && <AccessDialog item={access} onClose={() => setAccess(null)} onSaved={() => { setAccess(null); setNotice("Configuração Cloudflare atualizada."); }} />}
    <SecretDialog secret={secret} onClose={() => setSecret(null)} />
    <ConfirmDialog open={rotate !== null} title="Rotacionar secret do webhook?" danger confirmLabel="Rotacionar"
      message={<p>Entregas geradas a partir de agora serão assinadas com o novo secret. Atualize o receptor logo após copiar o novo valor, ou ele rejeitará as assinaturas.</p>}
      onCancel={() => setRotate(null)} onConfirm={async () => {
        if (!rotate || !token) return;
        const updated = await callbackAction(token, rotate.id, "rotate-secret");
        setRotate(null); list.reload();
        setSecret({ title: "Novo secret do webhook", lines: [{ label: "secret (HMAC-SHA256)", value: updated.secret ?? "" }] });
      }} />
    <ConfirmDialog open={upgrade !== null} title="Atualizar para o contrato v2?" confirmLabel="Atualizar"
      message={<><p>O contrato v2 assina <code>timestamp.corpo</code>, envia o evento <code>MESSAGE_RECEIVED</code> com o envelope novo e os cabeçalhos <code>X-Webhook-Id/Timestamp/Attempt</code>.</p><p><strong>O receptor precisa estar preparado</strong> (o v1 assina só o corpo). Não é possível voltar ao v1.</p></>}
      onCancel={() => setUpgrade(null)} onConfirm={async () => { if (!upgrade || !token) return; await updateCallback(token, upgrade.id, { contractVersion: 2 }); setUpgrade(null); setNotice("Webhook atualizado para o contrato v2."); list.reload(); }} />
    <Dialog open={showGuide} title="Validando a assinatura" onClose={() => setShowGuide(false)} wide>
      <p>Cada entrega traz <code>X-Request-Id</code>, <code>X-Webhook-Id</code> (estável entre retries — use para deduplicar), <code>X-Webhook-Timestamp</code>, <code>X-Webhook-Attempt</code> e <code>X-Signature: sha256=…</code>.</p>
      <p>No contrato v2 a assinatura é <code>HMAC_SHA256(secret, timestamp + "." + corpo_bruto)</code>. Rejeite timestamps com mais de 5 minutos e ids já vistos. Qualquer resposta <code>2xx</code> confirma; o resto entra em retry exponencial.</p>
      <pre className="code-block"><code>{WEBHOOK_VERIFY_SNIPPET}</code></pre>
      <div className="dialog-actions"><CopyButton text={WEBHOOK_VERIFY_SNIPPET} label="Copiar código" /><button className="primary" onClick={() => setShowGuide(false)}>Fechar</button></div>
    </Dialog>
  </div>;
}

function CreateWebhook({ onClose, onCreated }: { onClose: () => void; onCreated: (created: CallbackSubscription) => void }) {
  const { token } = useAuth();
  const [url, setUrl] = useState("");
  const [description, setDescription] = useState("");
  const [version, setVersion] = useState<1 | 2>(2);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  async function submit(event: FormEvent) {
    event.preventDefault();
    if (!token) return;
    setBusy(true); setError(null);
    try { onCreated(await registerCallback(token, url, { description, contractVersion: version })); }
    catch (cause) { setError(friendlyError(cause)); } finally { setBusy(false); }
  }
  return <Dialog open title="Novo webhook" onClose={onClose}>
    <form onSubmit={(event) => void submit(event)}>
      <label>URL do webhook<input type="url" required placeholder="https://seu-sistema/webhook" value={url} onChange={(event) => setUrl(event.target.value)} /></label>
      <label>Descrição<input maxLength={200} value={description} onChange={(event) => setDescription(event.target.value)} /></label>
      <label>Contrato<select value={version} onChange={(event) => setVersion(Number(event.target.value) as 1 | 2)}>
        <option value={2}>v2 — assinatura com timestamp (recomendado)</option><option value={1}>v1 — legado (assina só o corpo)</option></select></label>
      {error && <p className="error" role="alert">{error}</p>}
      <div className="dialog-actions"><button type="button" onClick={onClose}>Cancelar</button><button className="primary" disabled={busy || !url}>{busy ? "Registrando…" : "Registrar"}</button></div>
    </form>
  </Dialog>;
}

function AccessDialog({ item, onClose, onSaved }: { item: CallbackSubscription; onClose: () => void; onSaved: () => void }) {
  const { token } = useAuth();
  const [clientId, setClientId] = useState("");
  const [clientSecret, setClientSecret] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  async function save(event: FormEvent) {
    event.preventDefault(); if (!token) return;
    setBusy(true); setError(null);
    try { await setCallbackCloudflareAccess(token, item.id, clientId, clientSecret); onSaved(); }
    catch (cause) { setError(friendlyError(cause)); } finally { setBusy(false); }
  }
  async function remove() {
    if (!token || !window.confirm("Remover as credenciais Cloudflare deste webhook?")) return;
    setBusy(true); setError(null);
    try { await deleteCallbackCloudflareAccess(token, item.id); onSaved(); }
    catch (cause) { setError(friendlyError(cause)); } finally { setBusy(false); }
  }
  return <Dialog open title="Cloudflare Access (opcional)" onClose={onClose}>
    <form onSubmit={(event) => void save(event)}>
      <p>Credenciais ficam vinculadas à URL atual. Se a URL mudar, configure novamente. Os valores não serão exibidos após salvar.</p>
      <label>Client ID<input required maxLength={512} autoComplete="off" value={clientId} onChange={(event) => setClientId(event.target.value)} /></label>
      <label>Client Secret<input required type="password" maxLength={512} autoComplete="new-password" value={clientSecret} onChange={(event) => setClientSecret(event.target.value)} /></label>
      {error && <p className="error" role="alert">{error}</p>}
      <div className="dialog-actions"><button type="button" disabled={busy} onClick={() => void remove()}>Remover credenciais</button><button type="button" onClick={onClose}>Cancelar</button><button className="primary" disabled={busy || !clientId || !clientSecret}>Salvar</button></div>
    </form>
  </Dialog>;
}
