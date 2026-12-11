package io.messager.core;

import io.messager.core.application.*;
import java.net.InetAddress;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.password.PasswordEncoder;

@Configuration
public class CoreConfiguration {
    @Bean
    RegisterTenantUseCase registerTenantUseCase(TenantRepository tenants, PasswordEncoder passwordEncoder) {
        return new RegisterTenantUseCase(tenants, passwordEncoder);
    }

    @Bean
    IssueTokenUseCase issueTokenUseCase(TenantRepository tenants, PasswordEncoder passwordEncoder, AccessTokenIssuer tokenIssuer, IntegrationRepository integrations,
                                         AuditEventRepository audit, OperationalEvents events) {
        return new IssueTokenUseCase(tenants, passwordEncoder, tokenIssuer, integrations, audit, events);
    }

    @Bean
    ChannelAdapterRegistry channelAdapterRegistry(List<ChannelAdapter> adapters) {
        return new ChannelAdapterRegistry(adapters);
    }

    @Bean
    RegisterChannelUseCase registerChannelUseCase(ChannelIdentityRepository channels, ChannelAdapterRegistry adapters, ChannelCredentialRepository credentials, com.fasterxml.jackson.databind.ObjectMapper json) {
        return new RegisterChannelUseCase(channels, adapters, credentials, json);
    }

    @Bean
    CancelChannelUseCase cancelChannelUseCase(ChannelIdentityRepository channels, AuditEventRepository audit) {
        return new CancelChannelUseCase(channels, audit);
    }

    @Bean
    RepairChannelUseCase repairChannelUseCase(ChannelIdentityRepository channels, ChannelAdapterRegistry adapters, AuditEventRepository audit) {
        return new RepairChannelUseCase(channels, adapters, audit);
    }

    @Bean
    IntegrationUseCase integrationUseCase(IntegrationRepository integrations, org.springframework.security.crypto.password.PasswordEncoder passwords, AuditEventRepository audit, OperationalEvents events) {
        return new IntegrationUseCase(integrations, passwords, audit, events);
    }

    @Bean
    io.messager.core.application.ManageSentMessageUseCase manageSentMessageUseCase(OutboundMessageRepository messages, ConversationRepository conversations,
                                                                                   ContactRepository contacts, ChannelIdentityRepository channels,
                                                                                   io.messager.core.application.ChannelAdapterRegistry adapters) {
        return new io.messager.core.application.ManageSentMessageUseCase(messages, conversations, contacts, channels, adapters, java.time.Clock.systemUTC());
    }

    @Bean
    ReceiveInboundMessageUseCase receiveInboundMessageUseCase(ChannelIdentityRepository channels, ContactRepository contacts,
                                                                ConversationRepository conversations, InboundMessageRepository inboundMessages,
                                                                CallbackEventPublisher callbackEvents, ContactScopeRepository scopes, OperationalEvents events,
                                                                io.messager.core.application.InboundAttachmentRepository inboundAttachments) {
        return new ReceiveInboundMessageUseCase(channels, contacts, conversations, inboundMessages, callbackEvents, scopes).withEvents(events).withAttachments(inboundAttachments);
    }

    @Bean
    String workerId() {
        try {
            return InetAddress.getLocalHost().getHostName() + "-" + UUID.randomUUID();
        } catch (Exception exception) {
            return "messaging-core-" + UUID.randomUUID();
        }
    }

    @Bean
    SendMessageUseCase sendMessageUseCase(ChannelIdentityRepository channels, ContactRepository contacts,
                                           ConversationRepository conversations, OutboundMessageRepository outboundMessages,
                                           OutboundJobRepository outboundJobs,
                                           @Value("${messaging.rate-limit.outbound-per-minute}") int outboundPerMinuteLimit,
                                           @Value("${messaging.sms.outbound-per-hour:100}") int smsOutboundPerHourLimit, OperationalEvents events,
                                           RateLimiter rateLimiter, @Value("${messaging.rate-limit.channel-per-minute:120}") int channelPerMinute,
                                           OutboundRichContentRepository richContent) {
        return new SendMessageUseCase(channels, contacts, conversations, outboundMessages, outboundJobs, outboundPerMinuteLimit,smsOutboundPerHourLimit, events)
            .withChannelLimit(rateLimiter, channelPerMinute).withRichContent(richContent);
    }

    @Bean
    ProcessOutboundJobUseCase processOutboundJobUseCase(OutboundJobRepository jobs, OutboundMessageRepository messages,
                                                          ConversationRepository conversations, ContactRepository contacts,
                                                          ChannelIdentityRepository channels, ChannelAdapterRegistry adapters, String workerId, OperationalEvents events,
                                                          OutboundRichContentRepository richContent) {
        return new ProcessOutboundJobUseCase(jobs, messages, conversations, contacts, channels, adapters, workerId).withEvents(events)
            .withRichContent(richContent);
    }

    @Bean
    RetryPolicy retryPolicy(@Value("${messaging.webhooks.retry-base-seconds:30}") long baseSeconds,
                            @Value("${messaging.webhooks.retry-factor:4}") int factor,
                            @Value("${messaging.webhooks.retry-cap-seconds:21600}") long capSeconds,
                            @Value("${messaging.webhooks.max-attempts:6}") int maxAttempts,
                            @Value("${messaging.webhooks.pause-after-failures:10}") int pauseAfter) {
        return new RetryPolicy(java.time.Duration.ofSeconds(baseSeconds), factor, java.time.Duration.ofSeconds(capSeconds), 0.2, maxAttempts, pauseAfter);
    }

    @Bean
    WebhookUrlPolicy webhookUrlPolicy(@Value("${messaging.webhooks.require-https:false}") boolean requireHttps,
                                      @Value("${messaging.webhooks.block-private-networks:false}") boolean blockPrivateNetworks,
                                      @Value("${messaging.webhooks.allowed-hosts:}") List<String> allowedHosts) {
        return new WebhookUrlPolicy(requireHttps, blockPrivateNetworks, java.util.Set.copyOf(allowedHosts));
    }

    @Bean
    CallbackUseCase callbackUseCase(CallbackSubscriptionRepository subscriptions, CallbackDeliveryRepository deliveries, IntegrationRepository integrations,
                                    AuditEventRepository audit, WebhookUrlPolicy urlPolicy, RetryPolicy retryPolicy, com.fasterxml.jackson.databind.ObjectMapper json) {
        return new CallbackUseCase(subscriptions, deliveries, integrations, audit, urlPolicy, retryPolicy, json);
    }

    @Bean
    DeliverCallbackUseCase deliverCallbackUseCase(CallbackDeliveryRepository deliveries, CallbackSubscriptionRepository subscriptions, IntegrationRepository integrations,
                                                   CallbackHttpSender sender, AuditEventRepository audit, OperationalEvents events, RetryPolicy retryPolicy, String workerId,
                                                   io.messager.core.application.OfflineReplyRepository offlineTexts, SendMessageUseCase sendMessage,
                                                   com.fasterxml.jackson.databind.ObjectMapper mapper) {
        return new DeliverCallbackUseCase(deliveries, subscriptions, integrations, sender, audit, events, retryPolicy, workerId)
            .withOfflineNotices(new io.messager.core.application.OfflineNoticeService(offlineTexts, sendMessage, mapper));
    }
}
