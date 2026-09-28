// Browser E2E against the real stack. Run it with e2e/run-e2e.sh (see README). Needs: playwright + @axe-core/playwright (not project dependencies).
import { chromium } from "playwright";
import AxeBuilder from "@axe-core/playwright";
import crypto from "node:crypto";
import fs from "node:fs";

const CORE = "http://127.0.0.1:18090", UI = "http://127.0.0.1:5173", MAIL = "http://127.0.0.1:18025";
const ADMIN = process.env.ADMIN_TOKEN, OUT = process.env.OUT ?? "e2e/screenshots";
fs.mkdirSync(OUT, { recursive: true });
const failures = [], notes = [];
const check = (ok, message) => { (ok ? notes : failures).push((ok ? "✓ " : "✗ ") + message); console.log((ok ? "  ✓ " : "  ✗ ") + message); };

function totp(secret) {
  const alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"; let bits = "";
  for (const c of secret.toUpperCase().replace(/=+$/, "")) bits += alphabet.indexOf(c).toString(2).padStart(5, "0");
  const key = Buffer.from(bits.match(/.{8}/g).map((b) => parseInt(b, 2)));
  const counter = Buffer.alloc(8); counter.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30000)));
  const digest = crypto.createHmac("sha1", key).update(counter).digest(); const o = digest[19] & 15;
  return String((digest.readUInt32BE(o) & 0x7fffffff) % 1000000).padStart(6, "0");
}
const json = async (url, init) => (await fetch(url, init)).json();

// ---- seed: a fresh tenant and an invited owner (activation link comes from Mailpit) ----
const tenant = await json(`${CORE}/api/v1/admin/tenants`, { method: "POST", headers: { "X-Admin-Token": ADMIN, "Content-Type": "application/json" }, body: JSON.stringify({ name: "E2E Inc" }) });
const email = `owner-${Date.now()}@e2e.test`, password = "e2e-very-long-password-1";
await fetch(`${CORE}/api/v1/admin/dashboard-invitations`, { method: "POST", headers: { "X-Admin-Token": ADMIN, "Content-Type": "application/json" }, body: JSON.stringify({ tenantId: tenant.tenantId, email }) });
await new Promise((r) => setTimeout(r, 2000));
const list = await json(`${MAIL}/api/v1/search?query=${encodeURIComponent("to:" + email)}`);
const mail = await json(`${MAIL}/api/v1/message/${list.messages[0].ID}`);
const linkToken = /token=([A-Za-z0-9_-]+)/.exec(mail.Text)[1];

const browser = await chromium.launch();
const context = await browser.newContext({ viewport: { width: 1360, height: 900 }, locale: "pt-BR", acceptDownloads: true });
const page = await context.newPage();
const consoleErrors = [];
let bearer = null;
page.on("request", (request) => { const h = request.headers()["authorization"]; if (h?.startsWith("Bearer ") && request.url().startsWith(CORE)) bearer = h.slice(7); });
page.on("pageerror", (e) => consoleErrors.push("pageerror: " + e.message));
page.on("console", (m) => { if (m.type() === "error" && !/Failed to load resource/.test(m.text())) consoleErrors.push("console: " + m.text()); });
const shot = (name) => page.screenshot({ path: `${OUT}/${name}.png`, fullPage: true });
const axe = async (name) => {
  const result = await new AxeBuilder({ page }).withTags(["wcag2a", "wcag2aa", "wcag21a", "wcag21aa"]).analyze();
  const serious = result.violations.filter((v) => ["serious", "critical"].includes(v.impact));
  check(serious.length === 0, `a11y (${name}): ${serious.length} serious/critical violations` + (serious.length ? " → " + serious.map((v) => `${v.id}(${v.nodes.length}): ${v.nodes[0].html.slice(0, 90)}`).join(" | ") : ""));
  return result.violations;
};
const go = async (label) => { await page.getByRole("link", { name: label, exact: true }).click(); await page.waitForTimeout(400); };

