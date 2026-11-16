import { test } from "node:test";
import assert from "node:assert/strict";
import type { WAMessage } from "baileys";
import { parseInboundMessage, resolverLid } from "./inboundFilter.js";

function makeMessage(overrides: Partial<WAMessage>): WAMessage {
  return {
    key: { fromMe: false, remoteJid: "5511888888888@s.whatsapp.net", id: "wamid-1" },
    message: { conversation: "oi" },
    ...overrides,
  } as WAMessage;
}

test("own message (fromMe) is ignored", () => {
  const message = makeMessage({ key: { fromMe: true, remoteJid: "5511888888888@s.whatsapp.net", id: "wamid-1" } });
  assert.equal(parseInboundMessage(message), null);
});

test("status broadcast is ignored", () => {
  const message = makeMessage({ key: { fromMe: false, remoteJid: "status@broadcast", id: "wamid-1" } });
  assert.equal(parseInboundMessage(message), null);
});

test("group message is ignored", () => {
  const message = makeMessage({ key: { fromMe: false, remoteJid: "123456-group@g.us", id: "wamid-1" } });
  assert.equal(parseInboundMessage(message), null);
});

test("valid plain text is forwarded", () => {
  const message = makeMessage({});
  assert.deepEqual(parseInboundMessage(message), {
    externalMessageId: "wamid-1",
    from: "5511888888888",
    text: "oi",
  });
});

test("valid extendedTextMessage text is forwarded", () => {
  const message = makeMessage({ message: { extendedTextMessage: { text: "tudo bem?" } } });
  assert.deepEqual(parseInboundMessage(message), {
    externalMessageId: "wamid-1",
    from: "5511888888888",
    text: "tudo bem?",
  });
});

test("message with no text is ignored", () => {
  const message = makeMessage({ message: { imageMessage: {} } });
  assert.equal(parseInboundMessage(message), null);
});

test("message with no message.key.id is ignored", () => {
  const message = makeMessage({ key: { fromMe: false, remoteJid: "5511888888888@s.whatsapp.net" } });
  assert.equal(parseInboundMessage(message), null);
});

test("LID sender becomes the real number when Baileys gives it", () => {
  const message = makeMessage({ key: { fromMe: false, remoteJid: "42237060739264@lid", id: "wamid-2", remoteJidAlt: "554184450529@s.whatsapp.net" } as never });
  assert.equal(parseInboundMessage(message)?.from, "554184450529");
  const antigo = makeMessage({ key: { fromMe: false, remoteJid: "42237060739264@lid", id: "wamid-3", senderPn: "554184450529@s.whatsapp.net" } as never });
  assert.equal(parseInboundMessage(antigo)?.from, "554184450529");
  const semNumero = makeMessage({ key: { fromMe: false, remoteJid: "42237060739264@lid", id: "wamid-4" } });
  assert.equal(parseInboundMessage(semNumero)?.from, "42237060739264@lid");
});

test("LID without phone in the message is resolved through Baileys' LID table", async () => {
  assert.equal(await resolverLid("247081650405618@lid", async () => "554192923068:12@s.whatsapp.net"), "554192923068");
  assert.equal(await resolverLid("247081650405618@lid", async () => null), "247081650405618@lid");
  assert.equal(await resolverLid("247081650405618@lid", async () => { throw new Error("store fechado"); }), "247081650405618@lid");
  assert.equal(await resolverLid("554184450529", async () => "x"), "554184450529");
});
