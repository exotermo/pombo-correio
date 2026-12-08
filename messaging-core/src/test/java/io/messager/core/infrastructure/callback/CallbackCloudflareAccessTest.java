package io.messager.core.infrastructure.callback;

import java.net.URI;
import java.net.http.HttpRequest;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CallbackCloudflareAccessTest {
    @Test void headersAreRestrictedToExactHttpsUrl() {
        var url=URI.create("https://callback.example/api/v1/pombo/webhook");
        var access=new CallbackCloudflareAccess(url.toString(),"id-teste","secret-teste");
        var matching=HttpRequest.newBuilder(url); access.addHeaders(url,matching);
        assertEquals("id-teste",matching.build().headers().firstValue("CF-Access-Client-Id").orElseThrow());
        assertEquals("secret-teste",matching.build().headers().firstValue("CF-Access-Client-Secret").orElseThrow());
        for (String other : new String[]{"https://callback.example/outro","http://callback.example/api/v1/pombo/webhook", "https://outro.example/api/v1/pombo/webhook", "https://callback.example/api/v1/pombo/webhook?x=1"}) {
            var uri=URI.create(other); var request=HttpRequest.newBuilder(uri); access.addHeaders(uri,request);
            assertTrue(request.build().headers().firstValue("CF-Access-Client-Id").isEmpty());
        }
    }
    @Test void incompleteOrInsecureConfigurationIsRejected() {
        assertThrows(IllegalArgumentException.class,()->new CallbackCloudflareAccess("http://callback.example/path","id","secret"));
        assertThrows(IllegalArgumentException.class,()->new CallbackCloudflareAccess("https://callback.example/path","id",""));
        assertDoesNotThrow(()->new CallbackCloudflareAccess("","",""));
    }
}
