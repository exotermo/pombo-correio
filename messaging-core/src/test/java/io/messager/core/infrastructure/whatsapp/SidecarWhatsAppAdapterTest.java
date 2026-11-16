package io.messager.core.infrastructure.whatsapp;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import io.messager.core.application.ChannelAdapter;
import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.domain.OutboundRichContent;
import io.messager.core.infrastructure.security.WhatsAppProperties;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SidecarWhatsAppAdapterTest {
    private HttpServer server;
    private final AtomicReference<String> contentType = new AtomicReference<>();
    private final AtomicReference<String> body = new AtomicReference<>();
    private final AtomicInteger status = new AtomicInteger(200);
    private SidecarWhatsAppAdapter adapter;

    @BeforeEach void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/sessions/", t -> {
            contentType.set(t.getRequestHeaders().getFirst("Content-Type"));
            body.set(new String(t.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] r = (status.get() == 200 ? "{\"externalMessageId\":\"3EB0\"}" : "{\"error\":\"session x is not connected\"}").getBytes();
            t.getResponseHeaders().add("Content-Type", "application/json");
            t.sendResponseHeaders(status.get(), r.length);
            t.getResponseBody().write(r);
            t.close();
        });
        server.start();
        adapter = new SidecarWhatsAppAdapter(new WhatsAppProperties(new WhatsAppProperties.Sidecar("http://127.0.0.1:" + server.getAddress().getPort()), "token"));
    }

    @AfterEach void stop() { server.stop(0); }

    @Test void sendsJsonEvenWithTheXmlConverterOnTheClasspath() {
        assertEquals("3EB0", adapter.sendMessage(new ChannelIdentityId(UUID.randomUUID()), "554199999999", "oi"));
        assertTrue(contentType.get().startsWith("application/json"), contentType.get());
        assertTrue(body.get().contains("\"to\":\"554199999999\""));
    }

    @Test void sendsDocumentsAsBase64() {
        var rich = new OutboundRichContent(null, null, List.of(new OutboundRichContent.Attachment("fogo.pdf", "application/pdf", new byte[]{1, 2, 3})));
        adapter.sendMessage(new ChannelIdentityId(UUID.randomUUID()), "554199999999", "Plano do fogo 7", rich);
        assertTrue(body.get().contains("\"filename\":\"fogo.pdf\""));
        assertTrue(body.get().contains("\"contentBase64\":\"AQID\""));
    }

    @Test void keepsTheSidecarReasonOnFailure() {
        status.set(502);
        var e = assertThrows(ChannelAdapter.SendFailedException.class,
            () -> adapter.sendMessage(new ChannelIdentityId(UUID.randomUUID()), "554199999999", "oi"));
        assertEquals("WhatsApp sidecar answered HTTP 502: session x is not connected", e.getMessage());
    }
}
