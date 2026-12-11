// Thin client for messaging-core's public API: dashboard auth, channels,
// printers, groups, contacts, callbacks, and messages.
import { buildQuery, type QueryValue } from "../lib/query";
import { readJsonOrVoid } from "./response";

export const BASE_URL: string =
  (import.meta.env.VITE_MESSAGING_CORE_URL as string | undefined) ?? "http://127.0.0.1:8090";

export class ApiError extends Error {
  status: number;
  code: string | null;

  constructor(status: number, code: string | null, message: string) {
    super(message);
    this.status = status;
    this.code = code;
  }
}

async function parseErrorBody(response: Response): Promise<{ code: string | null; message: string }> {
  try {
    const body = (await response.json()) as { code?: string; message?: string };
    return { code: body.code ?? null, message: body.message ?? response.statusText };
  } catch {
    return { code: null, message: response.statusText || `HTTP ${response.status}` };
  }
}

let unauthorizedHandler: (() => Promise<string | null>) | null = null;
/** Registered by AuthProvider: refreshes the human session and returns the new access token (or null when it cannot). */
export function setUnauthorizedHandler(handler: (() => Promise<string | null>) | null) { unauthorizedHandler = handler; }
let refreshing: Promise<string | null> | null = null;

async function send(path: string, init: RequestInit, token?: string): Promise<Response> {
  const headers = new Headers(init.headers);
  if (token) headers.set("Authorization", `Bearer ${token}`);
  let response = await fetch(`${BASE_URL}${path}`, { ...init, headers });
  // A revoked session, role change or expired token answers 401: refresh once (shared across concurrent calls) and retry.
  if (response.status === 401 && token && unauthorizedHandler) {
    refreshing ??= unauthorizedHandler().finally(() => { refreshing = null; });
    const fresh = await refreshing;
    if (fresh) {
      headers.set("Authorization", `Bearer ${fresh}`);
      response = await fetch(`${BASE_URL}${path}`, { ...init, headers });
    }
  }
  return response;
}

async function request<T>(path: string, init: RequestInit, token?: string): Promise<T> {
  const response = await send(path, init, token);
  if (!response.ok) {
    const { code, message } = await parseErrorBody(response);
    throw new ApiError(response.status, code, message);
  }
  return readJsonOrVoid<T>(response);
}

export interface Page<T> { items: T[]; total: number; page: number; size: number }

/** List endpoints return plain arrays; totals travel in X-Total-Count / X-Page / X-Page-Size. */
async function requestPage<T>(path: string, token: string): Promise<Page<T>> {
  const response = await send(path, { method: "GET" }, token);
  if (!response.ok) {
    const { code, message } = await parseErrorBody(response);
    throw new ApiError(response.status, code, message);
  }
  const items = await readJsonOrVoid<T[]>(response) ?? [];
  return {
    items,
    total: Number(response.headers.get("X-Total-Count") ?? items.length),
    page: Number(response.headers.get("X-Page") ?? 0),
    size: Number(response.headers.get("X-Page-Size") ?? items.length),
  };
}

const JSON_HEADERS = { "Content-Type": "application/json" };

async function authRequest<T>(path: string, body: unknown, marker = false): Promise<T> {
  return request<T>(path, {
    method: "POST", credentials: "include",
    headers: { "Content-Type": "application/json", ...(marker ? { "X-Dashboard-Request": "1" } : {}) },
    body: JSON.stringify(body),
  });
}

export interface LoginChallenge { challenge: string; nextStep: "TOTP_REQUIRED" | "TOTP_SETUP_REQUIRED" }
export interface TotpSetup { secret: string; otpauthUri: string }
export interface DashboardSession { accessToken: string; expiresIn: number; recoveryCodes: string[] }

export function startHumanLogin(email: string, password: string): Promise<LoginChallenge> {
  return authRequest<LoginChallenge>("/api/v1/dashboard-auth/login", { email, password });
}
export function startTotpSetup(challenge: string): Promise<TotpSetup> {
  return authRequest<TotpSetup>("/api/v1/dashboard-auth/mfa/setup", { challenge });
}
export function finishTotp(challenge: string, code: string, enrollment: boolean): Promise<DashboardSession> {
  return authRequest<DashboardSession>(`/api/v1/dashboard-auth/mfa/${enrollment ? "confirm" : "verify"}`, { challenge, code });
}
export function refreshHumanSession(): Promise<DashboardSession> {
  return authRequest<DashboardSession>("/api/v1/dashboard-auth/refresh", {}, true);
}
export function logoutHumanSession(): Promise<void> {
  return authRequest<void>("/api/v1/dashboard-auth/logout", {}, true);
}
export function activateHumanUser(token: string, password: string): Promise<void> {
  return authRequest<void>("/api/v1/dashboard-auth/activate", { token, password });
}
export function requestPasswordReset(email: string): Promise<void> {
  return authRequest<void>("/api/v1/dashboard-auth/password-reset/request", { email });
}
export function confirmPasswordReset(token: string, password: string): Promise<void> {
  return authRequest<void>("/api/v1/dashboard-auth/password-reset/confirm", { token, password });
}

