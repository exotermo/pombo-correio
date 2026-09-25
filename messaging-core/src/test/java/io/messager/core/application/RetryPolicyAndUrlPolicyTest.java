package io.messager.core.application;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class RetryPolicyAndUrlPolicyTest {
    @Test void backoffGrowsExponentiallyAndIsCapped() {
        var policy = new RetryPolicy(Duration.ofSeconds(30), 4, Duration.ofHours(1), 0, 6, 10);
        assertEquals(Duration.ofSeconds(30), policy.delayAfter(1));
        assertEquals(Duration.ofSeconds(120), policy.delayAfter(2));
        assertEquals(Duration.ofSeconds(480), policy.delayAfter(3));
        assertEquals(Duration.ofHours(1), policy.delayAfter(10), "capped");
    }

    @Test void jitterStaysWithinBounds() {
        var policy = new RetryPolicy(Duration.ofSeconds(100), 2, Duration.ofHours(1), 0.2, 6, 10);
        for (int i = 0; i < 200; i++) {
            long ms = policy.delayAfter(1).toMillis();
            assertTrue(ms >= 80_000 && ms <= 120_000, "got " + ms);
        }
    }

    @Test void urlPolicyRejectsUnsafeTargets() {
        var policy = new WebhookUrlPolicy(false);
        assertEquals("http://127.0.0.1:8080/hook", policy.validate("http://127.0.0.1:8080/hook"));
        assertEquals("https://example.com/h", policy.validate(" https://example.com/h "));
        for (String bad : new String[] {"ftp://example.com", "file:///etc/passwd", "http://user:pw@example.com/", "http://169.254.169.254/latest/meta-data", "http://0.0.0.0/", "not a url", "", "https://example.com/#frag", "http:///path"}) {
            var thrown = assertThrows(ApiProblem.class, () -> policy.validate(bad), bad);
            assertEquals("invalid_callback_url", thrown.code());
        }
        assertThrows(ApiProblem.class, () -> new WebhookUrlPolicy(true).validate("http://example.com/"));
    }

    @Test void privateNetworksCanBeBlockedWithAnAllowlistForInternalReceivers() {
        var strict = new WebhookUrlPolicy(false, true, java.util.Set.of("localhost"));
        for (String bad : new String[] {"http://127.0.0.1/hook", "http://10.1.2.3/hook", "http://192.168.0.5/hook", "http://172.16.9.9/hook", "http://100.64.1.1/hook", "http://[::1]/hook", "http://[fd00::1]/hook"}) {
            assertEquals("invalid_callback_url", assertThrows(ApiProblem.class, () -> strict.validate(bad), bad).code());
        }
        assertDoesNotThrow(() -> strict.validate("http://localhost:8080/hook"), "allowlisted internal host stays reachable");
        assertDoesNotThrow(() -> new WebhookUrlPolicy(false, false, java.util.Set.of()).validate("http://10.1.2.3/hook"), "default keeps private networks for Docker deployments");
    }
}
