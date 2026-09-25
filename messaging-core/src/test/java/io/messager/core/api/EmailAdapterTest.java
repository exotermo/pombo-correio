package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import io.messager.core.application.ChannelCredentialRepository;
import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.infrastructure.email.EmailAdapter;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class EmailAdapterTest {
    @Test void connectsToImapAndSendsTextThroughSmtp() throws Exception {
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
            var adapter=new EmailAdapter(credentials,new ObjectMapper(),jdbc,true,"127.0.0.1");
            ChannelIdentityId id=ChannelIdentityId.newId();
            adapter.startPairing(id);
            assertEquals("bot@example.com",adapter.connectedExternalRef(id));
            assertNotNull(adapter.sendMessage(id,"bot@example.com","hello from test"));
            assertTrue(mail.waitForIncomingEmail(5000,1));
            assertEquals(1,mail.getReceivedMessages().length);
            var locked=new EmailAdapter(credentials,new ObjectMapper(),jdbc,false,"127.0.0.1");
            assertThrows(IllegalArgumentException.class,() -> locked.startPairing(id));
        } finally { mail.stop(); }
    }
}
