package io.messager.core.application;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import org.springframework.http.HttpStatus;

/**
 * Guards outbound webhook targets. Private/Docker networks stay allowed (a consumer's webhook receiver is often
 * reached by container name), but link-local/metadata, wildcard and multicast destinations are refused, redirects
 * are never followed, and the check is repeated at send time to defeat DNS rebinding.
 */
public class WebhookUrlPolicy {
    private final boolean requireHttps;
    private final boolean blockPrivateNetworks;
    private final java.util.Set<String> allowedHosts;

    public WebhookUrlPolicy(boolean requireHttps) { this(requireHttps, false, java.util.Set.of()); }

    /**
     * @param blockPrivateNetworks refuse loopback, RFC1918/ULA and other non-public addresses (recommended for public SaaS deployments)
     * @param allowedHosts         exact host names that are always allowed, even when private networks are blocked (e.g. a consumer's container name)
     */
    public WebhookUrlPolicy(boolean requireHttps, boolean blockPrivateNetworks, java.util.Set<String> allowedHosts) {
        this.requireHttps = requireHttps;
        this.blockPrivateNetworks = blockPrivateNetworks;
        this.allowedHosts = allowedHosts.stream().map(h -> h.trim().toLowerCase()).filter(h -> !h.isEmpty()).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    public String validate(String url) {
        URI uri;
        try { uri = URI.create(url == null ? "" : url.trim()); } catch (IllegalArgumentException e) { throw invalid("url is not valid"); }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        if (!scheme.equals("http") && !scheme.equals("https")) throw invalid("url must use http or https");
        if (requireHttps && !scheme.equals("https")) throw invalid("url must use https");
        if (uri.getHost() == null || uri.getHost().isBlank()) throw invalid("url must include a host");
        if (uri.getUserInfo() != null) throw invalid("url must not embed credentials");
        if (uri.getFragment() != null) throw invalid("url must not include a fragment");
        if (uri.toString().length() > 500) throw invalid("url is too long");
        assertReachableTarget(uri.getHost());
        return uri.toString();
    }

    /** Resolves the host and rejects forbidden address classes; throws {@link ApiProblem} (registration) or {@link ForbiddenTargetException}. */
    public void assertReachableTarget(String host) {
        boolean allowlisted = allowedHosts.contains(host.toLowerCase());
        try {
            for (InetAddress address : InetAddress.getAllByName(host)) {
                if (address.isLinkLocalAddress() || address.isAnyLocalAddress() || address.isMulticastAddress())
                    throw new ForbiddenTargetException();
                if (blockPrivateNetworks && !allowlisted && (address.isLoopbackAddress() || address.isSiteLocalAddress() || isUniqueLocal(address) || isCarrierGradeNat(address)))
                    throw new ForbiddenTargetException();
            }
        } catch (UnknownHostException e) {
            // An unresolved name is not rejected here: the delivery will simply fail and retry (bridge containers may start later).
        }
    }

    private static boolean isUniqueLocal(InetAddress address) { byte[] b = address.getAddress(); return b.length == 16 && (b[0] & 0xFE) == 0xFC; }
    private static boolean isCarrierGradeNat(InetAddress address) { byte[] b = address.getAddress(); return b.length == 4 && (b[0] & 0xFF) == 100 && (b[1] & 0xC0) == 64; }

    private static ApiProblem invalid(String message) { return new ApiProblem(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_callback_url", message); }

    public static class ForbiddenTargetException extends ApiProblem {
        public ForbiddenTargetException() { super(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_callback_url", "callback target address is not allowed"); }
    }
}
