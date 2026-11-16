import assert from "node:assert/strict";
import { test } from "node:test";
import { phoneWarning } from "../src/lib/phone.ts";

test("avisa quando falta o 55, sem corrigir", () => {
  assert.match(phoneWarning("41984450529", "WHATSAPP"), /55 do Brasil.*5541984450529/);
  assert.match(phoneWarning("(41) 8445-0529", "WHATSAPP"), /554184450529/);
  assert.equal(phoneWarning("554184450529", "WHATSAPP"), null);
  assert.equal(phoneWarning("ti@pb.com", "WHATSAPP"), null);
  assert.equal(phoneWarning("", "WHATSAPP"), null);
});

test("SMS pede o + do E.164", () => {
  assert.match(phoneWarning("41984450529", "SMS"), /\+5541984450529/);
  assert.match(phoneWarning("5541984450529", "SMS"), /E\.164/);
  assert.equal(phoneWarning("+5541984450529", "SMS"), null);
});