console.log("== activation + login + TOTP");
await page.goto(`${UI}/activate?token=${linkToken}`);
await page.getByLabel("Nova senha").fill(password);
await page.getByRole("button", { name: "Salvar senha" }).click();
await page.getByText("Pronto.").waitFor();
await page.goto(UI);
await page.getByLabel("Email").fill(email);
await page.getByLabel("Senha").fill(password);
await page.getByRole("button", { name: "Entrar" }).click();
await page.getByRole("button", { name: "Mostrar QR de configuração" }).click();
const secret = (await page.locator(".totp-secret").textContent()).trim();
await page.getByLabel(/Código de 6 dígitos/).fill(totp(secret));
await page.getByRole("button", { name: "Confirmar" }).click();
await page.getByText("Guarde os códigos de recuperação").waitFor();
await page.getByLabel("Salvei os códigos em local seguro").check();
await page.getByRole("button", { name: "Entrar no dashboard" }).click();
await page.getByRole("heading", { name: "Saúde da operação", level: 2 }).waitFor();
check(true, "owner activated, enrolled TOTP and signed in through the UI");
check(await page.getByText("Proprietário").isVisible(), "role label shows Proprietário");

console.log("== navigation by role (OWNER sees everything)");
for (const label of ["Saúde da operação", "Contas e canais", "Integrações", "Webhooks", "Eventos de webhook", "Falhas e retries", "Rastreabilidade", "Usuários", "Sessões", "Documentação da API"])
  check(await page.getByRole("link", { name: label, exact: true }).isVisible(), `nav has ${label}`);

console.log("== health");
await page.getByText("Tudo operacional").waitFor({ timeout: 15000 }).catch(() => {});
await shot("01-health");
check(await page.getByText("Tudo operacional").isVisible() || await page.getByText("Operação degradada").isVisible(), "health banner rendered");
check(await page.getByText("Rate limit (Redis)").isVisible(), "platform components listed (rate limiter present)");
await axe("health");

console.log("== integrations: create an AI-agent integration via UI, one-time secret, OAuth example, webhook");
await go("Integrações");
await page.getByText("Nenhuma integração encontrada").waitFor();
check(true, "empty state shown for a new tenant");
await page.getByRole("button", { name: "Nova integração" }).click();
await page.getByRole("button", { name: "Usar preset de agente de IA" }).click();
await page.getByLabel("Nome").fill("Agente Exemplo");
await page.getByLabel("Slug").fill("agente-exemplo");
await shot("02-create-integration");
await page.getByRole("button", { name: "Criar integração" }).click();
await page.getByText("Copie agora.").waitFor();
const secretBox = await page.locator(".secret-box").allTextContents();
const clientId = secretBox[0], clientSecret = secretBox[1];
check(clientId.startsWith("agente-exemplo-") && clientSecret.length > 30, "one-time credentials displayed");
await axe("secret dialog");
await page.getByRole("button", { name: "Já guardei em local seguro" }).click();
await page.getByRole("heading", { name: "Agente Exemplo", level: 3 }).waitFor();
check(!(await page.content()).includes(clientSecret), "secret is gone from the DOM after closing the dialog");
const chips = await page.locator(".scope-chips span").allTextContents();
check(chips.includes("messages:send") && !chips.includes("channels:manage") && !chips.includes("audit:read"), `AI-agent preset scopes (${chips.length}) exclude channels:manage/audit:read`);
await shot("03-integrations");
await axe("integrations");
// the API confirms the credentials work
const tok = await json(`${CORE}/oauth/token`, { method: "POST", headers: { Authorization: "Basic " + Buffer.from(`${clientId}:${clientSecret}`).toString("base64"), "Content-Type": "application/x-www-form-urlencoded" }, body: "grant_type=client_credentials" });
check(!!tok.access_token, "credentials shown in the UI obtain an OAuth token");
// configure callback -> smoke-receiver container is on the compose network
await page.getByRole("button", { name: "Configurar callback" }).click();
await page.getByLabel("URL do webhook").fill("http://smoke-receiver/hook");
await page.getByRole("button", { name: "Registrar", exact: true }).click();
await page.getByText("Copie agora.").waitFor();
check((await page.locator(".secret-box").allTextContents()).some((t) => t.startsWith("whsec_")), "webhook secret shown once");
await page.getByRole("button", { name: "Já guardei em local seguro" }).click();
await page.getByRole("button", { name: "Testar callback" }).waitFor();
await page.getByRole("button", { name: "Testar callback" }).click();
await page.getByText(/Evento de teste enfileirado/).waitFor();
check(true, "test callback queued from the integration card");
// confirmation for destructive action
await page.getByRole("button", { name: "Rotacionar secret", exact: true }).click();
check(await page.getByRole("dialog").isVisible(), "rotate asks for confirmation");
await page.keyboard.press("Escape");
check(!(await page.getByRole("dialog").isVisible().catch(() => false)), "Esc closes the dialog");
await page.getByRole("button", { name: "Revogar" }).click();
check(await page.getByText("irreversível").isVisible(), "revoke warns it is irreversible");
await page.getByRole("button", { name: "Cancelar" }).click();

