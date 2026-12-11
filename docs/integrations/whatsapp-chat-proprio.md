# Aprovações pelo WhatsApp no chat próprio

O operador aprova ou rejeita pedidos (do Arara, por exemplo) respondendo na conversa consigo mesmo. O canal fica
configurado em `WHATSAPP_SELF_APPROVAL_CHANNEL_ID`, no sidecar.

## Comandos e respostas

| O operador manda no chat próprio | O Pombo faz | O Pombo responde no mesmo chat |
|---|---|---|
| `APROVAR <uuid>` ou `REJEITAR <uuid>` | Registra no core (`MESSAGE_RECEIVED`), que avisa a integração pelo callback HMAC v2 | "✅ Pombo recebeu APROVAR 3414aecb. A decisão segue para o Arara." |
| O mesmo comando de novo | Nada de novo; o core reconhece a duplicata | "ℹ️ Pombo já tinha recebido esse comando (3414aecb)." |
| Comando quando o core não responde | Tenta 3 vezes e desiste | "⚠️ Pombo não conseguiu registrar o comando (3414aecb). Tente de novo em alguns minutos." |
| `POMBO TESTE` | Nada vai para o core | "🕊️ Pombo ouvindo — 23:41" (horário de Brasília) |

**Sem resposta nenhuma em poucos segundos, o aparelho vinculado deixou de receber.** Nesse caso, repareie o canal (veja abaixo).

Regras das respostas:
- Elas nunca repetem o comando inteiro, então não podem ser lidas como comando.
- O eco das mensagens enviadas pelo próprio sidecar é ignorado: o ID de cada uma é escolhido antes do envio.
- Só há resposta a mensagens ao vivo ou entregues até 10 minutos depois de uma reconexão. Nada de resposta atrasada por histórico.
- `WHATSAPP_SELF_APPROVAL_ACK=0` desliga as respostas.
- `WHATSAPP_SELF_APPROVAL_DIAGNOSTIC=1` liga os logs de contagem por evento (`selfApprovalDiagnostic`), sem texto nem telefone.
- `GET /sessions/{id}/status` no sidecar mostra `lastSelfMessageAt`: a última mensagem própria que chegou de outro aparelho da conta.

## Reparar o mesmo canal

**Painel:** Canais → Detalhes do canal WhatsApp → **Reparear (mesmo canal)** → escanear o QR com o **mesmo número**.

**API:** `POST /api/v1/channels/{id}/repair`, com o escopo `channels:manage`. Devolve o canal em `PENDING_PAIRING` com o QR. Consulte `GET /api/v1/channels/{id}` até ficar `CONNECTED`.

O que acontece:
1. O sidecar desconecta o aparelho atual, que sai da lista "Dispositivos conectados" do celular.
2. A sessão antiga vai para `sessions/.reparo/<canal>-<data UTC>`, com permissão 700. Ficam os 3 backups mais recentes de cada canal. Nada de `.reparo` é reaberto na inicialização.
3. Um pareamento novo é aberto **no mesmo UUID**. Contatos, conversas, mensagens, callbacks e o vínculo com o Arara continuam valendo.
4. Só a **mesma conta** é aceita. Se outra conta escanear:
   - o sidecar a desconecta e guarda essa sessão em `.reparo/…-numero-errado`;
   - mostra um QR novo;
   - registra `repair NUMBER_MISMATCH`, sem os números.
5. A auditoria registra `CHANNEL_REPAIR_REQUESTED` com quem pediu.

Se o painel ou o core estiverem fora, use o plano B no servidor. O comando pede o reparo direto ao sidecar e desenha o QR no terminal:
```bash
docker exec -i -w /app messager-interface-whatsapp-sidecar-1 node - <canal> <numero-com-DDI> < scripts/whatsapp-reparar-terminal.cjs
```

Para ver o log sem expor dados:
```bash
docker logs -f --since 5m messager-interface-whatsapp-sidecar-1 2>&1 | python3 -u scripts/whatsapp-filtrar-log.py
```

## Incidente de 10/12/2026 (por que isto existe)

**Sintoma:**
- O pedido de aprovação de produto saiu às 22:45 e apareceu no WhatsApp.
- Os `APROVAR <uuid>` mandados às 22:46, às 22:50 e depois não chegaram ao core.
- O operador não tinha como saber e repetiu o comando várias vezes.

**O que foi provado:**
- O sidecar não recebia **nenhuma** mensagem própria vinda do celular:
  - os eventos `messages.upsert` tinham sempre `own=0`;
  - num teste ao vivo, nada chegou;
  - não houve nenhum erro de decodificação ou decifração no Baileys 7.0.0;
  - a credencial tinha `me.id` e `me.lid`.

  Logo, o WhatsApp tinha parado de entregar a esse aparelho vinculado o que o operador mandava para si mesmo.
- Um pareamento novo no mesmo canal resolveu na hora. O `APROVAR` foi aceito, o core gravou e o Arara registrou `PRODUCT_APPROVED` às 23:32:44.

**O que não foi provado:** por que o WhatsApp parou de entregar ao aparelho antigo. Houve uma queda com `statusCode=428` às 22:40, pouco antes, mas não há prova de que ela foi a causa.

**O que mudou:**
- a resposta a cada comando e o `POMBO TESTE`, para o problema não passar despercebido;
- o reparo do mesmo canal em um clique, que antes exigia 5 passos manuais no servidor.

## Limitações

- A causa não está confirmada, e o código não consegue impedir que o WhatsApp pare de entregar a um aparelho vinculado.
- Não há detecção automática sem ação do operador. O alarme é a falta de resposta a um comando ou ao `POMBO TESTE`.
- O reparo exige escanear o QR no celular. Não existe reparo totalmente automático.
- Se o aparelho antigo já estiver desconectado do WhatsApp, o sidecar não consegue tirá-lo da lista do celular (`logout=skipped`). Remova-o pelo celular.
- A resposta "Pombo recebeu" confirma o registro no Pombo, não a decisão no Arara. O Arara ainda confere prazo, versão e estado.
