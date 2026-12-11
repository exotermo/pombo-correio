import { useCallback, useEffect, useRef, useState } from "react";
import { phoneWarning } from "../lib/phone";
import { cancelChannel, createChannel, getChannel, listChannels, repairChannel, type Channel, type ChannelType } from "../api/client";
import { canRepair, REPAIR_CONFIRMATION } from "../lib/channels";
import { useAuth } from "../auth/AuthContext";
import { can } from "../lib/permissions";

const POLL_INTERVAL_MS = 3000;
const fields: Partial<Record<ChannelType, { key: string; label: string; secret?: boolean; placeholder?: string }[]>> = {
  DISCORD: [
    { key: "botToken", label: "Token do bot", secret: true },
    { key: "guildId", label: "ID do servidor (guild)" },
    { key: "channelId", label: "ID do canal de texto" },
  ],
  EMAIL: [
    { key: "address", label: "Endereço de email", placeholder: "bot@example.com" },
    { key: "smtpHost", label: "Host SMTP" }, { key: "smtpPort", label: "Porta SMTP", placeholder: "587" },
    { key: "smtpUser", label: "Usuário SMTP" }, { key: "smtpPassword", label: "Senha SMTP", secret: true },
    { key: "imapHost", label: "Host IMAP" }, { key: "imapPort", label: "Porta IMAP", placeholder: "993" },
    { key: "imapUser", label: "Usuário IMAP" }, { key: "imapPassword", label: "Senha IMAP", secret: true },
  ],
  SMS: [
    { key: "accountSid", label: "Twilio Account SID", placeholder: "AC..." },
    { key: "authToken", label: "Twilio Auth Token", secret: true },
    { key: "fromNumber", label: "Número de origem E.164", placeholder: "+5511999999999" },
  ],
};

