package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import io.messager.core.application.AccessTokenIssuer;
import io.messager.core.application.TenantRepository;
import io.messager.core.domain.Tenant;
import io.messager.core.domain.TenantId;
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
    "messaging.sms.public-base-url=https://sms.example.test","messaging.printers.allowed-hosts=127.0.0.1",
    "messaging.telegram.poll-interval-ms=600000"})
class SmsAndPrinterRegistrationIT {
    private static final HttpServer twilio=twilioServer(), ipp=ippServer();
    @TestConfiguration static class Database {
        @Bean @ServiceConnection PostgreSQLContainer<?> postgresContainer() { return new PostgreSQLContainer<>("postgres:17-alpine"); }
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("messaging.sms.api-base-url",()->"http://127.0.0.1:"+twilio.getAddress().getPort());
        registry.add("messaging.channel-credentials.key",()->Base64.getEncoder().encodeToString(new byte[32]));
    }
    @AfterAll static void stop() { twilio.stop(0); ipp.stop(0); }
    @Autowired TestRestTemplate http;
    @Autowired TenantRepository tenants;
    @Autowired AccessTokenIssuer tokens;
    @Autowired JdbcTemplate jdbc;

    @Test void registersSmsAndPrinterWithoutExposingCredentials() {
        Tenant tenant=tenants.save(new Tenant(TenantId.newId(),"New transports","client_"+UUID.randomUUID(),"hash",Instant.now()));
        HttpHeaders headers=new HttpHeaders();
        headers.setBearerAuth(tokens.issue(tenant.id(),tenant.clientId(),List.of("channels:manage","printers:manage")).value());
        headers.setContentType(MediaType.APPLICATION_JSON);
        String sid="AC"+"a".repeat(32),secret="b".repeat(32);
        String body="{\"channelType\":\"SMS\",\"config\":{\"accountSid\":\""+sid+"\",\"authToken\":\""+secret+"\",\"fromNumber\":\"+15557654321\"}}";
        var created=http.exchange("/api/v1/channels",HttpMethod.POST,new HttpEntity<>(body,headers),ChannelController.ChannelResponse.class);
        assertEquals(HttpStatus.OK,created.getStatusCode());
        assertNotNull(created.getBody());
        assertEquals("CONNECTED",created.getBody().status());
        assertTrue(created.getBody().webhookUrl().endsWith(created.getBody().id()));
        assertFalse(created.toString().contains(secret));
        byte[] encrypted=jdbc.queryForObject("SELECT config_encrypted FROM messaging_core.channel_credentials WHERE channel_identity_id=?",
            byte[].class,UUID.fromString(created.getBody().id()));
        assertFalse(new String(encrypted,StandardCharsets.UTF_8).contains(secret));

        String uri="ipp://127.0.0.1:"+ipp.getAddress().getPort()+"/ipp/print";
        String printer="{\"name\":\"Lab printer\",\"ippUri\":\""+uri+"\"}";
        var response=http.exchange("/api/v1/printers",HttpMethod.POST,new HttpEntity<>(printer,headers),NetworkPrinterController.Printer.class);
        assertEquals(HttpStatus.CREATED,response.getStatusCode());
        assertEquals("Lab printer",response.getBody().name());
        assertEquals(HttpStatus.ACCEPTED,http.exchange("/api/v1/printers/"+response.getBody().id()+"/test-print",HttpMethod.POST,
            new HttpEntity<>("{}",headers),String.class).getStatusCode());
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM messaging_core.network_printers WHERE tenant_id=?",Integer.class,tenant.id().value()));
    }
    @Test void rejectsUnownedTwilioNumberAndRollsBackRegistration() {
        Tenant tenant=tenants.save(new Tenant(TenantId.newId(),"Rejected sender","client_"+UUID.randomUUID(),"hash",Instant.now()));
        HttpHeaders headers=new HttpHeaders();
        headers.setBearerAuth(tokens.issue(tenant.id(),tenant.clientId(),List.of("channels:manage")).value());
        headers.setContentType(MediaType.APPLICATION_JSON);
        String body="{\"channelType\":\"SMS\",\"config\":{\"accountSid\":\"AC"+"a".repeat(32)+
            "\",\"authToken\":\""+"b".repeat(32)+"\",\"fromNumber\":\"+15559999999\"}}";
        var response=http.exchange("/api/v1/channels",HttpMethod.POST,new HttpEntity<>(body,headers),String.class);
        assertEquals(HttpStatus.BAD_REQUEST,response.getStatusCode());
        assertTrue(response.getBody().contains("sms_sender_not_owned"));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM messaging_core.channel_identities WHERE tenant_id=?",Integer.class,tenant.id().value()));
    }
    @Test void publishesNewRoutesInOpenApi() {
        String docs=http.getForObject("/v3/api-docs",String.class);
        assertNotNull(docs);
        assertTrue(docs.contains("/api/v1/printers"));
        assertTrue(docs.contains("/api/v1/printers/{id}/test-print"));
        assertTrue(docs.contains("/webhooks/twilio/{channelId}"));
        assertTrue(docs.contains("credential_key_unavailable"));
    }
    @Test void technicalTokenCannotWriteOutsideItsIssuedScopes() {
        Tenant tenant=tenants.save(new Tenant(TenantId.newId(),"Scoped client","client_"+UUID.randomUUID(),"hash",Instant.now()));
        HttpHeaders sendOnly=new HttpHeaders();
        sendOnly.setBearerAuth(tokens.issue(tenant.id(),tenant.clientId(),List.of("messages:send")).value());
        sendOnly.setContentType(MediaType.APPLICATION_JSON);
        assertEquals(HttpStatus.FORBIDDEN,http.exchange("/api/v1/channels",HttpMethod.POST,
            new HttpEntity<>("{\"channelType\":\"WHATSAPP\"}",sendOnly),String.class).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN,http.exchange("/api/v1/groups",HttpMethod.POST,
            new HttpEntity<>("{\"name\":\"Nope\"}",sendOnly),String.class).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN,http.exchange("/api/v1/callbacks",HttpMethod.POST,
            new HttpEntity<>("{\"url\":\"https://example.test/webhook\"}",sendOnly),String.class).getStatusCode());

        HttpHeaders channelsOnly=new HttpHeaders();
        channelsOnly.setBearerAuth(tokens.issue(tenant.id(),tenant.clientId(),List.of("channels:manage")).value());
        channelsOnly.setContentType(MediaType.APPLICATION_JSON);
        assertEquals(HttpStatus.FORBIDDEN,http.exchange("/api/v1/messages",HttpMethod.POST,
            new HttpEntity<>("{}",channelsOnly),String.class).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN,http.exchange("/api/v1/printers",HttpMethod.POST,
            new HttpEntity<>("{}",channelsOnly),String.class).getStatusCode());
    }
    private static HttpServer twilioServer() {
        try {
            HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/2010-04-01/Accounts/",exchange -> {
                exchange.getRequestBody().readAllBytes();
                String payload=exchange.getRequestURI().getPath().endsWith("IncomingPhoneNumbers.json")
                    ? "{\"incoming_phone_numbers\":[{\"account_sid\":\"AC"+"a".repeat(32)+"\",\"phone_number\":\"+15557654321\"}]}"
                    : "{\"sid\":\"ACtest\"}";
                byte[] body=payload.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200,body.length);
                try(var out=exchange.getResponseBody()) { out.write(body); }
            }); server.start(); return server;
        } catch(Exception exception) { throw new IllegalStateException(exception); }
    }
    private static HttpServer ippServer() {
        try {
            HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/ipp/print",exchange -> {
                exchange.getRequestBody().readAllBytes();
                byte[] body=IppPrinterClientTest.pdfReply();
                exchange.sendResponseHeaders(200,body.length);
                try(var out=exchange.getResponseBody()) { out.write(body); }
            }); server.start(); return server;
        } catch(Exception exception) { throw new IllegalStateException(exception); }
    }
}
