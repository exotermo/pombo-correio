package io.messager.core.api;

import io.messager.core.application.ApiProblem;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Uniform list conventions for /api/v1: {@code page} (0-based), {@code size} (default 25, max 100) and
 * {@code sort=field,asc|desc} against a per-endpoint allowlist. Bodies stay plain JSON arrays for
 * backward compatibility; totals travel in {@code X-Total-Count}, {@code X-Page} and {@code X-Page-Size}.
 */
public record Paging(int page, int size, String column, boolean ascending) {
    public static final int DEFAULT_SIZE = 25;
    public static final int MAX_SIZE = 100;

    /** @param sortable API field name to trusted SQL column; the request can only pick from these keys. */
    public static Paging of(Integer page, Integer size, String sort, Map<String, String> sortable, String defaultField, boolean defaultAscending) {
        int p = page == null ? 0 : page;
        int s = size == null ? DEFAULT_SIZE : size;
        if (p < 0 || s < 1) throw new ApiProblem(HttpStatus.BAD_REQUEST, "validation_error", "page must be >= 0 and size >= 1");
        String field = defaultField;
        boolean asc = defaultAscending;
        if (sort != null && !sort.isBlank()) {
            String[] parts = sort.split(",", 2);
            field = parts[0].trim();
            if (parts.length == 2) {
                String direction = parts[1].trim().toLowerCase();
                if (!direction.equals("asc") && !direction.equals("desc")) throw new ApiProblem(HttpStatus.BAD_REQUEST, "validation_error", "sort direction must be asc or desc");
                asc = direction.equals("asc");
            }
        }
        String column = sortable.get(field);
        if (column == null) throw new ApiProblem(HttpStatus.BAD_REQUEST, "validation_error", "unsupported sort field");
        return new Paging(p, Math.min(s, MAX_SIZE), column, asc);
    }

    public static Paging simple(Integer page, Integer size) {
        return of(page, size, null, Map.of("id", "id"), "id", true);
    }

    public <T> ResponseEntity<List<T>> respond(List<T> items, long total) {
        return ResponseEntity.ok()
            .header("X-Total-Count", Long.toString(total)).header("X-Page", Integer.toString(page)).header("X-Page-Size", Integer.toString(size))
            .body(items);
    }
}
