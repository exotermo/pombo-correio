package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import io.messager.core.application.AccessTokenIssuer;
import io.messager.core.application.TenantRepository;
import io.messager.core.domain.*;
import io.messager.core.infrastructure.telegram.TelegramAdapter;
import io.messager.core.infrastructure.telegram.TelegramInboundWorker;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("mock-whatsapp")
@Testcontainers
@TestPropertySource(properties={"messaging.jwt.secret=test-secret-at-least-32-bytes-long-000000",
    "messaging.jwt.issuer=test-issuer","messaging.jwt.audience=test-audience",
    "messaging.admin.token=test-admin-token","spring.jpa.properties.hibernate.default_schema=messaging_core",
    "messaging.telegram.poll-interval-ms=600000"})
class TelegramRegistrationIT {
    private static final String BOT_TOKEN="123456:ABCDEFGHIJKLMNOPQRSTUVWXYZ";
    private static final HttpServer fakeApi=server();
    @TestConfiguration static class Database {
        @Bean @ServiceConnection PostgreSQLContainer<?> postgresContainer() { return new PostgreSQLContainer<>("postgres:17-alpine"); }
    }
    @DynamicPropertySource static void telegramProperties(DynamicPropertyRegistry registry) {
        registry.add("messaging.telegram.api-base-url",()->"http://127.0.0.1:"+fakeApi.getAddress().getPort());
        registry.add("messaging.channel-credentials.key",()->Base64.getEncoder().encodeToString(new byte[32]));
    }
    @AfterAll static void stop() { fakeApi.stop(0); }
    @Autowired TestRestTemplate http;
    @Autowired TenantRepository tenants;
    @Autowired AccessTokenIssuer tokens;
    @Autowired TelegramAdapter adapter;
    @Autowired TelegramInboundWorker inboundWorker;
    @Autowired JdbcTemplate jdbc;

    @Test void registerReceiveAndSendTextWithEncryptedToken() {
        Tenant tenant=tenants.save(new Tenant(TenantId.newId(),"Telegram tenant","client_"+UUID.randomUUID(),"hash",Instant.now()));
        HttpHeaders headers=new HttpHeaders(); headers.setBearerAuth(tokens.issue(tenant.id(),tenant.clientId(),List.of("channels:manage")).value());
        headers.setContentType(MediaType.APPLICATION_JSON);
        var invalid=http.exchange("/api/v1/channels",HttpMethod.POST,
            new HttpEntity<>("{\"channelType\":\"TELEGRAM\",\"botToken\":\"bad\"}",headers),String.class);
        assertEquals(HttpStatus.BAD_REQUEST,invalid.getStatusCode());
        assertFalse(invalid.getBody().contains("bad"));
        var response=http.exchange("/api/v1/channels",HttpMethod.POST,
            new HttpEntity<>("{\"channelType\":\"TELEGRAM\",\"botToken\":\""+BOT_TOKEN+"\"}",headers),ChannelController.ChannelResponse.class);
        assertEquals(HttpStatus.OK,response.getStatusCode());
        var channel=response.getBody(); assertNotNull(channel);
        assertEquals("CONNECTED",channel.status()); assertEquals("123456",channel.externalRef());
        assertFalse(response.toString().contains(BOT_TOKEN));
        UUID id=UUID.fromString(channel.id());
        byte[] ciphertext=jdbc.queryForObject("SELECT config_encrypted FROM messaging_core.channel_credentials WHERE channel_identity_id=?",byte[].class,id);
        assertNotNull(ciphertext);
        assertFalse(new String(ciphertext,StandardCharsets.UTF_8).contains(BOT_TOKEN));
        assertTrue(adapter.getUpdates(new ChannelIdentityId(id),0).isArray());
        inboundWorker.poll();
        Integer count=jdbc.queryForObject("SELECT count(*) FROM messaging_core.inbound_messages im JOIN messaging_core.conversations c ON c.id=im.conversation_id WHERE c.channel_identity_id=?",Integer.class,id);
        assertEquals(1,count);
        inboundWorker.poll();
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM messaging_core.inbound_messages im JOIN messaging_core.conversations c ON c.id=im.conversation_id WHERE c.channel_identity_id=?",Integer.class,id));
        assertEquals("77",adapter.sendMessage(new ChannelIdentityId(id),"12345","reply"));
    }

    private static HttpServer server() {
        try {
            HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/", exchange -> {
                exchange.getRequestBody().readAllBytes();
                String path=exchange.getRequestURI().getPath();
                String result=path.endsWith("/getMe") ? "{\"ok\":true,\"result\":{\"id\":123456}}"
                    : path.endsWith("/getUpdates") ? "{\"ok\":true,\"result\":[{\"update_id\":1,\"message\":{\"text\":\"hello\",\"chat\":{\"id\":12345,\"type\":\"private\"}}}]}"
                    : "{\"ok\":true,\"result\":{\"message_id\":77}}";
                byte[] bytes=result.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type","application/json");
                exchange.sendResponseHeaders(200,bytes.length);
                try(var output=exchange.getResponseBody()) { output.write(bytes); }
            });
            server.start(); return server;
        } catch (Exception exception) { throw new IllegalStateException(exception); }
    }
}