export interface Channel {
  id: string;
  channelType: string;
  status: string;
  externalRef: string | null;
  qrCode?: string | null;
  pairingCode?: string | null;
  webhookUrl?: string | null;
  createdAt?: string;
}

export function listChannels(token: string): Promise<Channel[]> {
  return request<Channel[]>("/api/v1/channels", { method: "GET" }, token);
}

export type ChannelType = "WHATSAPP" | "TELEGRAM" | "DISCORD" | "EMAIL" | "SMS";

export function createChannel(token: string, channelType: ChannelType, botToken?: string, config?: Record<string,string>): Promise<Channel> {
  return request<Channel>(
    "/api/v1/channels",
    { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ channelType, ...(botToken ? { botToken } : {}), ...(config ? { config } : {}) }) },
    token,
  );
}

export interface NetworkPrinter { id: string; name: string; ippUri: string; createdAt: string }
export function listPrinters(token: string): Promise<NetworkPrinter[]> {
  return request<NetworkPrinter[]>("/api/v1/printers", { method: "GET" }, token);
}
export function registerPrinter(token: string, name: string, ippUri: string): Promise<NetworkPrinter> {
  return request<NetworkPrinter>("/api/v1/printers", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ name, ippUri }) }, token);
}
export function deletePrinter(token: string, id: string): Promise<void> {
  return request<void>(`/api/v1/printers/${id}`, { method: "DELETE" }, token);
}
export function testPrinter(token: string, id: string): Promise<void> {
  return request<void>(`/api/v1/printers/${id}/test-print`, { method: "POST" }, token);
}

export function getChannel(token: string, id: string): Promise<Channel> {
  return request<Channel>(`/api/v1/channels/${id}`, { method: "GET" }, token);
}

export function cancelChannel(token: string, id: string): Promise<Channel> {
  return request<Channel>(`/api/v1/channels/${id}/cancel`, { method: "POST" }, token);
}

/** Re-pairs a WhatsApp channel in place (same id and history): the answer comes back in PENDING_PAIRING with a new QR. */
export function repairChannel(token: string, id: string): Promise<Channel> {
  return request<Channel>(`/api/v1/channels/${id}/repair`, { method: "POST" }, token);
}

export interface AuditEvent {
  id: string; action: string; resourceType: string; resourceId: string | null; actorId: string | null; details: string; createdAt: string;
  integrationId: string | null; result: "SUCCESS" | "FAILURE" | "DENIED"; requestId: string | null; ip: string | null; error: string | null;
}

export function listAuditEvents(token: string, limit = 100): Promise<AuditEvent[]> {
  return request<AuditEvent[]>(`/api/v1/audit-events${buildQuery({ limit })}`, { method: "GET" }, token);
}
export function searchAuditEvents(token: string, params: Record<string, QueryValue>): Promise<Page<AuditEvent>> {
  return requestPage<AuditEvent>(`/api/v1/audit-events${buildQuery(params)}`, token);
}
/** Downloads the filtered trail as CSV or JSON (server caps it at 5,000 newest rows). */
export async function exportAuditEvents(token: string, params: Record<string, QueryValue>, format: "csv" | "json"): Promise<Blob> {
  const response = await send(`/api/v1/audit-events/export${buildQuery({ ...params, format })}`, { method: "GET" }, token);
  if (!response.ok) { const { code, message } = await parseErrorBody(response); throw new ApiError(response.status, code, message); }
  return response.blob();
}

