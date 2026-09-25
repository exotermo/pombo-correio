package io.messager.core.infrastructure.web;

import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class RequestIdFilterTest {
    @Test void keepsValidUuidLowercased() {
        String id = "0F8FAD5B-D9CB-469F-A165-70867728950E";
        assertEquals(id.toLowerCase(), RequestIdFilter.resolve(id));
    }
    @Test void replacesInvalidValues() {
        for (String bad : new String[] {null, "", "abc", "x".repeat(5000), "0f8fad5b-d9cb-469f-a165-70867728950e\n", "0f8fad5b-d9cb-469f-a165-70867728950e\u0000", "<script>"}) {
            String out = RequestIdFilter.resolve(bad);
            assertNotEquals(bad, out);
            assertDoesNotThrow(() -> UUID.fromString(out));
        }
    }
}
