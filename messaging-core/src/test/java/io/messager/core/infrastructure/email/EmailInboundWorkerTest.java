package io.messager.core.infrastructure.email;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.GreenMailUtil;
import com.icegreen.greenmail.util.ServerSetup;
import io.messager.core.application.ChannelCredentialRepository;
import io.messager.core.application.ChannelIdentityRepository;
import io.messager.core.application.ReceiveInboundMessageUseCase;
import io.messager.core.domain.ChannelIdentity;
import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.domain.ChannelType;
import io.messager.core.domain.TenantId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class EmailInboundWorkerTest {
    @Test void pollsPlainTextFromImapForAuditWithoutTriggeringAutomation() throws Exception {
        GreenMail mail=new GreenMail(new ServerSetup[]{new ServerSetup(0,"127.0.0.1","smtp"),
            new ServerSetup(0,"127.0.0.1","imap")});
        mail.start();
        try {
            mail.setUser("bot@example.com","bot","secret");
            String settings=new ObjectMapper().writeValueAsString(Map.ofEntries(
                Map.entry("address","bot@example.com"),Map.entry("smtpHost","127.0.0.1"),
                Map.entry("smtpPort",Integer.toString(mail.getSmtp().getPort())),
                Map.entry("smtpUser","bot"),Map.entry("smtpPassword","secret"),Map.entry("smtpSecurity","NONE"),
                Map.entry("imapHost","127.0.0.1"),Map.entry("imapPort",Integer.toString(mail.getImap().getPort())),
                Map.entry("imapUser","bot"),Map.entry("imapPassword","secret"),Map.entry("imapSecurity","NONE")));
            ChannelCredentialRepository credentials=new ChannelCredentialRepository() {
                public void save(ChannelIdentityId id,String value) { }
                public Optional<String> find(ChannelIdentityId id) { return Optional.of(settings); }
            };
            JdbcTemplate jdbc=mock(JdbcTemplate.class);
            AtomicLong lastUid=new AtomicLong();
            when(jdbc.query(anyString(),org.mockito.ArgumentMatchers.<RowMapper<Long>>any(),any(),any()))
                .thenAnswer(invocation -> List.of(lastUid.get()));
            when(jdbc.update(startsWith("INSERT INTO messaging_core.email_poll_offsets"),any(),any(),any()))
                .thenAnswer(invocation -> { lastUid.set(invocation.getArgument(3)); return 1; });
            EmailAdapter adapter=new EmailAdapter(credentials,new ObjectMapper(),jdbc,true,"127.0.0.1");
            ChannelIdentity channel=ChannelIdentity.pendingPairing(TenantId.newId(),ChannelType.EMAIL).connected("bot@example.com");
            ChannelIdentityRepository channels=mock(ChannelIdentityRepository.class);
            when(channels.findByChannelType(ChannelType.EMAIL)).thenReturn(List.of(channel));
            ReceiveInboundMessageUseCase inbound=mock(ReceiveInboundMessageUseCase.class);
            var worker=new EmailInboundWorker(channels,adapter,inbound,jdbc);

            GreenMailUtil.sendTextEmail("bot@example.com","alice@example.com","subject","hello from email",
                new ServerSetup(mail.getSmtp().getPort(),"127.0.0.1","smtp"));
            assertTrue(mail.waitForIncomingEmail(5000,1));
            worker.poll();
            worker.poll();

            verify(inbound,times(1)).receive(eq(channel.id()),anyString(),eq("alice@example.com"),eq("hello from email"),eq(false));
            verify(jdbc).update(startsWith("INSERT INTO messaging_core.email_poll_offsets"),
                eq(channel.id().value()),anyLong(),anyLong());
        } finally { mail.stop(); }
    }
}
