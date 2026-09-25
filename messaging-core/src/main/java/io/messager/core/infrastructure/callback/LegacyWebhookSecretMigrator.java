package io.messager.core.infrastructure.callback;

import io.messager.core.application.CallbackSubscriptionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** On startup, moves any legacy plaintext webhook secret into AES-GCM storage once the credential key is available. */
@Component
class LegacyWebhookSecretMigrator implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(LegacyWebhookSecretMigrator.class);
    private final CallbackSubscriptionRepository subscriptions;

    LegacyWebhookSecretMigrator(CallbackSubscriptionRepository subscriptions) { this.subscriptions = subscriptions; }

    @Override
    public void run(ApplicationArguments args) {
        int migrated = subscriptions.encryptLegacySecrets();
        if (migrated > 0) log.info("encrypted {} legacy webhook secret(s) at rest", migrated);
        long remaining = subscriptions.countPlaintextSecrets();
        if (remaining > 0) log.warn("{} webhook secret(s) are stored in plaintext: set MESSAGING_CHANNEL_CREDENTIAL_KEY to encrypt them", remaining);
    }
}
