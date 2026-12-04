package guru.thomasweber.devagent.remote;

import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;

import static java.util.Objects.isNull;

/**
 * Validates remote endpoint and signed redirect URIs to prevent token leakage over cleartext HTTP
 * and Server-Side Request Forgery (SSRF) against link-local or internal infrastructure hosts.
 */
@ApplicationScoped
@RegisterForReflection
public class RemoteEndpointValidator {

    public URI validateEndpointUri(String rawUrl) {
        if (isNull(rawUrl) || rawUrl.isBlank()) {
            throw new RemoteException("Remote endpoint URL must not be null or blank");
        }
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException e) {
            throw new RemoteException("Malformed remote endpoint URI", e);
        }
        String scheme = uri.getScheme();
        if (isNull(scheme) || (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))) {
            throw new RemoteException("Refusing remote endpoint with unsupported URI scheme");
        }
        String host = uri.getHost();
        if (isNull(host) || host.isBlank()) {
            throw new RemoteException("Remote endpoint URI is missing a valid host");
        }
        if ("http".equalsIgnoreCase(scheme) && !isLoopbackHost(host)) {
            throw new RemoteException("Refusing insecure http endpoint for non-loopback host: " + host);
        }
        return uri;
    }

    public URI validateRedirectUri(String rawLocation) {
        URI uri = validateEndpointUri(rawLocation);
        String host = uri.getHost();
        if (isLoopbackHost(host)) {
            return uri;
        }
        try {
            InetAddress[] resolved = InetAddress.getAllByName(host);
            if (resolved.length == 0) {
                throw new RemoteException("Redirect host could not be resolved: " + host);
            }
            for (InetAddress address : resolved) {
                if (isUnsafeRedirectAddress(address)) {
                    throw new RemoteException("Refusing redirect to private or link-local network address: " + host);
                }
            }
        } catch (UnknownHostException e) {
            throw new RemoteException("Failed to resolve redirect host: " + host, e);
        }
        return uri;
    }

    public static boolean isLoopbackHost(String host) {
        if (isNull(host)) {
            return false;
        }
        String normalized = host.toLowerCase(Locale.ROOT);
        return "127.0.0.1".equals(normalized)
            || "localhost".equals(normalized)
            || "::1".equals(normalized)
            || "[::1]".equals(normalized);
    }

    static boolean isUnsafeRedirectAddress(InetAddress address) {
        if (address.isAnyLocalAddress()
            || address.isLoopbackAddress()
            || address.isLinkLocalAddress()
            || address.isSiteLocalAddress()
            || address.isMulticastAddress()) {
            return true;
        }
        byte[] raw = address.getAddress();
        if (raw.length == 4) {
            int first = Byte.toUnsignedInt(raw[0]);
            int second = Byte.toUnsignedInt(raw[1]);
            // Carrier-grade NAT (100.64.0.0/10) or zero network (0.0.0.0/8)
            if (first == 0 || (first == 100 && second >= 64 && second <= 127)) {
                return true;
            }
        } else if (raw.length == 16) {
            int first = Byte.toUnsignedInt(raw[0]);
            // Unique local IPv6 (fc00::/7)
            if ((first & 0xfe) == 0xfc) {
                return true;
            }
        }
        return false;
    }
}
