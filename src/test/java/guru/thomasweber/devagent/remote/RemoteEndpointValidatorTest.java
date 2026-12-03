package guru.thomasweber.devagent.remote;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RemoteEndpointValidatorTest {

    private final RemoteEndpointValidator validator = new RemoteEndpointValidator();

    @ParameterizedTest
    @ValueSource(strings = {
        "https://api.github.com",
        "https://sonarcloud.io",
        "http://127.0.0.1:8080/api",
        "http://localhost:9000/graphql",
        "http://[::1]:8081/test"
    })
    @DisplayName("Given HTTPS or loopback URL - when validated - then returns URI")
    void givenHttpsOrLoopbackUrl_whenValidated_thenPermitsUri(String url) {
        URI uri = validator.validateEndpointUri(url);

        assertThat(uri).isNotNull();
    }

    @Test
    @DisplayName("Given null, blank, malformed, unsupported scheme, or non-loopback HTTP URL - when validated - then throws RemoteException")
    void givenUnsafeOrInvalidUrl_whenValidated_thenThrowsRemoteException() {
        assertThatThrownBy(() -> validator.validateEndpointUri(null)).isInstanceOf(RemoteException.class);
        assertThatThrownBy(() -> validator.validateEndpointUri("  ")).isInstanceOf(RemoteException.class);
        assertThatThrownBy(() -> validator.validateEndpointUri("ht!tp://bad uri")).isInstanceOf(RemoteException.class);
        assertThatThrownBy(() -> validator.validateEndpointUri("file:///etc/passwd")).isInstanceOf(RemoteException.class);
        assertThatThrownBy(() -> validator.validateEndpointUri("https:///missing-host")).isInstanceOf(RemoteException.class);
        assertThatThrownBy(() -> validator.validateEndpointUri("http://api.github.com/repos"))
            .isInstanceOf(RemoteException.class)
            .hasMessageContaining("insecure http");
    }

    @Test
    @DisplayName("Given redirect to loopback, private/link-local/CGNAT IPs, or public host - when validated - then enforces SSRF rules")
    void givenRedirectTarget_whenValidated_thenBlocksPrivateAndLinkLocalIps() {
        assertThat(validator.validateRedirectUri("http://127.0.0.1:8089/logs/1.txt")).isNotNull();

        assertThatThrownBy(() -> validator.validateRedirectUri("https://169.254.169.254/latest/meta-data"))
            .isInstanceOf(RemoteException.class)
            .hasMessageContaining("private or link-local");
        assertThatThrownBy(() -> validator.validateRedirectUri("https://10.0.0.1/internal"))
            .isInstanceOf(RemoteException.class)
            .hasMessageContaining("private or link-local");
        assertThatThrownBy(() -> validator.validateRedirectUri("https://100.64.0.1/cgnat"))
            .isInstanceOf(RemoteException.class);
        assertThatThrownBy(() -> validator.validateRedirectUri("https://nonexistent.invalid.example/path"))
            .isInstanceOf(RemoteException.class)
            .hasMessageContaining("Failed to resolve redirect host");
        assertThat(validator.validateRedirectUri("https://8.8.8.8/public.log")).isNotNull();
    }

    @Test
    @DisplayName("Given IPv4, IPv6, and loopback host candidates - when inspected - then classifies unsafe and loopback addresses accurately")
    void givenIpAddressesAndHosts_whenInspected_thenClassifiesRangesAccurately() throws Exception {
        assertThat(RemoteEndpointValidator.isUnsafeRedirectAddress(InetAddress.getByName("100.64.0.1"))).isTrue();
        assertThat(RemoteEndpointValidator.isUnsafeRedirectAddress(InetAddress.getByName("100.127.255.254"))).isTrue();
        assertThat(RemoteEndpointValidator.isUnsafeRedirectAddress(InetAddress.getByName("100.63.0.1"))).isFalse();
        assertThat(RemoteEndpointValidator.isUnsafeRedirectAddress(InetAddress.getByName("100.128.0.1"))).isFalse();
        assertThat(RemoteEndpointValidator.isUnsafeRedirectAddress(InetAddress.getByName("192.168.1.5"))).isTrue();
        assertThat(RemoteEndpointValidator.isUnsafeRedirectAddress(InetAddress.getByName("172.16.0.1"))).isTrue();
        assertThat(RemoteEndpointValidator.isUnsafeRedirectAddress(InetAddress.getByName("0.0.0.1"))).isTrue();
        assertThat(RemoteEndpointValidator.isUnsafeRedirectAddress(InetAddress.getByName("224.0.0.1"))).isTrue();
        assertThat(RemoteEndpointValidator.isUnsafeRedirectAddress(InetAddress.getByName("127.0.0.1"))).isTrue();
        assertThat(RemoteEndpointValidator.isUnsafeRedirectAddress(InetAddress.getByName("fc00::1"))).isTrue();
        assertThat(RemoteEndpointValidator.isUnsafeRedirectAddress(InetAddress.getByName("2001:4860:4860::8888"))).isFalse();
        assertThat(RemoteEndpointValidator.isUnsafeRedirectAddress(InetAddress.getByName("8.8.8.8"))).isFalse();
        assertThat(RemoteEndpointValidator.isLoopbackHost(null)).isFalse();
        assertThat(RemoteEndpointValidator.isLoopbackHost("::1")).isTrue();
        assertThat(RemoteEndpointValidator.isLoopbackHost("example.com")).isFalse();
    }
}
