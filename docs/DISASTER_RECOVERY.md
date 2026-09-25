# Disaster recovery

Pré-requisitos: acesso ao último backup do banco, ao backup de configuração (`.env` com as **chaves AES**), à passphrase/chave privada `age`, e a um host com Docker.
Metas: **RPO** ≤ 24 h (≤ 5 min com WAL/PITR) · **RTO** ≤ 2 h.

## Cenários

| Cenário | Impacto | Caminho |
| --- | --- | --- |
| A. Corrupção/perda lógica no banco (bug, `DELETE` errado) | dados incorretos | Restore em base *scratch*, extrair/copiar o que falta, ou PITR |
| B. Perda total do host/volume Postgres | plataforma fora | Novo host + restore completo (abaixo) |
| C. Perda das chaves AES | credenciais de canais, TOTP e webhooks ilegíveis | Restaurar `.env` do backup de config; se perdidas: ver “Sem as chaves” |
| D. Vazamento de segredo/token | risco de acesso | Rotacionar (abaixo), não é restore |
| E. Perda do volume `whatsapp_sessions` | WhatsApp desconecta | Re-parear QR (canais permanecem cadastrados) |

## B — Restauração completa (passo a passo)

1. **Provisione** o host; instale Docker; clone o repositório na versão em produção (`git checkout vX.Y.Z`; imagens por tag/digest — ver `RELEASE.md`).
2. **Restaure a configuração**: decifre o backup de config e recoloque `.env` (com `MESSAGING_CHANNEL_CREDENTIAL_KEY`, `MESSAGING_DASHBOARD_MFA_KEY`, `MESSAGING_JWT_SECRET`, `MESSAGING_ADMIN_TOKEN`, `POSTGRES_PASSWORD`, …) com `chmod 600`.
   ```bash
   openssl enc -d -aes-256-cbc -pbkdf2 -iter 600000 -pass file:$PASSFILE -in messager-config-….tar.enc | tar -x     # ou: age -d -i $IDENTITY … | tar -x
   ```
3. **Suba só o banco**: `docker compose up -d postgres redis`.
4. **Restaure o dump** (banco vazio recém-criado):
   ```bash
   export BACKUP_PASSPHRASE_FILE=… # ou BACKUP_AGE_IDENTITY_FILE
   ./scripts/restore-postgres.sh /caminho/messager-YYYYMMDDTHHMMSSZ.dump.enc --into-production --yes-overwrite
   ```
   O script verifica checksum, restaura e valida: versão do Flyway, tenants/usuários/integrações/auditoria, hashes BCrypt e o trigger append-only.
5. **Suba o restante**: `docker compose up -d`. O Flyway aplica migrations pendentes (se o backup é mais antigo que o código). Confirme `docker compose ps` (healthy) e
   `curl http://127.0.0.1:8090/actuator/health/readiness`.
6. **Reconcilie**:
   - Integrações: tokens já emitidos expiram em ≤ 15 min; nada a fazer. Confira `Integrações → Última atividade`.
   - Webhooks: entregas `PENDING/RETRY` retomam sozinhas; `DEAD` em *Falhas e retries*. Eventos entre o backup e a queda **não** existem mais — peça reenvio ao emissor
     (WhatsApp/Telegram reentregam parte; e-mail é relido por UID).
   - Canais: WhatsApp pode exigir novo pareamento se o volume `whatsapp_sessions` foi perdido. Telegram/Discord/e-mail/SMS reconectam sozinhos (credenciais cifradas vêm no dump).
   - Sessões de dashboard: continuam válidas (estão no banco); se a causa for segurança, `Sessões → Encerrar todas`.
7. **Smoke**: `./scripts/smoke-test.sh` num ambiente equivalente, e um fluxo manual (login → integração → webhook de teste).
8. **Pós-mortem**: registre linha do tempo, dados perdidos (RPO real) e tempo (RTO real); reinicie a rotina de backup.

## A — Recuperação pontual sem derrubar a produção

```bash
./scripts/restore-postgres.sh backups/messager-….dump.enc --keep     # restaura em restore_test_<ts> (não toca a produção)
docker compose exec postgres psql -U messaging -d restore_test_<ts>  # extraia o necessário; copie linhas com INSERT ... SELECT via dblink/COPY
docker compose exec postgres psql -U messaging -d postgres -c 'DROP DATABASE restore_test_<ts>'
```
Com WAL/PITR: `pgbackrest restore --type=time --target=…` em outra instância e compare.

## C — Sem as chaves AES

Sem `MESSAGING_CHANNEL_CREDENTIAL_KEY`: credenciais de Telegram/Discord/e-mail/SMS e **secrets de webhook** ficam ilegíveis (o app recusa canais afetados). Recuperação: gere nova chave,
recadastre as credenciais dos canais (novos `POST /channels`) e rotacione os webhooks (`rotate-secret`). Sem `MESSAGING_DASHBOARD_MFA_KEY`: TOTPs ilegíveis — cada usuário refaz o
enrolamento (peça a um administrador: limpar `totp_*` do usuário via SQL supervisionado e reconvidar). Por isso o backup das chaves é **obrigatório** e separado.

## D — Rotação após incidente

| Segredo | Como |
| --- | --- |
| `client_secret` de integração | `POST /api/v1/integrations/{id}/rotate-secret` (ou `/revoke`) |
| Secret de webhook | `POST /api/v1/callbacks/{id}/rotate-secret` |
| `MESSAGING_JWT_SECRET` | trocar no `.env` e reiniciar → **todos** os tokens (e sessões de dashboard) invalidam; clientes reobtêm token |
| `MESSAGING_ADMIN_TOKEN`, `SIDECAR_INTERNAL_TOKEN`, `MESSAGING_METRICS_TOKEN` | trocar no `.env` e reiniciar |
| Senha do Postgres | `ALTER USER` + `.env` + reiniciar o core |
| Sessões humanas | `Sessões → Encerrar todas` ou `POST /api/v1/dashboard-users/sessions/revoke-all` |

## Ensaios

Trimestral: simule o cenário B num host limpo cronometrando RTO (meta 2 h) e verificando RPO. Registre em `docs/dr-drills.md` (data, cenário, RTO/RPO medidos, falhas, ações).
