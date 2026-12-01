import { useCallback, useEffect, useState } from "react";
import { addGroupMember, allowContact, blockContact, createContact, getContactScopes, listContacts, listGroupMembers, listGroups, removeGroupMember, replaceContactScopes, type Contact, type ContactGroup, type ContactScope } from "../api/client";
import { useAuth } from "../auth/AuthContext";
import { can } from "../lib/permissions";
import { phoneWarning } from "../lib/phone";

// The allowlist control screen — this is the primary reason this dashboard exists.
export function ContactsPage() {
  const { token, role } = useAuth();
  const canManage = can(role, "contacts:manage");
  const [contacts, setContacts] = useState<Contact[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [busyId, setBusyId] = useState<string | null>(null);
  const [editing, setEditing] = useState<string | null>(null);
  const [scopes, setScopes] = useState<ContactScope[]>([]);
  const [groupEditing, setGroupEditing] = useState<string | null>(null);
  const [groups, setGroups] = useState<ContactGroup[]>([]);
  const [memberOf, setMemberOf] = useState<string[]>([]);
  const allScopes: ContactScope[] = ["AUTOMATION_INBOUND", "AUTOMATION_OUTBOUND", "BROADCAST"];
  const [newChannel, setNewChannel] = useState<"WHATSAPP" | "EMAIL" | "SMS" | "DISCORD">("WHATSAPP");
  const [newId, setNewId] = useState("");
  const [adding, setAdding] = useState(false);
  const newWarning = newChannel === "EMAIL" || newChannel === "DISCORD" ? null : phoneWarning(newId, newChannel);

  async function addContact(event: React.FormEvent) {
    event.preventDefault();
    if (!token || !newId.trim()) return;
    setAdding(true);
    try {
      const created = await createContact(token, newChannel, newId.trim());
      setContacts((prev) => (prev.some((c) => c.id === created.id) ? prev : [...prev, created]));
      setNewId(""); setError(null);
    } catch (err) { setError(err instanceof Error ? err.message : "Falha ao adicionar contato"); }
    finally { setAdding(false); }
  }

  const refresh = useCallback(async () => {
    if (!token) return;
    try {
      const list = await listContacts(token);
      setContacts(list);
      setError(null);
    } catch (err) {
      setError(err instanceof Error ? err.message : "failed to load contacts");
    }
  }, [token]);

  useEffect(() => {
    refresh();
  }, [refresh]);

  async function toggle(contact: Contact) {
    if (!token) return;
    setBusyId(contact.id);
    try {
      const updated = contact.allowed ? await blockContact(token, contact.id) : await allowContact(token, contact.id);
      setContacts((prev) => prev.map((c) => (c.id === contact.id ? { ...c, allowed: updated.allowed } : c)));
    } catch (err) {
      setError(err instanceof Error ? err.message : "failed to update contact");
    } finally {
      setBusyId(null);
    }
  }

  async function editScopes(id: string) {
    if (!token) return;
    try { setScopes(await getContactScopes(token, id)); setEditing(id); setError(null); }
    catch (err) { setError(err instanceof Error ? err.message : "Falha ao carregar permissões"); }
  }

  async function saveScopes() {
    if (!token || !editing) return;
    setBusyId(editing);
    try { await replaceContactScopes(token, editing, scopes); setEditing(null); setError(null); }
    catch (err) { setError(err instanceof Error ? err.message : "Falha ao salvar permissões"); }
    finally { setBusyId(null); }
  }

  async function editGroups(id: string) {
    if (!token) return;
    try {
      const available = await listGroups(token);
      const membership = await Promise.all(available.map(async (group) => ({ groupId: group.id, members: await listGroupMembers(token, group.id) })));
      setGroups(available);
      setMemberOf(membership.filter(({ members }) => members.includes(id)).map(({ groupId }) => groupId));
      setGroupEditing(id); setError(null);
    } catch (err) { setError(err instanceof Error ? err.message : "Falha ao carregar grupos"); }
  }

  async function toggleGroup(groupId: string) {
    if (!token || !groupEditing) return;
    setBusyId(groupEditing);
    try {
      if (memberOf.includes(groupId)) {
        await removeGroupMember(token, groupId, groupEditing);
        setMemberOf((current) => current.filter((id) => id !== groupId));
      } else {
        await addGroupMember(token, groupId, groupEditing);
        setMemberOf((current) => [...current, groupId]);
      }
      setError(null);
    } catch (err) { setError(err instanceof Error ? err.message : "Falha ao alterar grupo"); }
    finally { setBusyId(null); }
  }

  return (
    <div>
      <div className="page-header">
        <h2>Contatos</h2>
        <button onClick={refresh}>Atualizar</button>
      </div>
      {error && <p className="error">{error}</p>}
      {canManage && (
        <form className="inline-form" onSubmit={addContact} aria-label="Adicionar contato">
          <label>Canal
            <select value={newChannel} onChange={(event) => setNewChannel(event.target.value as "WHATSAPP" | "EMAIL" | "SMS" | "DISCORD")}>
              <option value="WHATSAPP">WhatsApp</option>
              <option value="EMAIL">E-mail</option>
              <option value="SMS">SMS</option>
              <option value="DISCORD">Discord</option>
            </select>
          </label>
          <label>{newChannel === "EMAIL" ? "Endereço" : newChannel === "DISCORD" ? "ID do canal de texto (Discord)" : "Número (com DDI, ex.: 5541999999999)"}
            <input value={newId} onChange={(event) => setNewId(event.target.value)} maxLength={255}
              placeholder={newChannel === "EMAIL" ? "pessoa@empresa.com" : newChannel === "DISCORD" ? "223456789012345678" : newChannel === "SMS" ? "+5541999999999" : "5541999999999"}
              aria-describedby="novo-contato-aviso" />
          </label>
          <button type="submit" disabled={adding || !newId.trim()}>{adding ? "Adicionando..." : "Adicionar contato"}</button>
          {newWarning && <p id="novo-contato-aviso" className="warning" role="status">⚠️ {newWarning}</p>}
          <p className="muted">O contato entra <strong>bloqueado</strong>. Depois clique em Permitir para liberar o envio.</p>
        </form>
      )}
      <table>
        <thead>
          <tr>
            <th>Canal</th>
            <th>Identificador externo</th>
            <th>Permitido</th>
            <th></th>
          </tr>
        </thead>
        <tbody>
          {contacts.map((c) => (
            <tr key={c.id}>
              <td>{c.channelType}</td>
              <td className="mono">{c.externalId}</td>
              <td>
                <span className={`badge ${c.allowed ? "badge-connected" : "badge-blocked"}`}>
                  {c.allowed ? "permitido" : "bloqueado"}
                </span>
              </td>
              <td>
                <button disabled={!canManage || busyId === c.id} onClick={() => toggle(c)}>
                  {c.allowed ? "Bloquear" : "Permitir"}
                </button>
                <button disabled={!canManage || busyId === c.id} onClick={() => editScopes(c.id)}>Permissões</button>
                <button disabled={!canManage || busyId === c.id} onClick={() => editGroups(c.id)}>Grupos</button>
              </td>
            </tr>
          ))}
          {contacts.length === 0 && !error && (
            <tr>
          <td colSpan={4} className="muted">
                Nenhum contato ainda — aparece aqui assim que alguém mandar a primeira mensagem.
              </td>
            </tr>
          )}
        </tbody>
      </table>
      {editing && <div className="card scope-panel">
        <h3>Permissões do contato</h3>
        <p className="muted">O bloqueio mestre continua valendo mesmo com scopes ativos.</p>
        {allScopes.map((scope) => <label className="check-row" key={scope}><input type="checkbox" checked={scopes.includes(scope)} onChange={(event) => setScopes((current) => event.target.checked ? [...current, scope] : current.filter((value) => value !== scope))} />{scope}</label>)}
        <div className="inline-form"><button disabled={busyId === editing} onClick={saveScopes}>Salvar</button><button onClick={() => setEditing(null)}>Cancelar</button></div>
      </div>}
      {groupEditing && <div className="card scope-panel">
        <h3>Grupos do contato</h3>
        {groups.length === 0 ? <p className="muted">Nenhum grupo criado. Use a tela Grupos para criar um.</p> : groups.map((group) => <label className="check-row" key={group.id}>
          <input type="checkbox" disabled={busyId === groupEditing} checked={memberOf.includes(group.id)} onChange={() => void toggleGroup(group.id)} />{group.name}
        </label>)}
        <button onClick={() => setGroupEditing(null)}>Fechar</button>
      </div>}
    </div>
  );
}
