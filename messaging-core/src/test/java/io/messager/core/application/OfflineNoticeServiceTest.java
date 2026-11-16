package io.messager.core.application;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.messager.core.domain.*;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OfflineNoticeServiceTest {
    private final OfflineReplyRepository texts = mock(OfflineReplyRepository.class);
    private final SendMessageUseCase send = mock(SendMessageUseCase.class);
    private final OfflineNoticeService service = new OfflineNoticeService(texts, send, new ObjectMapper());
    private final TenantId tenant = TenantId.newId();
    private final UUID integration = UUID.randomUUID();
    private final UUID channel = UUID.randomUUID();
    private final CallbackSubscription sub = CallbackSubscription.create(tenant, "http://siscon/menu", "s", integration, "menu", 2);
    private final CallbackDelivery delivery = CallbackDelivery.pending(sub.id(), "MESSAGE_RECEIVED",
        "{\"channel\":{\"id\":\"" + channel + "\",\"type\":\"WHATSAPP\"},\"contact\":{\"externalId\":\"554188601100\"}}");

    @Test
    void primeiraFalhaAvisaUmaVezPorJanela() {
        when(texts.find(integration)).thenReturn(Optional.of(new OfflineReplyRepository.Texts("⚠️ reiniciando", "⚠️ desisti")));
        when(texts.claimNotice(integration, "554188601100", OfflineNoticeService.WINDOW)).thenReturn(true, false);
        service.notify(sub, delivery, OfflineNoticeService.Kind.FIRST_FAILURE);
        service.notify(sub, delivery, OfflineNoticeService.Kind.FIRST_FAILURE);
        verify(send, times(1)).sendIdempotent(eq(tenant), eq(new ChannelIdentityId(channel)), eq("554188601100"), eq("⚠️ reiniciando"),
            startsWith("offline-notice:"), eq(false));
    }

    @Test
    void desistiuAvisaSemJanela() {
        when(texts.find(integration)).thenReturn(Optional.of(new OfflineReplyRepository.Texts(null, "⚠️ desisti")));
        service.notify(sub, delivery, OfflineNoticeService.Kind.GAVE_UP);
        verify(send).sendIdempotent(any(), any(), eq("554188601100"), eq("⚠️ desisti"), endsWith(":gave_up"), eq(false));
        verify(texts, never()).claimNotice(any(), any(), any());
    }

    @Test
    void semTextoOuOutroEventoNaoFazNada() {
        when(texts.find(integration)).thenReturn(Optional.of(new OfflineReplyRepository.Texts(null, null)));
        service.notify(sub, delivery, OfflineNoticeService.Kind.FIRST_FAILURE);
        service.notify(sub, CallbackDelivery.pending(sub.id(), "WEBHOOK_TEST", "{}"), OfflineNoticeService.Kind.GAVE_UP);
        verifyNoInteractions(send);
    }

    @Test
    void falhaNoEnvioNaoPropaga() {
        when(texts.find(integration)).thenReturn(Optional.of(new OfflineReplyRepository.Texts("x", "y")));
        when(texts.claimNotice(any(), any(), any())).thenReturn(true);
        when(send.sendIdempotent(any(), any(), any(), any(), any(), anyBoolean())).thenThrow(new RuntimeException("canal fora"));
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> service.notify(sub, delivery, OfflineNoticeService.Kind.FIRST_FAILURE));
    }

    @Test
    void replyDoConsumidorVaiSoParaQuemMandou() {
        service.reply(sub, delivery, "{\"status\":\"aceito\",\"reply\":\"⏳ Aguarde\"}");
        verify(send).sendIdempotent(eq(tenant), eq(new ChannelIdentityId(channel)), eq("554188601100"), eq("⏳ Aguarde"),
            eq("callback-reply:" + delivery.id().value()), eq(false));
    }

    @Test
    void semReplyOuCorpoEstranhoNaoFazNada() {
        service.reply(sub, delivery, "{\"status\":\"aceito\"}");
        service.reply(sub, delivery, "não é json");
        service.reply(sub, delivery, null);
        service.reply(sub, CallbackDelivery.pending(sub.id(), "WEBHOOK_TEST", "{}"), "{\"reply\":\"x\"}");
        verifyNoInteractions(send);
    }

    @Test
    void replyLongoECortado() {
        service.reply(sub, delivery, "{\"reply\":\"" + "a".repeat(5000) + "\"}");
        verify(send).sendIdempotent(any(), any(), any(), argThat(t -> t.length() == OfflineNoticeService.MAX_REPLY), any(), anyBoolean());
    }
}
