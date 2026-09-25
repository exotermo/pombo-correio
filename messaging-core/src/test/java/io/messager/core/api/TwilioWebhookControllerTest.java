package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.messager.core.application.ChannelIdentityRepository;
import io.messager.core.application.ReceiveInboundMessageUseCase;
import io.messager.core.domain.ChannelIdentity;
import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.domain.ChannelType;
import io.messager.core.domain.TenantId;
import io.messager.core.infrastructure.sms.TwilioSmsAdapter;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.server.ResponseStatusException;

class TwilioWebhookControllerTest {
    @Test void rejectsUnsignedRequestAndAcceptsOnlyCorrectChannelSignature() throws Exception {
        String sid="AC"+"a".repeat(32),secret="b".repeat(32),from="+15557654321";
        ChannelIdentity channel=ChannelIdentity.pendingPairing(TenantId.newId(),ChannelType.SMS).connected(from);
        ChannelIdentityId id=channel.id();
        String url="https://sms.example.com/webhooks/twilio/"+id.value();
        var adapter=mock(TwilioSmsAdapter.class);
        when(adapter.config(id)).thenReturn(new TwilioSmsAdapter.Config(sid,secret,from));
        when(adapter.webhookUrl(id)).thenReturn(url);
        var channels=mock(ChannelIdentityRepository.class);
        when(channels.findById(id)).thenReturn(Optional.of(channel));
        var inbound=mock(ReceiveInboundMessageUseCase.class);
        var controller=new TwilioWebhookController(adapter,channels,inbound);
        var form=new LinkedMultiValueMap<String,String>();
        form.add("AccountSid",sid); form.add("To",from); form.add("From","+15551234567");
        form.add("MessageSid","SM"+"1".repeat(32)); form.add("Body","hello");
        assertThrows(ResponseStatusException.class,() -> controller.receive(id.value(),"bad",form));
        TreeMap<String,String> sorted=new TreeMap<>(); form.forEach((key,values) -> sorted.put(key,values.getFirst()));
        StringBuilder payload=new StringBuilder(url);
        sorted.forEach((key,value) -> payload.append(key).append(value));
        Mac mac=Mac.getInstance("HmacSHA1"); mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8),"HmacSHA1"));
        String signature=Base64.getEncoder().encodeToString(mac.doFinal(payload.toString().getBytes(StandardCharsets.UTF_8)));
        assertEquals("<Response/>",controller.receive(id.value(),signature,form));
        verify(inbound).receive(id,"SM"+"1".repeat(32),"+15551234567","hello");
    }
}
