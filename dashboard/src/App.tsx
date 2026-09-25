import { useEffect, useMemo, useState } from "react";
import { useAuth } from "./auth/AuthContext";
import { can, ROLE_LABELS, type Permission } from "./lib/permissions";
import { ApiDocsPage } from "./pages/ApiDocsPage";
import { AuditPage } from "./pages/AuditPage";
import { CallbacksPage } from "./pages/CallbacksPage";
import { ChannelsPage } from "./pages/ChannelsPage";
import { ContactsPage } from "./pages/ContactsPage";
import { DeliveriesPage } from "./pages/DeliveriesPage";
import { GroupsPage } from "./pages/GroupsPage";
import { HealthPage } from "./pages/HealthPage";
import { IntegrationsPage } from "./pages/IntegrationsPage";
import { LoginPage } from "./pages/LoginPage";
import { PrintersPage } from "./pages/PrintersPage";
import { SessionsPage } from "./pages/SessionsPage";
import { UsersPage } from "./pages/UsersPage";
import { ConfirmDialog } from "./ui/Dialog";

type Route = "health" | "channels" | "groups" | "contacts" | "printers" | "integrations" | "callbacks" | "events" | "failures" | "audit" | "users" | "sessions" | "api-docs";

interface RouteDef { id: Route; label: string; icon: string; group: string; permission?: Permission }

// `permission` only decides what is shown; the API enforces every read and write on its own.
const ROUTES: RouteDef[] = [
  { id: "health", label: "Saúde da operação", icon: "♥", group: "Operação", permission: "system:read" },
  { id: "channels", label: "Contas e canais", icon: "◉", group: "Operação", permission: "channels:read" },
  { id: "contacts", label: "Contatos", icon: "◇", group: "Operação", permission: "contacts:read" },
  { id: "groups", label: "Grupos", icon: "▦", group: "Operação", permission: "groups:read" },
  { id: "printers", label: "Impressoras", icon: "▣", group: "Operação", permission: "printers:read" },
  { id: "integrations", label: "Integrações", icon: "✦", group: "Integrações", permission: "integrations:read" },
  { id: "callbacks", label: "Webhooks", icon: "↗", group: "Integrações", permission: "callbacks:read" },
  { id: "events", label: "Eventos de webhook", icon: "≋", group: "Integrações", permission: "callbacks:read" },
  { id: "failures", label: "Falhas e retries", icon: "⚠", group: "Integrações", permission: "callbacks:read" },
  { id: "audit", label: "Rastreabilidade", icon: "◌", group: "Governança", permission: "audit:read" },
  { id: "users", label: "Usuários", icon: "☺", group: "Governança", permission: "users:manage" },
  { id: "sessions", label: "Sessões", icon: "⏻", group: "Governança", permission: "users:manage" },
  { id: "api-docs", label: "Documentação da API", icon: "‹›", group: "Desenvolvedores" },
];

function routeFromPath(): Route | null {
  const segment = window.location.pathname.split("/")[1];
  return ROUTES.find((route) => route.id === segment)?.id ?? null;
}