console.log("== webhook events / failures");
await go("Eventos de webhook");
await page.getByText("WEBHOOK_TEST").first().waitFor({ timeout: 20000 });
await page.locator("tbody .badge-done").first().waitFor({ timeout: 30000 }).catch(() => {});
const doneVisible = await page.locator("tbody .badge-done").first().isVisible().catch(() => false);
check(doneVisible, "test delivery reached DONE (table refreshed by itself)");
if (!doneVisible) console.log((await page.locator("main").innerText()).slice(0, 900));
await page.getByRole("button", { name: "Tentativas" }).first().click();
await page.getByText("Histórico de tentativas").waitFor();
await page.getByRole("dialog").locator(".badge-success").first().waitFor({ timeout: 10000 }).catch(() => {});
check(await page.getByRole("dialog").locator(".badge-success").first().isVisible().catch(() => false), "attempt history shows SUCCESS with HTTP status");
await shot("04-attempts");
await page.keyboard.press("Escape");
await axe("events");
await go("Falhas e retries");
await page.getByText("Nenhuma falha").waitFor();
check(true, "failures page shows the empty state when nothing failed");
await go("Webhooks");
await page.getByText("smoke-receiver").first().waitFor();
check(await page.getByText("v2").first().isVisible(), "webhook listed with contract v2");
await shot("05-webhooks");
await axe("webhooks");

console.log("== audit trail: filters, mask, detail, export");
{
  // Cross-origin header exposure: without Access-Control-Expose-Headers the browser would hide the pagination totals from the SPA.
  const headers = await page.evaluate(async ({ core, token }) => {
    const response = await fetch(`${core}/api/v1/audit-events?size=1`, { headers: { Authorization: `Bearer ${token}` } });
    return { total: response.headers.get("x-total-count"), page: response.headers.get("x-page"), size: response.headers.get("x-page-size"), rid: response.headers.get("x-request-id") };
  }, { core: CORE, token: bearer });
  check(Number(headers.total) >= 1 && headers.size === "1" && !!headers.rid, `pagination and correlation headers are readable cross-origin (total=${headers.total}, size=${headers.size})`);
}
await go("Rastreabilidade");
await page.getByText("Integration Created").first().waitFor();
await page.getByLabel("Resultado").selectOption("SUCCESS");
await page.getByLabel("Buscar").fill("Agente Exemplo");
await page.getByRole("button", { name: "Aplicar filtros" }).click();
await page.waitForTimeout(600);
const rows = await page.locator("tbody tr").count();
check(rows >= 1, `filtered audit returns rows (${rows})`);
await page.getByRole("button", { name: "Limpar" }).click();
await page.waitForTimeout(400);
await page.getByRole("button", { name: /Ver detalhes/ }).first().click();
await page.getByRole("heading", { name: "Detalhe do evento" }).waitFor();
check(await page.getByRole("dialog").getByText("Request ID").isVisible(), "detail shows request id");
await shot("06-audit-detail");
await page.getByRole("button", { name: "Revelar dados" }).click();
check(await page.getByRole("button", { name: "Mascarar dados" }).isVisible(), "reveal toggle works");
await page.keyboard.press("Escape");
const [download] = await Promise.all([page.waitForEvent("download"), page.getByRole("button", { name: "Exportar CSV" }).click()]);
const csv = fs.readFileSync(await download.path(), "utf8");
check(csv.startsWith("id,createdAt,action") && csv.includes("INTEGRATION_CREATED") && !csv.includes(clientSecret), "CSV export downloaded with events and no secret");
await axe("audit");

