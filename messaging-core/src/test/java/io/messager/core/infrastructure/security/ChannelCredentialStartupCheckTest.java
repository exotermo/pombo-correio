package io.messager.core.infrastructure.security;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.sql.ResultSet;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;

class ChannelCredentialStartupCheckTest {
    @Test void allowsWhatsAppOnlyWithoutAKey() {
        JdbcTemplate jdbc=mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(),eq(Boolean.class))).thenReturn(false);
        assertDoesNotThrow(() -> new ChannelCredentialStartupCheck(jdbc,new ChannelCredentialCipher("")).run(null));
        verify(jdbc,never()).query(anyString(),any(RowCallbackHandler.class));
    }

    @Test void refusesExistingCredentialsWithoutAKey() {
        JdbcTemplate jdbc=mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(),eq(Boolean.class))).thenReturn(true);
        IllegalStateException error=assertThrows(IllegalStateException.class,
            () -> new ChannelCredentialStartupCheck(jdbc,new ChannelCredentialCipher("")).run(null));
        assertTrue(error.getMessage().contains("MESSAGING_CHANNEL_CREDENTIAL_KEY"));
    }

    @Test void verifiesEveryStoredCredentialWithoutDisclosingIt() throws Exception {
        String first=Base64.getEncoder().encodeToString(new byte[32]);
        byte[] otherBytes=new byte[32]; otherBytes[0]=1;
        String second=Base64.getEncoder().encodeToString(otherBytes);
        byte[] encrypted=new ChannelCredentialCipher(first).encrypt("private-provider-token");
        JdbcTemplate jdbc=mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(),eq(Boolean.class))).thenReturn(true);
        ResultSet row=mock(ResultSet.class);
        when(row.getBytes(1)).thenReturn(encrypted);
        doAnswer(invocation -> {
            RowCallbackHandler handler=invocation.getArgument(1);
            handler.processRow(row);
            return null;
        }).when(jdbc).query(anyString(),any(RowCallbackHandler.class));

        assertDoesNotThrow(() -> new ChannelCredentialStartupCheck(jdbc,new ChannelCredentialCipher(first)).run(null));
        IllegalStateException error=assertThrows(IllegalStateException.class,
            () -> new ChannelCredentialStartupCheck(jdbc,new ChannelCredentialCipher(second)).run(null));
        assertFalse(error.getMessage().contains("private-provider-token"));
        assertFalse(error.getMessage().contains(first));
        assertFalse(error.getMessage().contains(second));
    }
}
