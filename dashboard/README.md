# messager-dashboard

SPA de controle para o `messaging-core` (gateway de mensageria multi-tenant em
`~/projects/messager-interface`). React + TypeScript + Vite, consumindo a API pública do
núcleo via Bearer JWT.

## Autenticação humana

O dashboard usa email e senha com segundo fator TOTP (Google Authenticator ou app compatível).
O primeiro ADMIN recebe um convite pela API administrativa do `messaging-core`; o link de
ativação chega por email. No primeiro login, a tela mostra um QR para configurar o TOTP e
oito códigos de recuperação de uso único. Há fluxo de "Esqueci minha senha" por link de
email; trocar a senha não desabilita o TOTP. As credenciais técnicas `clientId`/`clientSecret`
ficam reservadas para integrações e continuam usando `/oauth/token`.

O access token humano fica apenas na memória da SPA, com renovação automática por cookie
HttpOnly rotativo. Um refresh da página preserva a sessão enquanto o cookie for válido.
Para o passo a passo do convite inicial, SMTP/Mailpit e variáveis de segurança, veja o
`README.md` do `messager-interface`.

## Telas

Navegação lateral agrupada (Operação · Integrações · Governança · Desenvolvedores), com URLs próprias e
itens **filtrados pelo papel** do usuário (apenas exibição — o core autoriza cada chamada). Papéis:
`OWNER`/`ADMIN` (tudo), `OPERATOR` (mensagens, contatos, grupos), `VIEWER` (leitura e rastreabilidade), `BILLING` (sem acesso operacional).

- **Saúde da operação** (`/health`): status da plataforma (banco, workers, migrações, fila de webhooks, criptografia,
  rate limit, adaptadores) e números **do seu tenant** (canais, integrações sem heartbeat, entregas, falhas). Atualiza a cada 30 s.
- **Contas e canais**: WhatsApp (QR), Telegram (BotFather), Discord, email (SMTP/IMAP) e SMS Twilio. Segredos vão ao core só
  no cadastro e não reaparecem. **Detalhes** reabre o QR vigente do WhatsApp e a URL do webhook SMS.
- **Contatos / Grupos / Impressoras**: como antes (permitir/bloquear, scopes, grupos, IPP com página de teste).
- **Integrações** (`/integrations`): cards com status, tipo, descrição, scopes, última atividade, eventos e falhas; **criar** (preset de agente de IA),
  **editar permissões**, **rotacionar secret**, **ativar/desativar**, **revogar** (com confirmação), **copiar exemplo OAuth**, **configurar** e
  **testar callback**, histórico de eventos da integração. Segredos aparecem **uma única vez** num diálogo dedicado.
- **Webhooks** (`/callbacks`): lista com status, contrato v1/v2, fila e última entrega; criar, pausar/retomar, testar, reenviar falhas,
  rotacionar secret, atualizar para v2 e guia de validação da assinatura (HMAC, timestamp, replay).
- **Eventos de webhook** (`/events`) e **Falhas e retries** (`/failures`): entregas com filtros (status, webhook), paginação,
  histórico de **tentativas** (HTTP, duração, erro) e reenvio de dead-letters.
- **Rastreabilidade** (`/audit`): filtros por período, tipo (ação), ator, integração, recurso, resultado e **request ID**; busca livre,
  paginação, **exportação CSV/JSON**, detalhe do evento e **máscara de dados sensíveis** (e-mails, telefones, IPs, trechos com cara de credencial)
  com “Revelar dados” sob demanda. A trilha é append-only.
- **Usuários** (`/users`): listar/buscar/filtrar, **convidar**, trocar **papel**, **desativar/reativar**, **remover** (OWNER/ADMIN, respeitando a hierarquia).
- **Sessões** (`/sessions`): sessões ativas (origem mascarada, navegador, última atividade), encerrar uma ou **todas as outras**. No topo: **Sair** e **Sair de tudo**.
- **Documentação da API** (`/api-docs`): começo rápido (OAuth, envio com `Idempotency-Key`, validação de webhook em TypeScript), convenções e a lista de endpoints
  carregada do OpenAPI do core, com busca e links para Swagger UI.

Comportamento comum: **skeletons** de carregamento, estados vazios, mensagens de erro em português traduzidas dos códigos da API
(`forbidden`, `rate_limited`, …), **confirmação** para ações destrutivas, paginação/ordenação do servidor e renovação transparente da sessão
quando o core responde 401 (ex.: papel alterado). Acessibilidade: link “Ir para o conteúdo”, landmarks, foco movido ao título a cada navegação, diálogos nativos
(`<dialog>`: foco preso, Esc fecha), tabelas com legenda e cabeçalhos, `aria-live` para status, `:focus-visible`, respeito a `prefers-reduced-motion`; layout responsivo
(menu recolhível, tabelas com rolagem horizontal).