console.log("== users and sessions");
await go("Usuários");
await page.getByText(email).waitFor();
check(await page.getByText("(você)").isVisible(), "own row marked and not manageable");
await page.getByRole("button", { name: "Convidar usuário" }).click();
await page.getByLabel("E-mail", { exact: true }).fill(`viewer-${Date.now()}@e2e.test`);
await page.getByRole("dialog").getByLabel("Papel").selectOption("VIEWER");
await page.getByRole("button", { name: "Enviar convite" }).click();
await page.getByText(/Convite enviado/).waitFor();
check(true, "invited a VIEWER through the UI");
await shot("07-users");
await axe("users");
await go("Sessões");
await page.getByText("ESTA SESSÃO").waitFor();
check(true, "current session listed and flagged");
await shot("08-sessions");
await axe("sessions");

console.log("== api docs");
await go("Documentação da API");
await page.getByText("/api/v1/integrations/{id}/rotate-secret").waitFor();
await page.getByLabel("Filtrar endpoints").fill("callbacks");
check((await page.locator("tbody tr").count()) >= 5, "OpenAPI-driven endpoint table filters");
await shot("09-api-docs");
await axe("api docs");

console.log("== keyboard + focus");
await page.goto(`${UI}/integrations`);
await page.waitForTimeout(800);
const focusedIsTitle = await page.evaluate(() => document.activeElement?.id);
check(focusedIsTitle === "page-title", `focus lands on the page heading after navigation (${focusedIsTitle})`);
await page.keyboard.press("Tab"); await page.keyboard.press("Shift+Tab");
check(await page.locator(".skip-link").count() === 1, "skip link present");

console.log("== responsive (390px)");
await page.setViewportSize({ width: 390, height: 800 });
await page.waitForTimeout(300);
const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
check(overflow <= 1, `no horizontal page scroll on mobile (overflow ${overflow}px)`);
if (overflow > 1) console.log(await page.evaluate(() => [...document.querySelectorAll("body *")].filter((e) => e.getBoundingClientRect().right > window.innerWidth + 1).slice(0, 12).map((e) => `${e.tagName}.${e.className} right=${Math.round(e.getBoundingClientRect().right)} w=${Math.round(e.getBoundingClientRect().width)}`).join("\n")));
check(await page.getByRole("button", { name: /Menu/ }).isVisible(), "menu toggle visible on mobile");
await page.getByRole("button", { name: /Menu/ }).click();
check(await page.getByRole("link", { name: "Rastreabilidade", exact: true }).isVisible(), "mobile menu opens with navigation");
await shot("10-mobile");
await page.getByRole("link", { name: "Rastreabilidade", exact: true }).click();
await page.waitForTimeout(500);
const auditOverflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
check(auditOverflow <= 1, `audit page fits mobile width (overflow ${auditOverflow}px)`);
if (auditOverflow > 1) console.log(await page.evaluate(() => [...document.querySelectorAll("body *")].filter((e) => e.getBoundingClientRect().right > window.innerWidth + 1).slice(0, 8).map((e) => `${e.tagName}.${e.className} right=${Math.round(e.getBoundingClientRect().right)}`).join("\n")));
await page.setViewportSize({ width: 1360, height: 900 });

console.log("== global logout revokes the session");
await page.getByRole("button", { name: "Sair de tudo" }).click();
await page.getByRole("button", { name: "Encerrar todas as sessões" }).click();
await page.getByRole("button", { name: "Entrar" }).waitFor();
check(true, "'Sair de tudo' returns to the login screen");
check(consoleErrors.length === 0, `no console/page errors (${consoleErrors.length})` + (consoleErrors.length ? " → " + consoleErrors.slice(0, 3).join(" | ") : ""));
await browser.close();
console.log(failures.length ? `\nE2E FAILED (${failures.length})` : "\nE2E PASSED");
process.exit(failures.length ? 1 : 0);
