package io.messager.core.infrastructure.callback;

import io.messager.core.infrastructure.security.ChannelCredentialCipher;
import java.net.URI;
import java.net.http.HttpRequest;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CallbackAccessStoreTest {
    @Test void requiresKeyAndHttpsAndEncryptsBothValues() {
        var db=mock(JdbcTemplate.class);
        var withoutKey=new CallbackAccessStore(db,new ChannelCredentialCipher(""));
        assertThrows(IllegalStateException.class,()->withoutKey.put(UUID.randomUUID(),"https://example.com/hook","id","secret"));
        var cipher=new ChannelCredentialCipher(Base64.getEncoder().encodeToString(new byte[32]));
        var store=new CallbackAccessStore(db,cipher);
        assertThrows(IllegalArgumentException.class,()->store.put(UUID.randomUUID(),"http://example.com/hook","id","secret"));
        var id=UUID.randomUUID();
        store.put(id,"https://example.com/hook","client-id","client-secret");
        var bytes=org.mockito.ArgumentCaptor.forClass(byte[].class);
        verify(db).update(anyString(),eq(id),eq("https://example.com/hook"),bytes.capture(),bytes.capture());
        assertEquals("client-id",cipher.decrypt(bytes.getAllValues().get(0)));
        assertEquals("client-secret",cipher.decrypt(bytes.getAllValues().get(1)));
    }
    @Test void nullCallbackDoesNotReadOrAttachCredentials() {
        var db=mock(JdbcTemplate.class);
        var store=new CallbackAccessStore(db,new ChannelCredentialCipher(""));
        var uri=URI.create("https://example.com/hook"); var builder=HttpRequest.newBuilder(uri);
        assertFalse(store.addHeaders(null,uri,builder));
        assertTrue(builder.build().headers().firstValue("CF-Access-Client-Id").isEmpty());
        verifyNoInteractions(db);
    }
    @Test void attachesOnlyForBoundUrlAndRejectsUrlChange() throws Exception {
        var db=mock(JdbcTemplate.class);
        var cipher=new ChannelCredentialCipher(Base64.getEncoder().encodeToString(new byte[32]));
        var rs=mock(java.sql.ResultSet.class);
        when(rs.next()).thenReturn(true);
        when(rs.getString(1)).thenReturn("https://example.com/hook");
        when(rs.getBytes(2)).thenReturn(cipher.encrypt("client-id"));
        when(rs.getBytes(3)).thenReturn(cipher.encrypt("client-secret"));
        when(db.query(anyString(),org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.ResultSetExtractor<Boolean>>any(),any(UUID.class)))
            .thenAnswer(invocation -> ((org.springframework.jdbc.core.ResultSetExtractor<?>)invocation.getArgument(1)).extractData(rs));
        var store=new CallbackAccessStore(db,cipher); var id=UUID.randomUUID();
        var uri=URI.create("https://example.com/hook"); var builder=HttpRequest.newBuilder(uri);
        assertTrue(store.addHeaders(id,uri,builder));
        assertEquals("client-secret",builder.build().headers().firstValue("CF-Access-Client-Secret").orElseThrow());
        var other=URI.create("https://other.example/hook");
        assertThrows(IllegalStateException.class,()->store.addHeaders(id,other,HttpRequest.newBuilder(other)));
    }
}
