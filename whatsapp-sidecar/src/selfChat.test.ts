import { test } from "node:test";
import assert from "node:assert/strict";
import type { WAMessage } from "baileys";
import { approvalCommand } from "./inboundFilter.js";
import {
  IdsEnviados, classificarMensagemPropria, devoResponder, ehTeste, jidProprio, respostaSegura, resultadoRegistro, resumoComando,
  textoConfirmacao, textoOuvindo,
} from "./selfChat.js";

const SELF = { id: "5541999999999:12@s.whatsapp.net", lid: "123456789012345:12@lid" };
const UUID = "3414aecb-cc0f-4c28-b8bf-d363ce5557c7";

function propria(remoteJid: string, message: WAMessage["message"]): WAMessage {
  return { key: { fromMe: true, remoteJid, id: "wamid-own" }, message } as WAMessage;
}

test("command in the self chat (phone number) is a COMANDO", () => {
  assert.equal(classificarMensagemPropria(propria("5541999999999@s.whatsapp.net", { conversation: `APROVAR ${UUID}` }), SELF), "COMANDO");
});

test("command in the self chat addressed by LID is a COMANDO", () => {
  assert.equal(classificarMensagemPropria(propria("123456789012345@lid", { extendedTextMessage: { text: ` rejeitar ${UUID} ` } }), SELF), "COMANDO");
});

test("POMBO TESTE is a TESTE, in any case and with spaces", () => {
  for (const text of ["POMBO TESTE", "pombo teste", "  Pombo   Teste "])
    assert.equal(classificarMensagemPropria(propria("5541999999999@s.whatsapp.net", { conversation: text }), SELF), "TESTE");
});

test("history sync and other protocol messages are PROTOCOLO", () => {
  const m = propria("5541999999999@s.whatsapp.net", { protocolMessage: { type: 5 } } as WAMessage["message"]);
  assert.equal(classificarMensagemPropria(m, SELF), "PROTOCOLO");
});

test("other text in the self chat is OUTRA; own message to someone else is NAO_E_CHAT_PROPRIO", () => {
  assert.equal(classificarMensagemPropria(propria("5541999999999@s.whatsapp.net", { conversation: "lembrar pão" }), SELF), "OUTRA");
  assert.equal(classificarMensagemPropria(propria("5511888888888@s.whatsapp.net", { conversation: `APROVAR ${UUID}` }), SELF), "NAO_E_CHAT_PROPRIO");
});

test("without the account identity nothing is accepted", () => {
  assert.equal(classificarMensagemPropria(propria("5541999999999@s.whatsapp.net", { conversation: `APROVAR ${UUID}` }), undefined), "SEM_IDENTIDADE");
});

test("receipts never look like a command or a test, and carry only the short id", () => {
  for (const r of ["REGISTRADO", "DUPLICADO", "FALHA"] as const) {
    const text = textoConfirmacao(r, `APROVAR ${UUID}`);
    assert.ok(respostaSegura(text), text);
    assert.equal(approvalCommand(text), false);
    assert.ok(text.includes("3414aecb"));
    assert.ok(!text.includes(UUID));
  }
  assert.match(textoConfirmacao("REGISTRADO", `rejeitar ${UUID}`), /^✅ Pombo recebeu REJEITAR 3414aecb\./);
  assert.ok(respostaSegura(textoOuvindo(new Date())));
});

test("listening reply uses Brasília time", () => {
  assert.equal(textoOuvindo(new Date("2026-12-11T02:41:00Z")), "🕊️ Pombo ouvindo — 23:41");
});

test("core outcome maps to the receipt", () => {
  assert.equal(resultadoRegistro({ ok: true, duplicate: false }), "REGISTRADO");
  assert.equal(resultadoRegistro({ ok: true, duplicate: true }), "DUPLICADO");
  assert.equal(resultadoRegistro({ ok: false, duplicate: false }), "FALHA");
});

test("only live or just-delivered messages get an answer", () => {
  const agora = Date.parse("2026-12-11T02:41:00Z");
  const s = agora / 1000;
  assert.equal(devoResponder("notify", undefined, agora), true);
  assert.equal(devoResponder("append", s - 60, agora), true);
  assert.equal(devoResponder("append", s - 11 * 60, agora), false, "old message delivered after a reconnect: no late answer");
  assert.equal(devoResponder("append", undefined, agora), false);
  assert.equal(devoResponder("history", s, agora), false);
});

test("sent ids are remembered, bounded, oldest dropped first", () => {
  const ids = new IdsEnviados(2);
  ids.add("a"); ids.add("b"); ids.add("c"); ids.add(undefined);
  assert.equal(ids.has("a"), false);
  assert.equal(ids.has("b"), true);
  assert.equal(ids.has("c"), true);
  assert.equal(ids.has(null), false);
});

test("helpers", () => {
  assert.deepEqual(resumoComando(` aprovar ${UUID}`), { verbo: "APROVAR", curto: "3414aecb" });
  assert.equal(jidProprio(SELF), "5541999999999@s.whatsapp.net");
  assert.equal(jidProprio(undefined), null);
  assert.equal(ehTeste("pombo testes"), false);
});
