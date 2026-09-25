import { test } from "node:test";
import assert from "node:assert/strict";
import type { WAMessage } from "baileys";
import { parseInboundMessage } from "./inboundFilter.js";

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
    from: "5511888888888@s.whatsapp.net",
    text: "oi",
  });
});

test("valid extendedTextMessage text is forwarded", () => {
  const message = makeMessage({ message: { extendedTextMessage: { text: "tudo bem?" } } });
  assert.deepEqual(parseInboundMessage(message), {
    externalMessageId: "wamid-1",
    from: "5511888888888@s.whatsapp.net",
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
