import assert from "node:assert/strict";
import { test } from "node:test";
import { canRepair, REPAIR_CONFIRMATION } from "../src/lib/channels.ts";

test("repair is offered for a connected or disconnected WhatsApp channel to who manages channels", () => {
  assert.equal(canRepair({ channelType: "WHATSAPP", status: "CONNECTED" }, true), true);
  assert.equal(canRepair({ channelType: "WHATSAPP", status: "DISCONNECTED" }, true), true);
});

test("repair is hidden otherwise", () => {
  assert.equal(canRepair({ channelType: "WHATSAPP", status: "CONNECTED" }, false), false);
  assert.equal(canRepair({ channelType: "WHATSAPP", status: "PENDING_PAIRING" }, true), false);
  assert.equal(canRepair({ channelType: "WHATSAPP", status: "CANCELED" }, true), false);
  assert.equal(canRepair({ channelType: "TELEGRAM", status: "CONNECTED" }, true), false);
  assert.equal(canRepair(null, true), false);
});

test("confirmation says the same number must be used and nothing is lost", () => {
  assert.match(REPAIR_CONFIRMATION, /MESMO número/);
  assert.match(REPAIR_CONFIRMATION, /histórico/);
});