function App() {
  const { token, role, logout, logoutAll, restoring } = useAuth();
  const [requested, setRequested] = useState<Route | null>(routeFromPath);
  const [menuOpen, setMenuOpen] = useState(false);
  const [confirmAll, setConfirmAll] = useState(false);
  const allowed = useMemo(() => ROUTES.filter((route) => !route.permission || can(role, route.permission)), [role]);
  const route: Route | null = allowed.find((item) => item.id === requested)?.id ?? allowed[0]?.id ?? null;

  useEffect(() => {
    const onPopState = () => setRequested(routeFromPath());
    window.addEventListener("popstate", onPopState);
    return () => window.removeEventListener("popstate", onPopState);
  }, []);
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => { if (event.key === "Escape") setMenuOpen(false); };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);
  // Move focus to the page heading after navigation so keyboard and screen-reader users land on the new content.
  useEffect(() => {
    if (!route) return;
    const label = ROUTES.find((item) => item.id === route)?.label ?? "";
    document.title = `${label} · Messager`;
    const timer = window.setTimeout(() => document.getElementById("page-title")?.focus({ preventScroll: true }), 50);
    return () => window.clearTimeout(timer);
  }, [route]);

  function navigate(next: Route) {
    window.history.pushState(null, "", `/${next}`);
    setRequested(next); setMenuOpen(false);
  }

  if (["/activate", "/reset-password", "/forgot-password"].includes(window.location.pathname)) return <LoginPage />;
  if (restoring) return <div className="centered-page"><p role="status">Restaurando sessão…</p></div>;
  if (!token) return <LoginPage />;

  const groups = [...new Set(allowed.map((item) => item.group))];
  return (
    <div className="app-shell">
      <a className="skip-link" href="#main" onClick={(event) => { event.preventDefault(); document.getElementById("page-title")?.focus(); }}>Ir para o conteúdo</a>
      <header className="app-topbar">
        <button className="menu-toggle" aria-expanded={menuOpen} aria-controls="side-nav" onClick={() => setMenuOpen((value) => !value)}><span aria-hidden="true">☰</span> Menu</button>
        <div className="brand"><span className="brand-mark" aria-hidden="true">M</span><div><h1>Messager</h1><small>Console de administração</small></div></div>
        <div className="topbar-actions">
          <span className="session-indicator" title="Seu papel neste tenant"><i aria-hidden="true" /> {role ? ROLE_LABELS[role] : "Sem papel"}</span>
          <button className="logout" onClick={logout}>Sair</button>
          <button className="logout" onClick={() => setConfirmAll(true)} title="Encerra todas as suas sessões em todos os dispositivos">Sair de tudo</button>
        </div>
      </header>
      <div className="app-body">
        <nav id="side-nav" className={menuOpen ? "side-nav open" : "side-nav"} aria-label="Navegação principal">
          {groups.map((group) => <div className="nav-group" key={group}>
            <p className="nav-group-label" id={`nav-${group}`}>{group}</p>
            <ul aria-labelledby={`nav-${group}`}>{allowed.filter((item) => item.group === group).map((item) => <li key={item.id}>
              <a href={`/${item.id}`} className={route === item.id ? "nav-link active" : "nav-link"} aria-current={route === item.id ? "page" : undefined}
                onClick={(event) => { event.preventDefault(); navigate(item.id); }}><span aria-hidden="true">{item.icon}</span>{item.label}</a></li>)}</ul>
          </div>)}
        </nav>
        <main id="main" className="app-content" tabIndex={-1}>
          {route === "health" && <HealthPage />}
          {route === "channels" && <ChannelsPage />}
          {route === "groups" && <GroupsPage />}
          {route === "contacts" && <ContactsPage />}
          {route === "printers" && <PrintersPage />}
          {route === "integrations" && <IntegrationsPage />}
          {route === "callbacks" && <CallbacksPage />}
          {route === "events" && <DeliveriesPage mode="events" />}
          {route === "failures" && <DeliveriesPage mode="failures" />}
          {route === "audit" && <AuditPage />}
          {route === "users" && <UsersPage />}
          {route === "sessions" && <SessionsPage />}
          {route === "api-docs" && <ApiDocsPage />}
          {!role && <p className="alert alert-warn" role="status">Seu usuário não tem um papel reconhecido. Peça a um administrador para revisar seu acesso.</p>}
        </main>
      </div>
      <ConfirmDialog open={confirmAll} danger title="Sair de todos os dispositivos?" confirmLabel="Encerrar todas as sessões"
        message={<p>Todas as suas sessões (este e outros navegadores) serão encerradas e você precisará entrar novamente.</p>}
        onCancel={() => setConfirmAll(false)} onConfirm={async () => { await logoutAll(); setConfirmAll(false); }} />
    </div>
  );
}

export default App;
