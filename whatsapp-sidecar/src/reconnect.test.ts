import { test } from "node:test";
import assert from "node:assert/strict";
import { ESPERA_BASE_MS, ESPERA_MAX_MS, esperaReconexaoMs } from "./reconnect.js";

test("a primeira reconexão espera o mínimo e a espera dobra a cada falha", () => {
  assert.equal(esperaReconexaoMs(1), ESPERA_BASE_MS);
  assert.equal(esperaReconexaoMs(2), ESPERA_BASE_MS * 2);
  assert.equal(esperaReconexaoMs(3), ESPERA_BASE_MS * 4);
});

test("a espera nunca passa do teto, nem com muitas falhas", () => {
  assert.equal(esperaReconexaoMs(10), ESPERA_MAX_MS);
  assert.equal(esperaReconexaoMs(1_000), ESPERA_MAX_MS);
});

test("valor inválido cai na primeira espera", () => {
  assert.equal(esperaReconexaoMs(0), ESPERA_BASE_MS);
  assert.equal(esperaReconexaoMs(-3), ESPERA_BASE_MS);
  assert.equal(esperaReconexaoMs(Number.NaN), ESPERA_BASE_MS);
});
