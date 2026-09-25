package io.messager.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Flyway migrations are append-only history. This test pins every released migration to its checksum, so editing an existing
 * file fails the build; a new migration must be added to CHECKSUMS.sha256 in the same change (and versions must stay contiguous).
 * To add one: create V<next>__name.sql, then run `sha256sum V<next>__name.sql >> CHECKSUMS.sha256` in that directory.
 */
class MigrationImmutabilityTest {
    private static final Path DIR = Path.of("src/main/resources/db/migration");
    private static final Pattern NAME = Pattern.compile("V(\\d+)__[a-z0-9_]+\\.sql");

    private static Map<String, String> recorded() throws IOException {
        Map<String, String> map = new TreeMap<>();
        for (String line : Files.readAllLines(DIR.resolve("CHECKSUMS.sha256"))) {
            if (line.isBlank()) continue;
            String[] parts = line.trim().split("\\s+");
            map.put(parts[1], parts[0]);
        }
        return map;
    }

    private static String sha256(Path file) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }

    @Test
    void existingMigrationsAreNeverEdited() throws Exception {
        Map<String, String> recorded = recorded();
        assertFalse(recorded.isEmpty());
        for (var entry : recorded.entrySet()) {
            Path file = DIR.resolve(entry.getKey());
            assertTrue(Files.exists(file), "released migration was deleted or renamed: " + entry.getKey());
            assertEquals(entry.getValue(), sha256(file), "released migration was modified: " + entry.getKey() + " — add a NEW migration instead");
        }
    }

    @Test
    void everyMigrationIsRegisteredAndVersionsAreContiguous() throws Exception {
        Map<String, String> recorded = recorded();
        List<String> files;
        try (Stream<Path> stream = Files.list(DIR)) { files = stream.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".sql")).sorted().toList(); }
        int highest = 0;
        boolean[] seen = new boolean[1000];
        for (String name : files) {
            var matcher = NAME.matcher(name);
            assertTrue(matcher.matches(), "migration name must match V<n>__snake_case.sql: " + name);
            int version = Integer.parseInt(matcher.group(1));
            assertFalse(seen[version], "duplicate migration version " + version);
            seen[version] = true;
            highest = Math.max(highest, version);
            assertTrue(recorded.containsKey(name), name + " is not in CHECKSUMS.sha256 (run: sha256sum " + name + " >> CHECKSUMS.sha256)");
        }
        for (int v = 1; v <= highest; v++) assertTrue(seen[v], "missing migration version V" + v);
        assertEquals(files.size(), recorded.size(), "CHECKSUMS.sha256 lists a migration that does not exist");
    }
}