export function ChannelsPage() {
  const { token, role } = useAuth();
  const canManage = can(role, "channels:manage");
  const [channels, setChannels] = useState<Channel[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [pairing, setPairing] = useState<Channel | null>(null);
  const [channelType, setChannelType] = useState<ChannelType>("WHATSAPP");
  const [botToken, setBotToken] = useState("");
  const [config, setConfig] = useState<Record<string,string>>({});
  const [busy, setBusy] = useState(false);
  const pollRef = useRef<number | null>(null);

  const refresh = useCallback(async () => {
    if (!token) return;
    try {
      const list = await listChannels(token);
      setChannels(list);
      setError(null);
    } catch (err) {
      setError(err instanceof Error ? err.message : "failed to load channels");
    }
  }, [token]);

  useEffect(() => {
    refresh();
  }, [refresh]);

  useEffect(() => {
    return () => {
      if (pollRef.current !== null) window.clearInterval(pollRef.current);
    };
  }, []);

  function showChannel(channel: Channel) {
    setPairing(channel);
    if (pollRef.current !== null) window.clearInterval(pollRef.current);
    pollRef.current = null;
    if (!token || channel.channelType !== "WHATSAPP" || channel.status === "CONNECTED") return;
    const timer = window.setInterval(() => {
      void getChannel(token, channel.id).then((updated) => {
        if (pollRef.current !== timer) return;
        setPairing((current) => current?.id === updated.id ? updated : current);
        setError(null);
        if (updated.status === "CONNECTED") {
          window.clearInterval(timer);
          pollRef.current = null;
          void refresh();
        }
      }).catch((cause: unknown) => {
        if (pollRef.current === timer)
          setError(cause instanceof Error ? cause.message : "Não foi possível atualizar o pareamento");
      });
    }, POLL_INTERVAL_MS);
    pollRef.current = timer;
  }

  async function openDetails(id: string) {
    if (!token) return;
    setBusy(true); setError(null);
    try { showChannel(await getChannel(token, id)); }
    catch (cause) { setError(cause instanceof Error ? cause.message : "Não foi possível abrir o canal"); }
    finally { setBusy(false); }
  }

  async function handleCancel(channel: Channel) {
    if (!token || !canManage || channel.status === "CANCELED") return;
    if (!window.confirm("Cancelar este canal? O registro será preservado e ficará disponível na rastreabilidade.")) return;
    setBusy(true); setError(null);
    try {
      const canceled = await cancelChannel(token, channel.id);
      setPairing((current) => current?.id === canceled.id ? canceled : current);
      await refresh();
    } catch (cause) { setError(cause instanceof Error ? cause.message : "Não foi possível cancelar o canal"); }
    finally { setBusy(false); }
  }

  async function handleRepair(channel: Channel) {
    if (!token || !canRepair(channel, canManage)) return;
    if (!window.confirm(REPAIR_CONFIRMATION)) return;
    setBusy(true); setError(null);
    try {
      showChannel(await repairChannel(token, channel.id));
      await refresh();
    } catch (cause) { setError(cause instanceof Error ? cause.message : "Não foi possível reparear o canal"); }
    finally { setBusy(false); }
  }

  function closeDetails() {
    if (pollRef.current !== null) window.clearInterval(pollRef.current);
    pollRef.current = null;
    setPairing(null);
  }

  async function startPairing() {
    if (!token || !canManage) return;
    setBusy(true);
    try {
      const channel = await createChannel(token, channelType, channelType === "TELEGRAM" ? botToken : undefined,
        ["DISCORD", "EMAIL", "SMS"].includes(channelType) ? config : undefined);
      setBotToken("");
      setConfig(channelType === "EMAIL" ? { smtpSecurity: "STARTTLS", imapSecurity: "SSL" } : {});
      showChannel(channel);
      await refresh();
    } catch (err) {
      setError(err instanceof Error ? err.message : "failed to create channel");
    } finally {
      setBusy(false);
    }
  }

  return (
    <div>
      <div className="page-header">
        <h2>Canais</h2>
        <span className="muted">WhatsApp, Telegram, Discord, email e SMS</span>
      </div>
      {canManage ? <div className="card channel-form">
        <label>Tipo de canal
          <select value={channelType} onChange={(event) => { const next = event.target.value as ChannelType; setChannelType(next); setConfig(next === "EMAIL" ? { smtpSecurity: "STARTTLS", imapSecurity: "SSL" } : {}); }}>
            <option value="WHATSAPP">WhatsApp · QR code</option>
            <option value="TELEGRAM">Telegram · Bot token</option>
            <option value="DISCORD">Discord · Bot e canal</option>
            <option value="EMAIL">Email · SMTP + IMAP</option>
            <option value="SMS">SMS · Twilio</option>
          </select>
        </label>
        {channelType === "TELEGRAM" && <label>Token do bot (BotFather)
          <input type="password" autoComplete="off" value={botToken} onChange={(event) => setBotToken(event.target.value)} placeholder="123456:ABC..." />
        </label>}
        {fields[channelType]?.map((field) => <label key={field.key}>{field.label}
          <input type={field.secret ? "password" : "text"} autoComplete="off" value={config[field.key] ?? ""}
            onChange={(event) => setConfig((previous) => ({ ...previous, [field.key]: event.target.value }))}
            placeholder={field.placeholder} maxLength={2048} />
          {field.key === "fromNumber" && phoneWarning(config.fromNumber ?? "", "SMS") &&
            <span className="warning" role="status">⚠️ {phoneWarning(config.fromNumber ?? "", "SMS")}</span>}
        </label>)}
        {channelType === "EMAIL" && <><label>Segurança SMTP<select value={config.smtpSecurity ?? "STARTTLS"} onChange={(event) => setConfig((previous) => ({ ...previous, smtpSecurity: event.target.value }))}>
          <option value="STARTTLS">STARTTLS obrigatório</option><option value="SSL">TLS direto</option><option value="NONE">Sem TLS (apenas teste local)</option>
        </select></label><label>Segurança IMAP<select value={config.imapSecurity ?? "SSL"} onChange={(event) => setConfig((previous) => ({ ...previous, imapSecurity: event.target.value }))}>
          <option value="SSL">TLS direto</option><option value="STARTTLS">STARTTLS obrigatório</option><option value="NONE">Sem TLS (somente se operador liberar)</option>
        </select></label></>}
        {channelType === "DISCORD" && <p className="muted">Ative o intent privilegiado Message Content no portal do Discord e dê acesso do bot ao canal de texto.</p>}
        {channelType === "EMAIL" && <p className="muted">O operador precisa liberar os hosts SMTP/IMAP em MESSAGING_EMAIL_ALLOWED_HOSTS. TLS é exigido por padrão.</p>}
        {channelType === "SMS" && <p className="muted">Configure MESSAGING_SMS_PUBLIC_BASE_URL (HTTPS) no core; a URL do webhook aparecerá após criar.</p>}
        <button onClick={() => void startPairing()} disabled={busy || (channelType === "TELEGRAM" && !botToken.trim()) ||
          ((fields[channelType] ?? []).some((field) => !config[field.key]?.trim()))}>{busy ? "Conectando..." : "Criar canal"}</button>
      </div> : <p className="muted">Apenas administradores podem cadastrar canais.</p>}
      {error && <p className="error">{error}</p>}

      {pairing && (
        <div className="card pairing-card">
          <h3>{pairing.channelType === "WHATSAPP" ? "Pareando" : "Configurando"} canal {pairing.id}</h3>
          <p>
            Status: <StatusBadge status={pairing.status} />
          </p>
          {/* during a pairing the status may blink to DISCONNECTED (WhatsApp restarts the connection right after the scan) */}
          {pairing.status !== "CONNECTED" && pairing.channelType === "WHATSAPP" && pairing.qrCode && (
            <>
              <img src={pairing.qrCode} alt="QR code de pareamento" width={220} height={220} />
              <p className="muted">Escaneie no WhatsApp: Configurações → Aparelhos conectados.</p>
            </>
          )}
          {pairing.status === "CONNECTED" && (
            <p>Conectado! Referência: {pairing.externalRef}</p>
          )}
          {pairing.webhookUrl && <p>Configure a URL de inbound no número Twilio: <code className="mono">{pairing.webhookUrl}</code></p>}
          {canRepair(pairing, canManage) && (
            <p className="muted">Se o Pombo não responder ao seu comando nem ao <code className="mono">POMBO TESTE</code> no WhatsApp, este aparelho
              deixou de receber: repareie mantendo o mesmo canal.</p>
          )}
          {canRepair(pairing, canManage) && <button className="danger-button" onClick={() => void handleRepair(pairing)} disabled={busy}>Reparear (mesmo canal)</button>}
          {canManage && pairing.status === "PENDING_PAIRING" && <button className="danger-button" onClick={() => void handleCancel(pairing)} disabled={busy}>Cancelar criação</button>}
          <button onClick={closeDetails}>Fechar</button>
        </div>
      )}

      <table>
        <thead>
          <tr>
            <th>ID</th>
            <th>Tipo</th>
            <th>Status</th>
            <th>Referência</th>
            <th>Ações</th>
          </tr>
        </thead>
        <tbody>
          {channels.map((c) => (
            <tr key={c.id}>
              <td className="mono">{c.id}</td>
              <td><span className={`channel-tag channel-${c.channelType.toLowerCase()}`}>{c.channelType}</span></td>
              <td>
                <StatusBadge status={c.status} />
              </td>
              <td>{c.externalRef ?? "—"}</td>
              <td className="table-actions"><button disabled={busy} onClick={() => void openDetails(c.id)}>Detalhes</button>{canManage && ["PENDING_PAIRING", "DISCONNECTED"].includes(c.status) && <button className="danger-button" disabled={busy} onClick={() => void handleCancel(c)}>Cancelar</button>}</td>
            </tr>
          ))}
          {channels.length === 0 && (
            <tr>
              <td colSpan={5} className="muted">
                Nenhum canal ainda.
              </td>
            </tr>
          )}
        </tbody>
      </table>
    </div>
  );
}

function StatusBadge({ status }: { status: string }) {
  return <span className={`badge badge-${status.toLowerCase()}`}>{status}</span>;
}
