// Espera crescente entre tentativas de reconexão de uma sessão do WhatsApp. Antes o sidecar reconectava na hora, a cada
// falha: com o WhatsApp recusando o login (ex.: versão do protocolo antiga) isso virava uma tempestade de tentativas a
// cada ~2 s, o que ainda pode levar o número a um bloqueio temporário. Dobra a cada falha, com teto.

export const ESPERA_BASE_MS = 2_000;
export const ESPERA_MAX_MS = 60_000;

/** Quanto esperar antes da tentativa `tentativa` (1 = a primeira reconexão depois de uma queda). */
export function esperaReconexaoMs(tentativa: number): number {
  const n = Number.isFinite(tentativa) && tentativa > 1 ? Math.floor(tentativa) : 1;
  return Math.min(ESPERA_MAX_MS, ESPERA_BASE_MS * 2 ** (n - 1));
}
