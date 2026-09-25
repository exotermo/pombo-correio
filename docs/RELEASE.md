# Release, versionamento e rollback

## Versionamento

[SemVer](https://semver.org/lang/pt-BR/) (`MAJOR.MINOR.PATCH`) por repositório, tags `vX.Y.Z`. Mudança incompatível de API → nova `/api/vN` + MAJOR (ver `API_VERSIONING.md`).
Migrations: sempre novas (`V<n+1>__…sql`), append-only, verificadas em CI (`MigrationImmutabilityTest` + `scripts/validate-migrations.sh`). Registre cada release no `CHANGELOG.md`.

## Pipeline

`.github/workflows/ci.yml`: testes Java + Testcontainers (Postgres/Redis reais) → migrations → sidecar → CodeQL + gitleaks → Trivy (deps/imagens) → build das imagens
(não-root, HEALTHCHECK, base por digest) → SBOM CycloneDX → **smoke test do compose** → drill de upgrade (opcional: variável `PREVIOUS_CORE_IMAGE`) → drill de backup/restore → (tag `v*`) publica imagens `ghcr.io/<org>/messager-*:vX.Y.Z` e `:sha-<12>`, com SBOMs anexados.
O dashboard tem pipeline próprio (lint, testes, build, headers do nginx, Trivy, SBOM).

Local: `mvn -f messaging-core verify` · `./scripts/smoke-test.sh` · `./scripts/test-backup-restore.sh` · `OLD_IMAGE=<imagem da release anterior> ./scripts/test-upgrade.sh` (sobe o banco da versão anterior com dados legados e o atualiza in-place) · `mvn -f messaging-core -Psbom -DskipTests package` (SBOM em `target/classes/META-INF/sbom/application.cdx.json`).

## Publicar

1. Atualize `CHANGELOG.md` (seção da versão) e a versão do `pom.xml`/`package.json` se aplicável.
2. `git tag vX.Y.Z && git push --tags` → o CI valida e publica.
3. Em produção: fixe a imagem por **tag ou digest** (nunca `latest`), `docker compose pull && docker compose up -d`. O Flyway migra na subida do core.

## Rollback

| Situação | Ação |
| --- | --- |
| Release ruim, **sem** migration nova | Voltar a tag anterior (`IMAGE_TAG=vX.Y.(Z-1)`), `docker compose up -d`. |
| Release ruim **com** migration nova | As migrations são **aditivas** (colunas/tabelas novas; nada é apagado), então o código antigo continua funcionando sobre o schema novo — voltar a imagem basta. Exceção V12 (webhooks): o código antigo não lê `secret_encrypted`; se já existirem webhooks criados **com chave AES**, restaure-os (`rotate-secret`) ou volte só depois de restaurar o backup pré-release. V13 troca o índice único de idempotência para por-tenant (compatível). |
| Dados corrompidos pela release | Restaurar o backup pré-release (`DISASTER_RECOVERY.md`, cenário A/B) — **faça um backup manual antes de cada release** (`./scripts/backup-postgres.sh`). |
| Segurança (segredo vazado) | Não é rollback: rotacione (DR, cenário D). |

Regra de ouro: **backup imediatamente antes do deploy** e migrations **expand → migrate → contract** (remoções só numa release posterior, depois que nenhuma versão antiga roda).
