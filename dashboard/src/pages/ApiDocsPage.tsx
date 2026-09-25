import { useMemo, useState } from "react";
import { BASE_URL, fetchOpenApi } from "../api/client";
import { oauthCurlExample, WEBHOOK_VERIFY_SNIPPET } from "../lib/oauth";
import { CopyButton } from "../ui/CopyButton";
import { EmptyState, ErrorBanner, PageHeader, Skeleton } from "../ui/Feedback";
import { useResource } from "../ui/useResource";

const METHOD_ORDER = ["get", "post", "put", "patch", "delete"];

export function ApiDocsPage() {
  const doc = useResource(fetchOpenApi, []);
  const [filter, setFilter] = useState("");
  const operations = useMemo(() => {
    const rows: { method: string; path: string; summary: string }[] = [];
    for (const [path, item] of Object.entries(doc.data?.paths ?? {})) {
      if (!path.startsWith("/api/v1/") && path !== "/oauth/token") continue;
      for (const method of METHOD_ORDER) if (item[method]) rows.push({ method: method.toUpperCase(), path, summary: item[method].summary ?? "" });
    }
    const needle = filter.trim().toLowerCase();
    return rows.filter((row) => !needle || `${row.method} ${row.path} ${row.summary}`.toLowerCase().includes(needle));
  }, [doc.data, filter]);
  const example = oauthCurlExample(BASE_URL, "SEU_CLIENT_ID");
  const messageExample = `curl -s -X POST ${BASE_URL}/api/v1/messages \\
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \\
  -H "Idempotency-Key: $(uuidgen)" \\
  -d '{"channelIdentityId":"<uuid do canal>","to":"5511999999999","text":"Olá!"}'`;

  return <div>
    <PageHeader title="Documentação da API" description="Referência rápida da API pública /api/v1 (gerada do contrato OpenAPI em produção)."
      actions={<><a className="button-link" href={`${BASE_URL}/swagger-ui.html`} target="_blank" rel="noreferrer noopener">Abrir Swagger UI ↗</a><a className="button-link" href={`${BASE_URL}/v3/api-docs`} target="_blank" rel="noreferrer noopener">OpenAPI JSON ↗</a></>} />
    <section className="card wide" aria-labelledby="docs-start"><h3 id="docs-start">Começando</h3>
      <ol><li>Crie uma integração em <a href="/integrations">Integrações</a> e guarde o <code>client_secret</code> (mostrado uma única vez).</li>
        <li>Troque as credenciais por um token de 15 minutos (<code>client_credentials</code>).</li>
        <li>Chame a API com <code>Authorization: Bearer</code>. Envie <code>Idempotency-Key</code> ao enviar mensagens e, se quiser, seu próprio <code>X-Request-Id</code> (UUID).</li></ol>
      <div className="code-head"><strong>Obter token</strong><CopyButton text={example} /></div><pre className="code-block"><code>{example}</code></pre>
      <div className="code-head"><strong>Enviar mensagem</strong><CopyButton text={messageExample} /></div><pre className="code-block"><code>{messageExample}</code></pre>
      <div className="code-head"><strong>Validar assinatura de webhook (TypeScript)</strong><CopyButton text={WEBHOOK_VERIFY_SNIPPET} /></div><pre className="code-block"><code>{WEBHOOK_VERIFY_SNIPPET}</code></pre>
      <h4>Convenções</h4>
      <ul><li>Erros: sempre <code>{`{"code","message"}`}</code>; o cabeçalho <code>X-Request-Id</code> vem em toda resposta.</li>
        <li>Listas: <code>page</code> (0-based), <code>size</code> (máx. 100), <code>sort=campo,asc|desc</code>; total em <code>X-Total-Count</code>.</li>
        <li>Limites: <code>429</code> com <code>Retry-After</code> (máx. 30 s). Faça retry com backoff.</li>
        <li>Versionamento: prefixo <code>/api/v1</code>; mudanças incompatíveis só em <code>/api/v2</code>.</li></ul></section>
    <section aria-labelledby="docs-endpoints"><h3 id="docs-endpoints">Endpoints</h3>
      <label className="search-field">Filtrar endpoints<input type="search" value={filter} placeholder="ex.: callbacks, POST, rotate" onChange={(event) => setFilter(event.target.value)} /></label>
      <ErrorBanner message={doc.error} onRetry={doc.reload} />
      {doc.loading && !doc.data ? <Skeleton label="Carregando contrato" /> : operations.length === 0 ? <EmptyState title="Nenhum endpoint corresponde ao filtro" /> :
        <div className="table-wrap"><table><caption className="sr-only">Endpoints da API</caption><thead><tr><th scope="col">Método</th><th scope="col">Caminho</th><th scope="col">Descrição</th></tr></thead>
          <tbody>{operations.map((row) => <tr key={`${row.method} ${row.path}`}><td><span className={`method method-${row.method.toLowerCase()}`}>{row.method}</span></td><td className="mono">{row.path}</td><td>{row.summary}</td></tr>)}</tbody></table></div>}
    </section>
  </div>;
}
