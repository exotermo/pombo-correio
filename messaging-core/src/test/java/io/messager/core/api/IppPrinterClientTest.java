package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import io.messager.core.infrastructure.printing.IppPrinterClient;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class IppPrinterClientTest {
    @Test void checksAllowlistAndSubmitsPdfToFakeIppPrinter() throws Exception {
        AtomicInteger prints=new AtomicInteger();
        AtomicBoolean validAttributes=new AtomicBoolean(true);
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/ipp/print",exchange -> {
            byte[] body=exchange.getRequestBody().readAllBytes();
            int operation=(body[2]&0xff)<<8 | body[3]&0xff;
            if(operation==2) {
                prints.incrementAndGet();
                assertTrue(new String(body,StandardCharsets.ISO_8859_1).contains("%PDF-"));
            }
            byte[] response=validAttributes.get() ? pdfReply() :
                new byte[]{2,0,0,0,0,0,0,1,4,0x49,0,0,0,15,'a','p','p','l','i','c','a','t','i','o','n','/','p','d','f',3};
            exchange.sendResponseHeaders(200,response.length);
            try(var output=exchange.getResponseBody()) { output.write(response); }
        });
        server.start();
        try {
            var ipp=new IppPrinterClient("127.0.0.1");
            String uri="ipp://127.0.0.1:"+server.getAddress().getPort()+"/ipp/print";
            ipp.validate(uri); ipp.testPrint(uri);
            assertEquals(1,prints.get());
            validAttributes.set(false);
            assertThrows(IllegalArgumentException.class,() -> ipp.validate(uri));
            assertThrows(IllegalArgumentException.class,() -> ipp.validate("ipp://other.local/ipp/print"));
        } finally { server.stop(0); }
    }
    static byte[] pdfReply() throws IOException {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        DataOutputStream output=new DataOutputStream(bytes);
        output.write(new byte[]{2,0,0,0,0,0,0,1,4});
        byte[] name="document-format-supported".getBytes(StandardCharsets.US_ASCII);
        byte[] value="application/pdf".getBytes(StandardCharsets.US_ASCII);
        output.writeByte(0x49); output.writeShort(name.length); output.write(name);
        output.writeShort(value.length); output.write(value); output.writeByte(3);
        return bytes.toByteArray();
    }
}
