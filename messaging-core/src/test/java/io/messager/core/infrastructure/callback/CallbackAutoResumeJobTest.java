package io.messager.core.infrastructure.callback;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.messager.core.application.AuditEventRepository;
import io.messager.core.application.CallbackHttpSender;
import io.messager.core.application.CallbackSubscriptionRepository;
import io.messager.core.domain.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class CallbackAutoResumeJobTest {
    private final CallbackSubscriptionRepository subs = mock(CallbackSubscriptionRepository.class);
    private final CallbackHttpSender sender = mock(CallbackHttpSender.class);
    private final AuditEventRepository audit = mock(AuditEventRepository.class);
    private final CallbackAutoResumeJob job = new CallbackAutoResumeJob(subs, sender, audit, new ObjectMapper());
    private final CallbackSubscription pausada = CallbackSubscription.create(TenantId.newId(), "http://siscon/menu", "s", null, "menu", 2);

    @Test
    void voltouRespondendoRetoma() {
        when(subs.findPausedWithReason("AUTO_CONSECUTIVE_FAILURES")).thenReturn(List.of(pausada));
        when(sender.send(any())).thenReturn(new CallbackHttpSender.Result(200, 12));
        job.probe();
        verify(subs).resume(pausada.tenantId(), pausada.id());
        verify(sender).send(argThat(r -> r.eventType().equals("WEBHOOK_TEST") && r.url().equals("http://siscon/menu")));
    }

    @Test
    void aindaForaContinuaPausada() {
        when(subs.findPausedWithReason("AUTO_CONSECUTIVE_FAILURES")).thenReturn(List.of(pausada));
        when(sender.send(any())).thenThrow(new CallbackHttpSender.SendFailedException("down", CallbackHttpSender.Outcome.NETWORK_ERROR, null, 5));
        job.probe();
        verify(subs, never()).resume(any(), any());
    }
}
