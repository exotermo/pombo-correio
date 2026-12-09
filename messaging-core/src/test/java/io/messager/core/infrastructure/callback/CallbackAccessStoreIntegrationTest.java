package io.messager.core.infrastructure.callback;

import io.messager.core.infrastructure.security.ChannelCredentialCipher;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import static org.junit.jupiter.api.Assertions.*;

class CallbackAccessStoreIntegrationTest {
    @Test void persistsEncryptedCredentialsAndFailsClosedOnDestinationChange() throws Exception {
        try (var postgres=new PostgreSQLContainer<>("postgres:17-alpine")) {
            postgres.start();
            var ds=new PGSimpleDataSource(); ds.setURL(postgres.getJdbcUrl()); ds.setUser(postgres.getUsername()); ds.setPassword(postgres.getPassword());
            var jdbc=new JdbcTemplate(ds);
            jdbc.execute("CREATE SCHEMA messaging_core");
            jdbc.execute("CREATE TABLE messaging_core.callback_subscriptions(id uuid PRIMARY KEY)");
            ds.setCurrentSchema("messaging_core");
            jdbc.execute(Files.readString(Path.of("src/main/resources/db/migration/V18__callback_access_credentials.sql")));
            var id=UUID.randomUUID(); jdbc.update("INSERT INTO messaging_core.callback_subscriptions VALUES (?)",id);
            var cipher=new ChannelCredentialCipher(Base64.getEncoder().encodeToString(new byte[32]));
            var store=new CallbackAccessStore(jdbc,cipher); var url="https://receiver.example/webhook";
            store.put(id,url,"client-id","client-secret");
            var encrypted=jdbc.queryForObject("SELECT client_secret_encrypted FROM messaging_core.callback_access_credentials WHERE callback_id=?",byte[].class,id);
            assertNotNull(encrypted); assertNotEquals("client-secret",new String(encrypted,java.nio.charset.StandardCharsets.UTF_8));
            var builder=HttpRequest.newBuilder(URI.create(url));
            assertTrue(store.addHeaders(id,URI.create(url),builder));
            assertEquals("client-secret",builder.build().headers().firstValue("CF-Access-Client-Secret").orElseThrow());
            var other=URI.create("https://other.example/webhook");
            assertThrows(IllegalStateException.class,()->store.addHeaders(id,other,HttpRequest.newBuilder(other)));
            store.put(id,url,"client-id-new","secret-new");
            var next=HttpRequest.newBuilder(URI.create(url)); assertTrue(store.addHeaders(id,URI.create(url),next));
            assertEquals("secret-new",next.build().headers().firstValue("CF-Access-Client-Secret").orElseThrow());
            store.remove(id); assertFalse(store.addHeaders(id,URI.create(url),HttpRequest.newBuilder(URI.create(url))));
        }
    }
}