export type IntegrationType = "AI_AGENT" | "CRM" | "ERP" | "AUTOMATION" | "CUSTOM";
export interface Integration {
  id: string; slug: string; name: string; description: string; integrationType: IntegrationType; iconKey: string | null; homepageUrl: string | null;
  webhookUrl: string | null; status: "ACTIVE" | "DISABLED" | "REVOKED" | "PENDING"; clientId: string; scopes: string[]; createdAt: string; updatedAt: string;
  lastSeenAt: string | null; disabledAt: string | null; eventCount: number; failureCount: number; lastEventAt: string | null;
}
export interface IntegrationCreated { integration: Integration; clientId: string; clientSecret: string }
export interface IntegrationEvent { id: string; eventType: string; result: string; details: string; requestId: string | null; createdAt: string }
export function listIntegrations(token: string, params: Record<string, QueryValue> = {}): Promise<Page<Integration>> { return requestPage<Integration>(`/api/v1/integrations${buildQuery({ size: 50, ...params })}`, token); }
export function createIntegration(token: string, input: { slug: string; name: string; description: string; integrationType: IntegrationType; iconKey?: string; homepageUrl?: string; webhookUrl?: string; requestedScopes: string[]; preset?: "AI_AGENT" }): Promise<IntegrationCreated> { return request<IntegrationCreated>("/api/v1/integrations", { method: "POST", headers: JSON_HEADERS, body: JSON.stringify(input) }, token); }
export function updateIntegration(token: string, id: string, input: { name?: string; description?: string; homepageUrl?: string; webhookUrl?: string; requestedScopes?: string[] }): Promise<Integration> { return request<Integration>(`/api/v1/integrations/${id}`, { method: "PATCH", headers: JSON_HEADERS, body: JSON.stringify(input) }, token); }
export interface OfflineReplies { offline: string | null; dead: string | null }
export function getOfflineReplies(token: string, id: string): Promise<OfflineReplies> { return request<OfflineReplies>(`/api/v1/integrations/${id}/offline-replies`, {}, token); }
export function setOfflineReplies(token: string, id: string, input: OfflineReplies): Promise<OfflineReplies> { return request<OfflineReplies>(`/api/v1/integrations/${id}/offline-replies`, { method: "PUT", headers: JSON_HEADERS, body: JSON.stringify(input) }, token); }
export function setIntegrationStatus(token: string, id: string, enabled: boolean): Promise<Integration> { return request<Integration>(`/api/v1/integrations/${id}/${enabled ? "enable" : "disable"}`, { method: "POST" }, token); }
export function revokeIntegration(token: string, id: string): Promise<Integration> { return request<Integration>(`/api/v1/integrations/${id}/revoke`, { method: "POST" }, token); }
export function rotateIntegrationSecret(token: string, id: string): Promise<IntegrationCreated> { return request<IntegrationCreated>(`/api/v1/integrations/${id}/rotate-secret`, { method: "POST" }, token); }
export function listIntegrationEvents(token: string, id: string, page = 0, size = 20): Promise<Page<IntegrationEvent>> { return requestPage<IntegrationEvent>(`/api/v1/integrations/${id}/events${buildQuery({ page, size })}`, token); }

export interface Contact {
  id: string;
  channelType: string;
  externalId: string;
  allowed: boolean;
  createdAt?: string;
}

export function listContacts(token: string): Promise<Contact[]> {
  return request<Contact[]>("/api/v1/contacts", { method: "GET" }, token);
}

/** Adds a contact before any message (it starts blocked). Existing ones come back as they are. */
export function createContact(token: string, channelType: string, externalId: string): Promise<Contact> {
  return request<Contact>("/api/v1/contacts", {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ channelType, externalId }),
  }, token);
}

export function allowContact(token: string, id: string): Promise<Contact> {
  return request<Contact>(`/api/v1/contacts/${id}/allow`, { method: "POST" }, token);
}

export function blockContact(token: string, id: string): Promise<Contact> {
  return request<Contact>(`/api/v1/contacts/${id}/block`, { method: "POST" }, token);
}

export type ContactScope = "AUTOMATION_INBOUND" | "AUTOMATION_OUTBOUND" | "BROADCAST";

export function getContactScopes(token: string, id: string): Promise<ContactScope[]> {
  return request<ContactScope[]>(`/api/v1/contacts/${id}/scopes`, { method: "GET" }, token);
}

export function replaceContactScopes(token: string, id: string, scopes: ContactScope[]): Promise<ContactScope[]> {
  return request<ContactScope[]>(`/api/v1/contacts/${id}/scopes`, {
    method: "PUT", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ scopes }),
  }, token);
}

export interface ContactGroup { id: string; tenantId: { value: string }; name: string; createdAt: string }

