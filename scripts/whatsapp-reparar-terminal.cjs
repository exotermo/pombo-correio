// Plano B do "Reparear (mesmo canal)" do painel, para quando o painel ou o core estiverem fora: pede ao sidecar o reparo
// do MESMO canal e desenha o QR no terminal. Não grava nem registra o QR; o token interno vem do próprio contêiner.
//
//   docker exec -i -w /app messager-interface-whatsapp-sidecar-1 node - <channelId> [numero-esperado] < scripts/whatsapp-reparar-terminal.cjs
//
// numero-esperado (só dígitos com DDI) faz o sidecar recusar o pareamento com outra conta. Sem ele, qualquer conta vale.
const { PNG } = require("pngjs");
const [ID, ESPERADO] = process.argv.slice(2);
const BASE = process.env.SIDECAR_URL || "http://127.0.0.1:8091";
const H = { "X-Internal-Token": process.env.SIDECAR_INTERNAL_TOKEN || "", "Content-Type": "application/json" };
const espera = (ms) => new Promise((r) => setTimeout(r, ms));

function desenhar(dataUrl) {
  const png = PNG.sync.read(Buffer.from(dataUrl.split(",")[1], "base64"));
  const W = png.width, escuro = (x, y) => png.data[(y * W + x) * 4] < 128;
  let x0 = -1; for (let d = 0; d < W && x0 < 0; d++) if (escuro(d, d)) x0 = d;
  let run = 0; while (escuro(x0 + run, x0)) run++;
  const m = run / 7, n = Math.round((W - 2 * x0) / m), q = 2;
  const at = (i, j) => i >= 0 && j >= 0 && i < n && j < n && escuro(Math.floor(x0 + (i + 0.5) * m), Math.floor(x0 + (j + 0.5) * m));
  const out = [];
  for (let j = -q; j < n + q; j += 2) {
    let s = "";
    for (let i = -q; i < n + q; i++) { const a = !at(i, j), b = !at(i, j + 1); s += a && b ? "█" : a ? "▀" : b ? "▄" : " "; }
    out.push(s);
  }
  return out.join("\n");
}

(async () => {
  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(ID || "")) {
    console.error("uso: ... node - <channelId> [numero-esperado]"); process.exit(64);
  }
  const r0 = await fetch(`${BASE}/sessions/${ID}/repair`, { method: "POST", headers: H, body: JSON.stringify({ expectedPhoneNumber: ESPERADO || null }) });
  const corpo = await r0.json().catch(() => ({}));
  console.log("reparo:", r0.status, corpo.logout === "done" ? "(aparelho antigo desconectado)" : "(remova o aparelho antigo pelo celular, se ainda aparecer)");
  if (!r0.ok) process.exit(1);
  let ultimo = null; const fim = Date.now() + 4 * 60 * 1000;
  while (Date.now() < fim) {
    const r = await fetch(`${BASE}/sessions/${ID}/status`, { headers: H });
    const s = r.ok ? await r.json() : {};
    if (s.status === "CONNECTED") { console.log("\x1b[2J\x1b[HCONECTADO. Mande POMBO TESTE no chat próprio para conferir."); return; }
    if (s.qrCode && s.qrCode !== ultimo) {
      ultimo = s.qrCode;
      console.log("\x1b[2J\x1b[H" + desenhar(s.qrCode) +
        "\nWhatsApp > Dispositivos conectados > Conectar dispositivo (use o MESMO número). O QR troca sozinho a cada ~20 s.");
    }
    await espera(2000);
  }
  console.log("Tempo esgotado sem conectar. Rode de novo.");
  process.exit(2);
})().catch((e) => { console.error("erro:", e.message); process.exit(1); });
