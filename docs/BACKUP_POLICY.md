# Política de backup

Objetivos: **RPO ≤ 24 h** com o backup lógico diário (≤ 5 min se você habilitar WAL archiving, abaixo) e **RTO ≤ 2 h** seguindo `DISASTER_RECOVERY.md`.
Os procedimentos abaixo são automatizados por scripts versionados e **testados** (`scripts/test-backup-restore.sh` roda no CI).

## O que precisa de backup

| Item | Como | Frequência | Retenção |
| --- | --- | --- | --- |
| Banco `messaging` (todos os tenants, auditoria, filas, credenciais cifradas) | `scripts/backup-postgres.sh` (`pg_dump -Fc`, criptografado) | diária (ex.: 03:15 UTC) | diários 14 d · semanais (domingo) 8 sem · mensais (dia 1) 12 meses |
| **Chaves AES** (`MESSAGING_CHANNEL_CREDENTIAL_KEY`, `MESSAGING_DASHBOARD_MFA_KEY`), `MESSAGING_JWT_SECRET`, demais segredos | `scripts/backup-config.sh` (`.env` + compose, criptografado) | a cada mudança + semanal | 12 versões |
| Configuração de deploy (`docker-compose.yml`, `.env.example`, nginx) | idem (também está no git, sem segredos) | idem | idem |
| Sessões do WhatsApp (`whatsapp_sessions`, volume do sidecar) | snapshot do volume (`docker run --rm -v … tar`) | diária | 7 d |
| Redis | **nenhum** — só contadores efêmeros de rate limit | — | — |

> ⚠️ O dump do banco **sem as chaves AES é inútil** para credenciais de canais e TOTP; as chaves sem o dump também. Guarde os dois em **locais e credenciais diferentes**.

## Criptografia

- Padrão: AES-256-CBC com PBKDF2 (600 000 iterações) via `openssl`, senha em **arquivo** (`BACKUP_PASSPHRASE_FILE`, `chmod 600`, nunca em argumento/variável de ambiente/git).
- Recomendado: **`age`** com chave pública (`BACKUP_AGE_RECIPIENT`) — o servidor só possui a chave pública; a privada fica offline (`BACKUP_AGE_IDENTITY_FILE` só na hora de restaurar).
- O dump nunca toca o disco sem cifra (pipeline `pg_dump | encrypt`); arquivos `600`, diretório `700`; cada arquivo tem `.sha256` (integridade do ciphertext).
- Após criar, o script **valida** o arquivo (descriptografa e lista o catálogo com `pg_restore --list`) antes de aceitá-lo e aplicar a retenção.

## Automação

```cron
15 3 * * *  cd /opt/messager && BACKUP_DIR=/var/backups/messager BACKUP_AGE_RECIPIENT=age1… ./scripts/backup-postgres.sh >> /var/log/messager-backup.log 2>&1
30 3 * * 0  cd /opt/messager && BACKUP_DIR=/var/backups/messager-config BACKUP_AGE_RECIPIENT=age1… ./scripts/backup-config.sh  >> /var/log/messager-backup.log 2>&1
```

Depois **copie para fora do host** (objeto imutável/versionado: S3 Object Lock, B2, `rclone` para outro provedor). Backup no mesmo disco não é backup.
Variáveis de retenção: `RETENTION_DAILY_DAYS=14`, `RETENTION_WEEKLY_WEEKS=8`, `RETENTION_MONTHLY_MONTHS=12`.

## Backup incremental / PITR (recomendado em produção)

O dump lógico diário dá RPO de até 24 h. Para RPO de minutos, habilite **arquivamento contínuo de WAL** (incremental por natureza) com `pgBackRest` ou `wal-g`:

```conf
# postgresql.conf
wal_level = replica
archive_mode = on
archive_command = 'pgbackrest --stanza=messager archive-push %p'
```

`pgbackrest --stanza=messager --type=incr backup` (incrementais diários, full semanal) + `restore --type=time --target="2026-09-24 14:05:00+00"` para PITR. Continue mantendo o dump lógico:
ele é portátil entre versões e é o que o teste de restore valida.

## Teste de restauração

- **Automático**: `scripts/test-backup-restore.sh` (CI a cada mudança) — Postgres descartável, aplica as migrations reais, faz backup, restaura em base *scratch*, compara linhas
  (contagem + hash), confirma que o trigger append-only da auditoria sobreviveu e que backup adulterado/senha errada/restore sem confirmação são recusados; verifica a retenção.
- **Periódico em produção**: mensal, `./scripts/restore-postgres.sh <último backup>` (restaura numa base scratch, valida versão do Flyway, tenants, auditoria e hashes BCrypt, depois apaga).
  Registre data, arquivo, duração e resultado. Um backup nunca testado não conta.

## Regras

- **Nunca** versione segredos, dumps ou `.env`; `.gitignore` cobre `.env`, `backups/` e `*.log`. Nenhum segredo entra em imagem Docker (config só via ambiente/volumes).
- Chaves não aparecem em README/docs; use `openssl rand -base64 32` e o cofre de segredos.
- Acesso aos backups: mínimo necessário, auditado; quem lê o dump não deve ter as chaves e vice-versa.
- Direito de exclusão (LGPD): dados de um tenant removido continuam nos backups até o fim da retenção; documente isso no contrato.
