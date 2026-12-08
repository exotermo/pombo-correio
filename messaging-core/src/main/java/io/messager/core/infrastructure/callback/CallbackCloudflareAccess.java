package io.messager.core.infrastructure.callback;

import java.net.URI;
import java.net.http.HttpRequest;

/** Credenciais enviadas exclusivamente a uma URL HTTPS exata, sem redirecionamentos. */
final class CallbackCloudflareAccess {
    private final URI destination;
    private final String id;
    private final String secret;

    CallbackCloudflareAccess(String url, String id, String secret) {
        this.id = id;
        this.secret = secret;
        boolean disabled = url.isBlank() && id.isBlank() && secret.isBlank();
        if (disabled) { destination = null; return; }
        if (url.isBlank() || id.isBlank() || secret.isBlank()
                || id.chars().anyMatch(Character::isISOControl) || secret.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Configuração Cloudflare de callback incompleta ou inválida");
        URI uri = URI.create(url);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getPort() != -1 || uri.getQuery() != null || uri.getFragment() != null
                || uri.getPath() == null || uri.getPath().isBlank())
            throw new IllegalArgumentException("URL Cloudflare de callback deve ser HTTPS exata");
        destination = uri;
    }

    void addHeaders(URI url, HttpRequest.Builder builder) {
        if (destination != null && destination.equals(url)) {
            builder.header("CF-Access-Client-Id", id);
            builder.header("CF-Access-Client-Secret", secret);
        }
    }
}
