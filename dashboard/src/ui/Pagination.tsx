import { pageCount } from "../lib/query";

export function Pagination({ page, size, total, onPage, loading = false }: { page: number; size: number; total: number; onPage: (page: number) => void; loading?: boolean }) {
  const pages = pageCount(total, size);
  return <nav className="pagination" aria-label="Paginação">
    <button onClick={() => onPage(page - 1)} disabled={loading || page <= 0}>← Anterior</button>
    <span aria-live="polite">Página {page + 1} de {pages} · {total} {total === 1 ? "item" : "itens"}</span>
    <button onClick={() => onPage(page + 1)} disabled={loading || page + 1 >= pages}>Próxima →</button>
  </nav>;
}