## Como rodar do zero

```bash
npm install
cp .env.example .env   # ajuste VITE_MESSAGING_CORE_URL se o núcleo não estiver em 127.0.0.1:8090
npm run dev
```

Para o build servido por Docker (host `5175` → nginx **não-root** na `8080`), use:

```bash
cp .env.example .env
# VITE_MESSAGING_CORE_URL=http://127.0.0.1:8090
docker compose up -d --build
```

`VITE_MESSAGING_CORE_URL` é incorporada no build pelo Vite: altere-a antes do build/reconstrua a
imagem. `npm run dev` usa `5173`; o Docker publica `5175`. O core deve liberar CORS para ambas
as origens. O default de `messaging.cors.allowed-origins` já inclui `127.0.0.1` e `localhost` nas
portas `5173` e `5175`.

## Testes, lint e build

```bash
npm test        # node --test: permissões, máscara de dados, query/paginação, exemplos OAuth, erros amigáveis, respostas HTTP
npm run lint    # oxlint (0 erros; 5 warnings pré-existentes de páginas antigas)
npm run build   # tsc -b + vite build
```

A lógica que decide comportamento (matriz de permissões espelhando o servidor, máscara, construção de filtros, mapeamento de erros) fica em `src/lib/` sem
dependência de React e é testada diretamente.

**E2E em navegador real** (`e2e/`): `./e2e/run-e2e.sh` sobe o backend real em containers (smoke stack do `messager-interface`, construído do código-fonte) e este SPA, e conduz o
Chromium (Playwright) por: ativação + TOTP + recovery codes, criação de integração de agente de IA com segredo exibido uma vez, webhook de teste entregue e histórico de tentativas, rastreabilidade
(filtros, detalhe, máscara, exportação CSV), usuários, sessões, documentação da API, foco/teclado, layout a 390 px e “Sair de tudo”, além de uma varredura **axe-core** (WCAG 2.0/2.1 A/AA) em cada tela
(0 violações sérias/críticas) e ausência de erros no console. Playwright/axe são instalados temporariamente (não são dependências do projeto). O E2E ainda não roda no CI (exige o stack completo).

## Imagem Docker

Base `nginxinc/nginx-unprivileged` fixada por digest (uid 101, porta 8080, `HEALTHCHECK` em `/healthz`), `read_only` + tmpfs no compose, `cap_drop: ALL`.
O nginx envia CSP restritiva (`connect-src 'self'` + a URL do core informada em `VITE_MESSAGING_CORE_URL` **no build**), `X-Frame-Options: DENY`, `nosniff`,
`Referrer-Policy: no-referrer`; assets com hash são `immutable` e o `index.html` sempre revalida. CI em `.github/workflows/ci.yml` (lint, testes, build, headers do nginx, Trivy, SBOM).

## Limitações conhecidas

- O envio de convites/recuperação depende de SMTP no core; para desenvolvimento, use o Mailpit do compose do `messager-interface`.
- Discord depende de um bot com intent privilegiado Message Content habilitado; o formulário não cria o bot nem o instala no servidor.
- Email inbound não aciona automação, pois o campo `From` sozinho não prova identidade.
- SMS exige URL pública HTTPS para webhook e pode gerar cobrança Twilio.
- Impressoras IPP precisam anunciar PDF; a página de teste não possui fila ou confirmação física.
- `AUTOMATION_OUTBOUND` e `BROADCAST` podem ser editados, mas o core ainda não os aplica ao envio; só `AUTOMATION_INBOUND` participa do callback.
- A tela Contatos carrega a associação de cada grupo ao abrir o editor; muitos grupos podem deixá-la lenta.
- QR, estado do canal e saúde dependem de polling; não há atualização em tempo real. O roteamento é próprio (sem biblioteca) e a UI é apenas em português.
- Telas Contatos/Grupos/Canais/Impressoras ainda usam o padrão antigo de carregamento (warnings de lint pré-existentes) e `window.confirm` em alguns fluxos.
- Não há testes de componente (React Testing Library); a cobertura é a lógica em `src/lib/` mais o E2E de navegador acima (manual/local, fora do CI).
- Não há tela de billing/planos (fora de escopo desta etapa).
