import { test } from "node:test";
import assert from "node:assert/strict";
import type { WAMessage } from "baileys";
import { aceitarUpsert, baixarImagem, MAX_IMAGE_BYTES, parseInboundMessage, resolverLid, timestampMs } from "./inboundFilter.js";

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

test("foto com legenda vira texto + imagem a baixar", () => {
  const parsed = parseInboundMessage(makeMessage({
    message: { imageMessage: { mimetype: "image/jpeg", caption: "tela travou", fileLength: 1234 } },
  } as Partial<WAMessage>));
  assert.equal(parsed?.text, "tela travou");
  assert.deepEqual(parsed?.image, { mimetype: "image/jpeg", fileLength: 1234 });
});

test("foto sem legenda passa; outro tipo de mídia não", () => {
  const foto = parseInboundMessage(makeMessage({ message: { imageMessage: { mimetype: "image/png" } } } as Partial<WAMessage>));
  assert.equal(foto?.text, "");
  assert.equal(foto?.image?.mimetype, "image/png");
  assert.equal(parseInboundMessage(makeMessage({ message: { imageMessage: { mimetype: "image/gif" } } } as Partial<WAMessage>)), null);
  assert.equal(parseInboundMessage(makeMessage({ message: { audioMessage: { mimetype: "audio/ogg" } } } as Partial<WAMessage>)), null);
});

test("baixarImagem respeita o limite e não derruba a mensagem se o download falhar", async () => {
  const base = { externalMessageId: "wamid-9", from: "5541", text: "" };
  const ok = await baixarImagem({ ...base, image: { mimetype: "image/jpeg", fileLength: 3 } }, async () => Buffer.from([1, 2, 3]), "ch");
  assert.deepEqual(ok, [{ filename: "whatsapp-wamid-9.jpg", contentType: "image/jpeg", contentBase64: "AQID" }]);
  let chamou = false;
  const grande = await baixarImagem({ ...base, image: { mimetype: "image/jpeg", fileLength: MAX_IMAGE_BYTES + 1 } },
    async () => { chamou = true; return Buffer.from([1]); }, "ch");
  assert.deepEqual(grande, []);
  assert.equal(chamou, false);
  const falhou = await baixarImagem({ ...base, image: { mimetype: "image/png", fileLength: 3 } }, async () => { throw new Error("x"); }, "ch");
  assert.deepEqual(falhou, []);
  assert.deepEqual(await baixarImagem(base, async () => Buffer.from([1]), "ch"), []);
});

test("append recente (chegou com o sidecar fora) passa; antigo e tipo desconhecido não", () => {
  const agora = Date.parse("2026-11-11T12:00:00Z");
  const de = (seg: number) => makeMessage({ messageTimestamp: Math.floor((agora - seg * 1000) / 1000) } as Partial<WAMessage>);
  assert.equal(aceitarUpsert("notify", de(0), agora), true);
  assert.equal(aceitarUpsert("append", de(5 * 60), agora), true);
  assert.equal(aceitarUpsert("append", de(13 * 3600), agora), false);
  assert.equal(aceitarUpsert("append", makeMessage({}), agora), false);   // sem data: histórico
  assert.equal(aceitarUpsert("outro", de(0), agora), false);
});

test("sentAt vem do messageTimestamp do WhatsApp", () => {
  const parsed = parseInboundMessage(makeMessage({ messageTimestamp: 1_762_862_400 } as Partial<WAMessage>));
  assert.equal(parsed?.sentAt, "2025-11-11T12:00:00.000Z");
  assert.equal(timestampMs({ toString: () => "1762862400" }), 1_762_862_400_000);
});

test("self approvals require the paired account, own chat and exact command", () => {
  const self = { id: "5511888888888:2@s.whatsapp.net", lid: "12345:2@lid" };
  const command = "APROVAR 110a4a45-a2db-47c4-a817-58d73039dbcd";
  const msg = (peer: string, text: string) => makeMessage({key:{fromMe:true,remoteJid:peer,id:"self-1"},message:{conversation:text}});
  for (const peer of ["5511888888888@s.whatsapp.net", "12345@lid"]) {
    assert.equal(parseInboundMessage(msg(peer,command),self)?.from,"5511888888888");
    assert.equal(parseInboundMessage(msg(peer,command)),null);
    assert.equal(parseInboundMessage(msg(peer,"Responda "+command),self),null);
  }
  for (const peer of ["5511999999999@s.whatsapp.net","999@lid","123@g.us"]) {
    assert.equal(parseInboundMessage(msg(peer,command),self),null);
  }
});

test("own approval tolerates surrounding whitespace and rejects additional prose", () => {
  const self = {id:"5511888888888:2@s.whatsapp.net"};
  const command = "APROVAR 110a4a45-a2db-47c4-a817-58d73039dbcd";
  const message = (text: string) => makeMessage({key:{fromMe:true,remoteJid:"5511888888888@s.whatsapp.net",id:"own"},message:{conversation:text}});
  assert.equal(parseInboundMessage(message("  "+command+"\n"),self)?.text,command);
  assert.equal(parseInboundMessage(message(command+" confirmado"),self),null);
});