export function listGroups(token: string): Promise<ContactGroup[]> {
  return request<ContactGroup[]>("/api/v1/groups", { method: "GET" }, token);
}
export function createGroup(token: string, name: string): Promise<ContactGroup> {
  return request<ContactGroup>("/api/v1/groups", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ name }) }, token);
}
export function renameGroup(token: string, id: string, name: string): Promise<ContactGroup> {
  return request<ContactGroup>(`/api/v1/groups/${id}`, { method: "PATCH", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ name }) }, token);
}
export function deleteGroup(token: string, id: string): Promise<void> {
  return request<void>(`/api/v1/groups/${id}`, { method: "DELETE" }, token);
}
export function listGroupMembers(token: string, id: string): Promise<string[]> {
  return request<string[]>(`/api/v1/groups/${id}/members`, { method: "GET" }, token);
}
export function addGroupMember(token: string, groupId: string, contactId: string): Promise<void> {
  return request<void>(`/api/v1/groups/${groupId}/members`, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ contactId }) }, token);
}
export function removeGroupMember(token: string, groupId: string, contactId: string): Promise<void> {
  return request<void>(`/api/v1/groups/${groupId}/members/${contactId}`, { method: "DELETE" }, token);
}

export interface CallbackSubscription {
  id: string; url: string; secret: string | null; description: string; status: "ACTIVE" | "PAUSED"; contractVersion: 1 | 2; integrationId: string | null;
  consecutiveFailures: number; pausedReason: string | null; pausedAt: string | null; createdAt: string; updatedAt: string;
  pendingDeliveries: number | null; deadDeliveries: number | null; deliveredCount: number | null; lastDeliveredAt: string | null; lastFailureAt: string | null;
}
export interface CallbackDelivery {
  id: string; callbackId: string; eventId: string | null; eventType: string; status: string; attempt: number; maxAttempts: number; lastStatusCode: number | null;
  lastError: string | null; createdAt: string; nextAttemptAt: string | null; deliveredAt: string | null; deadAt: string | null;
}
export interface DeliveryAttempt { attempt: number; startedAt: string; durationMs: number; outcome: string; httpStatus: number | null; error: string | null; requestId: string | null }

export function registerCallback(token: string, url: string, extra: { description?: string; integrationId?: string; contractVersion?: 1 | 2 } = {}): Promise<CallbackSubscription> {
  return request<CallbackSubscription>("/api/v1/callbacks", { method: "POST", headers: JSON_HEADERS, body: JSON.stringify({ url, ...extra }) }, token);
}
export function setCallbackCloudflareAccess(token: string, id: string, clientId: string, clientSecret: string): Promise<void> {
  return request<void>(`/api/v1/callbacks/${id}/cloudflare-access`, { method: "PUT", headers: JSON_HEADERS, body: JSON.stringify({ clientId, clientSecret }) }, token);
}
export function deleteCallbackCloudflareAccess(token: string, id: string): Promise<void> {
  return request<void>(`/api/v1/callbacks/${id}/cloudflare-access`, { method: "DELETE" }, token);
}
export function listCallbacks(token: string, params: Record<string, QueryValue> = {}): Promise<Page<CallbackSubscription>> { return requestPage<CallbackSubscription>(`/api/v1/callbacks${buildQuery({ size: 50, ...params })}`, token); }
export function updateCallback(token: string, id: string, input: { url?: string; description?: string; contractVersion?: 1 | 2 }): Promise<CallbackSubscription> { return request<CallbackSubscription>(`/api/v1/callbacks/${id}`, { method: "PATCH", headers: JSON_HEADERS, body: JSON.stringify(input) }, token); }
export function callbackAction(token: string, id: string, action: "pause" | "resume" | "rotate-secret"): Promise<CallbackSubscription> { return request<CallbackSubscription>(`/api/v1/callbacks/${id}/${action}`, { method: "POST" }, token); }
export function testCallback(token: string, id: string): Promise<{ deliveryId: string }> { return request<{ deliveryId: string }>(`/api/v1/callbacks/${id}/test`, { method: "POST" }, token); }
export function retryCallback(token: string, id: string, deliveryId?: string): Promise<{ requeued: number }> { return request<{ requeued: number }>(`/api/v1/callbacks/${id}/retry${buildQuery({ deliveryId })}`, { method: "POST" }, token); }
export function listDeliveries(token: string, params: Record<string, QueryValue>, callbackId?: string): Promise<Page<CallbackDelivery>> {
  return requestPage<CallbackDelivery>(`/api/v1/callbacks/${callbackId ? `${callbackId}/deliveries` : "deliveries"}${buildQuery(params)}`, token);
}
export function listDeliveryAttempts(token: string, deliveryId: string): Promise<DeliveryAttempt[]> { return request<DeliveryAttempt[]>(`/api/v1/callbacks/deliveries/${deliveryId}/attempts`, { method: "GET" }, token); }

