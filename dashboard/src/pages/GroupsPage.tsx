import { useCallback, useEffect, useState } from "react";
import { addGroupMember, createGroup, deleteGroup, listContacts, listGroupMembers, listGroups, removeGroupMember, renameGroup, type Contact, type ContactGroup } from "../api/client";
import { useAuth } from "../auth/AuthContext";
import { can } from "../lib/permissions";

export function GroupsPage() {
  const { token, role } = useAuth();
  const canManage = can(role, "groups:manage");
  const [groups, setGroups] = useState<ContactGroup[]>([]);
  const [contacts, setContacts] = useState<Contact[]>([]);
  const [selected, setSelected] = useState<string | null>(null);
  const [members, setMembers] = useState<string[]>([]);
  const [name, setName] = useState("");
  const [contactId, setContactId] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const refresh = useCallback(async () => {
    if (!token) return;
    try {
      const [nextGroups, nextContacts] = await Promise.all([listGroups(token), listContacts(token)]);
      setGroups(nextGroups); setContacts(nextContacts); setError(null);
    } catch (cause) { setError(cause instanceof Error ? cause.message : "Falha ao carregar grupos"); }
  }, [token]);
  useEffect(() => { void refresh(); }, [refresh]);
  useEffect(() => {
    if (!token || !selected) { setMembers([]); return; }
    void listGroupMembers(token, selected).then(setMembers).catch((cause: unknown) => setError(cause instanceof Error ? cause.message : "Falha ao carregar membros"));
  }, [token, selected]);
  async function act(action: () => Promise<unknown>) {
    setBusy(true);
    try { await action(); await refresh(); if (selected && token) setMembers(await listGroupMembers(token, selected)); setError(null); }
    catch (cause) { setError(cause instanceof Error ? cause.message : "Operação falhou"); }
    finally { setBusy(false); }
  }
  return <div>
    <div className="page-header"><h2>Grupos</h2><span className="muted">Organize contatos sem alterar permissões</span></div>
    {error && <p className="error" role="alert">{error}</p>}
    <form className="inline-form" onSubmit={(event) => { event.preventDefault(); if (token && name.trim()) void act(async () => { await createGroup(token, name.trim()); setName(""); }); }}>
      <input aria-label="Nome do grupo" value={name} onChange={(event) => setName(event.target.value)} placeholder="Nome do novo grupo" maxLength={200} />
      <button disabled={!canManage || busy || !name.trim()}>Criar grupo</button>
    </form>
    {groups.length === 0 && !error ? <div className="empty-state">Nenhum grupo. Crie um para organizar os contatos deste tenant.</div> :
      <div className="group-layout"><div className="group-list">{groups.map((group) => <button className={selected === group.id ? "group-item active" : "group-item"} key={group.id} onClick={() => setSelected(group.id)}>{group.name}</button>)}</div>
      {selected && <section className="group-detail">
        <h3>{groups.find((group) => group.id === selected)?.name}</h3>
        <div className="inline-form"><button disabled={!canManage || busy} onClick={() => { const current = groups.find((group) => group.id === selected); const next = window.prompt("Novo nome", current?.name); if (token && next?.trim()) void act(() => renameGroup(token, selected, next.trim())); }}>Renomear</button>
          <button className="danger-button" disabled={!canManage || busy} onClick={() => { if (token && window.confirm("Excluir este grupo? Os contatos serão preservados.")) void act(async () => { await deleteGroup(token, selected); setSelected(null); }); }}>Excluir</button></div>
        <label>Adicionar contato
          <select value={contactId} onChange={(event) => setContactId(event.target.value)}><option value="">Selecione um contato</option>{contacts.filter((contact) => !members.includes(contact.id)).map((contact) => <option key={contact.id} value={contact.id}>{contact.channelType} · {contact.externalId}</option>)}</select>
        </label><button disabled={!canManage || busy || !contactId} onClick={() => { if (token) void act(async () => { await addGroupMember(token, selected, contactId); setContactId(""); }); }}>Adicionar</button>
      <h3>Membros</h3>{members.length === 0 ? <p className="muted">Nenhum membro ainda.</p> : <ul className="member-list">{members.map((id) => <li key={id}><span>{contacts.find((contact) => contact.id === id)?.externalId ?? id}</span><button disabled={!canManage || busy} onClick={() => { if (token) void act(() => removeGroupMember(token, selected, id)); }}>Remover</button></li>)}</ul>}
      </section>}</div>}
  </div>;
}
