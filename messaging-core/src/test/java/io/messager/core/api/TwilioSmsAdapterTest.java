package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.messager.core.application.ChannelCredentialRepository;
import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.infrastructure.sms.TwilioSmsAdapter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class TwilioSmsAdapterTest {
    @Test void validatesAccountAndSendsSmsWithChannelSpecificCredential() throws Exception {
        String sid="AC"+"a".repeat(32),secret="b".repeat(32);
        AtomicInteger sends=new AtomicInteger();
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/2010-04-01/Accounts/",exchange -> {
            assertTrue(exchange.getRequestHeaders().getFirst("Authorization").startsWith("Basic "));
            String body=new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);
            if(exchange.getRequestMethod().equals("POST")) {
                assertTrue(body.contains("To=%2B15551234567")); sends.incrementAndGet();
            }
            String payload=exchange.getRequestURI().getPath().endsWith("IncomingPhoneNumbers.json")
                ? "{\"incoming_phone_numbers\":[{\"account_sid\":\""+sid+"\",\"phone_number\":\"+15557654321\"}]}"
                : "{\"sid\":\"SM123\"}";
            byte[] response=payload.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,response.length);
            try(var output=exchange.getResponseBody()) { output.write(response); }
        });
        server.start();
        try {
            ChannelCredentialRepository credentials=new ChannelCredentialRepository() {
                public void save(ChannelIdentityId id,String value) { }
                public Optional<String> find(ChannelIdentityId id) {
                    return Optional.of("{\"accountSid\":\""+sid+"\",\"authToken\":\""+secret+"\",\"fromNumber\":\"+15557654321\"}");
                }
            };
            var adapter=new TwilioSmsAdapter(credentials,new ObjectMapper(),
                "http://127.0.0.1:"+server.getAddress().getPort(),"https://sms.example.com");
            ChannelIdentityId id=ChannelIdentityId.newId();
            adapter.startPairing(id);
            assertEquals("+15557654321",adapter.connectedExternalRef(id));
            assertEquals("SM123",adapter.sendMessage(id,"+15551234567","hello"));
            assertEquals(1,sends.get());
            assertTrue(adapter.webhookUrl(id).startsWith("https://sms.example.com/webhooks/twilio/"));
        } finally { server.stop(0); }
    }

    @Test void refusesSenderNumberNotOwnedByAccount() throws Exception {
        String sid="AC"+"a".repeat(32),secret="b".repeat(32);
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/2010-04-01/Accounts/",exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] response=(exchange.getRequestURI().getPath().endsWith("IncomingPhoneNumbers.json")
                ? "{\"incoming_phone_numbers\":[]}" : "{\"sid\":\""+sid+"\"}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,response.length);
            try(var output=exchange.getResponseBody()) { output.write(response); }
        });
        server.start();
        try {
            ChannelCredentialRepository credentials=new ChannelCredentialRepository() {
                public void save(ChannelIdentityId id,String value) { }
                public Optional<String> find(ChannelIdentityId id) {
                    return Optional.of("{\"accountSid\":\""+sid+"\",\"authToken\":\""+secret+"\",\"fromNumber\":\"+15557654321\"}");
                }
            };
            var adapter=new TwilioSmsAdapter(credentials,new ObjectMapper(),
                "http://127.0.0.1:"+server.getAddress().getPort(),"https://sms.example.com");
            assertThrows(TwilioSmsAdapter.SenderNotOwnedException.class,() -> adapter.startPairing(ChannelIdentityId.newId()));
        } finally { server.stop(0); }
    }
}