export type DashboardUserRole = "OWNER" | "ADMIN" | "OPERATOR" | "VIEWER" | "BILLING";
export interface DashboardUser { id: string; email: string; role: DashboardUserRole; status: "INVITED" | "ACTIVE" | "DISABLED"; mfaEnabled: boolean; lastLoginAt: string | null; createdAt: string }
export interface DashboardSessionInfo { id: string; userId: string; email: string; createdAt: string; lastSeenAt: string; expiresAt: string; revokedAt: string | null; ip: string | null; userAgent: string | null; current: boolean }
export function listDashboardUsers(token: string, params: Record<string, QueryValue> = {}): Promise<Page<DashboardUser>> { return requestPage<DashboardUser>(`/api/v1/dashboard-users${buildQuery({ size: 25, ...params })}`, token); }
export function inviteDashboardUser(token: string, email: string, role: DashboardUserRole): Promise<void> { return request<void>("/api/v1/dashboard-users/invite", { method: "POST", headers: JSON_HEADERS, body: JSON.stringify({ email, role }) }, token); }
export function changeDashboardUserRole(token: string, id: string, role: DashboardUserRole): Promise<DashboardUser> { return request<DashboardUser>(`/api/v1/dashboard-users/${id}/role`, { method: "PATCH", headers: JSON_HEADERS, body: JSON.stringify({ role }) }, token); }
export function setDashboardUserEnabled(token: string, id: string, enabled: boolean): Promise<DashboardUser> { return request<DashboardUser>(`/api/v1/dashboard-users/${id}/${enabled ? "enable" : "disable"}`, { method: "POST" }, token); }
export function deleteDashboardUser(token: string, id: string): Promise<void> { return request<void>(`/api/v1/dashboard-users/${id}`, { method: "DELETE" }, token); }
export function listDashboardSessions(token: string, params: Record<string, QueryValue> = {}): Promise<Page<DashboardSessionInfo>> { return requestPage<DashboardSessionInfo>(`/api/v1/dashboard-users/sessions${buildQuery({ size: 25, ...params })}`, token); }
export function revokeDashboardSession(token: string, id: string): Promise<void> { return request<void>(`/api/v1/dashboard-users/sessions/${id}`, { method: "DELETE" }, token); }
export function revokeAllDashboardSessions(token: string, body: { userId?: string; keepCurrent?: boolean } = {}): Promise<{ revoked: number }> { return request<{ revoked: number }>("/api/v1/dashboard-users/sessions/revoke-all", { method: "POST", headers: JSON_HEADERS, body: JSON.stringify(body) }, token); }
export function logoutEverywhere(token: string): Promise<void> { return request<void>("/api/v1/dashboard-auth/logout-all", { method: "POST", credentials: "include" }, token); }

export interface SystemHealth {
  status: "UP" | "DEGRADED" | "DOWN"; checkedAt: string; platform: Record<string, string>; degraded: string[];
  tenant: { channels: Record<string, number>; integrations: Record<string, number>; integrationsStale: number; callbacks: Record<string, number>; deliveries: Record<string, number>; failedMessages24h: number; lastInboundAt: string | null; lastOutboundAt: string | null };
}
export function getSystemHealth(token: string): Promise<SystemHealth> { return request<SystemHealth>("/api/v1/system/health", { method: "GET" }, token); }

export interface OpenApiDocument { info: { title: string; version: string; description?: string }; paths: Record<string, Record<string, { summary?: string; description?: string; tags?: string[] }>> }
/** The OpenAPI document is public by design (same as Swagger UI). */
export async function fetchOpenApi(): Promise<OpenApiDocument> {
  const response = await fetch(`${BASE_URL}/v3/api-docs`);
  if (!response.ok) throw new ApiError(response.status, null, "não foi possível carregar a documentação");
  return response.json() as Promise<OpenApiDocument>;
}

export interface OutboundMessage {
  id: string;
  status: string;
  externalMessageId: string | null;
}

export function sendMessage(token: string, channelIdentityId: string, to: string, text: string): Promise<OutboundMessage> {
  return request<OutboundMessage>(
    "/api/v1/messages",
    { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ channelIdentityId, to, text }) },
    token,
  );
}

export function getMessage(token: string, id: string): Promise<OutboundMessage> {
  return request<OutboundMessage>(`/api/v1/messages/${id}`, { method: "GET" }, token);
}
