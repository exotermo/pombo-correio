import { useEffect, useState } from "react";
import { getSystemHealth } from "../api/client";
import { useAuth } from "../auth/AuthContext";
import { formatDateTime, relativeTime } from "../lib/format";
import { Badge, ErrorBanner, PageHeader, Skeleton } from "../ui/Feedback";
import { useResource } from "../ui/useResource";

const PLATFORM_LABELS: Record<string, string> = {
  db: "Banco de dados", workers: "Workers (filas)", migrations: "Migrações", callbackQueue: "Fila de webhooks", encryption: "Criptografia de credenciais", rateLimiter: "Rate limit (Redis)", adapters: "Adaptadores de canal",
};
const REFRESH_MS = 30_000;

export function HealthPage() {
  const { token } = useAuth();
  const health = useResource(() => getSystemHealth(token!), [token]);
  const { reload } = health;
  const [, forceRender] = useState(0);
  useEffect(() => {
    const timer = window.setInterval(() => { reload(); forceRender((value) => value + 1); }, REFRESH_MS);
    return () => window.clearInterval(timer);
  }, [reload]);

  const data = health.data;
  const tone = data?.status === "UP" ? "ok" : data?.status === "DEGRADED" ? "warn" : "bad";
  return <div>
    <PageHeader title="Saúde da operação" description="Situação da plataforma e das suas filas, canais e integrações. Atualiza sozinho a cada 30 segundos."
      actions={<button onClick={health.reload} disabled={health.loading}>{health.loading ? "Atualizando…" : "Atualizar agora"}</button>} />
    <ErrorBanner message={health.error} onRetry={health.reload} />
    {!data ? <Skeleton rows={4} label="Carregando saúde" /> : <>
      <section className={`status-banner status-${tone}`} aria-live="polite">
        <strong>{data.status === "UP" ? "Tudo operacional" : data.status === "DEGRADED" ? "Operação degradada" : "Problema na plataforma"}</strong>
        <span>verificado {relativeTime(data.checkedAt)} · {formatDateTime(data.checkedAt)}</span>
      </section>
      {data.degraded.length > 0 && <ul className="alert alert-warn">{data.degraded.map((note) => <li key={note}>{note}</li>)}</ul>}
      <h3>Plataforma</h3>
      <div className="stat-grid">{Object.entries(data.platform).map(([key, value]) => <div className="stat-card" key={key}><span className="muted">{PLATFORM_LABELS[key] ?? key}</span><Badge value={value} kind={value === "UP" ? "connected" : "canceled"} /></div>)}</div>
      <h3>Seus canais</h3>
      <Counts data={data.tenant.channels} empty="Nenhum canal cadastrado" labels={{ CONNECTED: "Conectados", DISCONNECTED: "Desconectados", PENDING_PAIRING: "Aguardando pareamento", CANCELED: "Cancelados" }} bad={["DISCONNECTED"]} />
      <h3>Integrações</h3>
      <Counts data={data.tenant.integrations} empty="Nenhuma integração" labels={{ ACTIVE: "Ativas", DISABLED: "Desativadas", REVOKED: "Revogadas" }} bad={[]} extra={{ label: "Sem heartbeat há 10+ min", value: data.tenant.integrationsStale, bad: data.tenant.integrationsStale > 0 }} />
      <h3>Webhooks (últimos 7 dias)</h3>
      <Counts data={data.tenant.deliveries} empty="Nenhuma entrega no período" labels={{ DONE: "Entregues", PENDING: "Na fila", DEAD: "Com falha (dead-letter)" }} bad={["DEAD"]}
        extra={{ label: "Webhooks pausados", value: data.tenant.callbacks.PAUSED ?? 0, bad: (data.tenant.callbacks.PAUSED ?? 0) > 0 }} />
      <h3>Mensagens</h3>
      <div className="stat-grid">
        <div className="stat-card"><span className="muted">Última recebida</span><strong>{relativeTime(data.tenant.lastInboundAt)}</strong></div>
        <div className="stat-card"><span className="muted">Último envio</span><strong>{relativeTime(data.tenant.lastOutboundAt)}</strong></div>
        <div className={data.tenant.failedMessages24h ? "stat-card stat-bad" : "stat-card"}><span className="muted">Envios com falha (24h)</span><strong>{data.tenant.failedMessages24h}</strong></div>
      </div></>}
  </div>;
}

function Counts({ data, labels, bad, empty, extra }: { data: Record<string, number>; labels: Record<string, string>; bad: string[]; empty: string; extra?: { label: string; value: number; bad: boolean } }) {
  const entries = Object.entries(data);
  if (entries.length === 0 && !extra) return <p className="muted">{empty}</p>;
  return <div className="stat-grid">{entries.map(([key, value]) => <div className={bad.includes(key) && value > 0 ? "stat-card stat-bad" : "stat-card"} key={key}><span className="muted">{labels[key] ?? key}</span><strong>{value}</strong></div>)}
    {extra && <div className={extra.bad ? "stat-card stat-bad" : "stat-card"}><span className="muted">{extra.label}</span><strong>{extra.value}</strong></div>}</div>;
}
