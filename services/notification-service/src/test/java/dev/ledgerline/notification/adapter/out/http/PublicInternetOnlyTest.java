package dev.ledgerline.notification.adapter.out.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.notification.domain.WebhookException.UrlNotAllowed;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Merchants choose the URL, so this is what keeps them out of our network. No test asks a real DNS server. */
class PublicInternetOnlyTest {

    private static final String PUBLIC = "93.184.215.14";

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://shop.example/hooks",
                "https://shop.example:443/hooks?from=acme",
                "https://shop.example:8443/",
                "HTTPS://shop.example"
            })
    void aPublicHttpsUrlIsFine(String url) {
        assertThatCode(() -> leadingTo(PUBLIC).require(URI.create(url))).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://shop.example/hooks",
                "ftp://shop.example/hooks",
                "file:///etc/passwd",
                "//shop.example/hooks",
                "https:shop.example",
                "https:///hooks",
                "https://under_score.example/",
                "https://user:secret@shop.example/",
                "https://shop.example/#part",
                "https://shop.example:5432/",
                "https://shop.example:80/"
            })
    void anythingElseThanPlainHttpsIsRefused(String url) {
        assertThatThrownBy(() -> leadingTo(PUBLIC).require(URI.create(url))).isInstanceOf(UrlNotAllowed.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "0.0.0.0",
                "10.1.2.3",
                "100.64.0.1",
                "100.127.255.255",
                "127.0.0.1",
                "127.8.8.8",
                "169.254.169.254", // where clouds hand out credentials
                "172.16.0.1",
                "172.31.255.255",
                "192.0.0.1",
                "192.168.1.1",
                "198.19.255.255",
                "224.0.0.1",
                "255.255.255.255",
                "::",
                "::1",
                "::ffff:127.0.0.1", // IPv4 addresses in IPv6 clothes
                "::ffff:10.0.0.1",
                "64:ff9b::a00:1",
                "2002:7f00:1::",
                "2001:0:4136:e378:8000:63bf:3fff:fdd2",
                "fe80::1",
                "fc00::1",
                "fd12:3456:789a::1",
                "ff02::1",
                "2001:db8::1"
            })
    void anAddressThatIsNotOnTheInternetIsRefused(String address) {
        assertThat(PublicInternetOnly.isPublic(InetAddress.ofLiteral(address))).isFalse();
        assertThatThrownBy(() -> leadingTo(address).require(URI.create("https://shop.example/")))
                .isInstanceOf(UrlNotAllowed.class);
    }

    /** Right next to the networks above, so a wrong prefix length would show. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "1.1.1.1",
                "9.255.255.255",
                "11.0.0.0",
                "100.63.255.255",
                "100.128.0.0",
                "126.255.255.255",
                "128.0.0.0",
                "169.253.255.255",
                "169.255.0.0",
                "172.15.255.255",
                "172.32.0.0",
                "192.167.255.255",
                "192.169.0.0",
                "198.17.255.255",
                "198.20.0.0",
                "223.255.255.255",
                "2001:200::1",
                "2001:4860:4860::8888",
                "2606:4700:4700::1111"
            })
    void anAddressOnTheInternetIsFine(String address) {
        assertThat(PublicInternetOnly.isPublic(InetAddress.ofLiteral(address))).isTrue();
    }

    @Test
    void oneInternalAddressAmongPublicOnesIsEnoughToRefuse() {
        assertThatThrownBy(() -> leadingTo(PUBLIC, "10.0.0.1").require(URI.create("https://shop.example/")))
                .isInstanceOf(UrlNotAllowed.class);
    }

    /** Written as an address, which needs no name server. Java reads 2130706433 as 127.0.0.1. */
    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "2130706433", "[::1]", "[::ffff:169.254.169.254]", "10.0.0.1"})
    void anAddressInTheUrlIsCheckedToo(String host) {
        assertThatThrownBy(() -> new PublicInternetOnly().require(URI.create("https://" + host + "/")))
                .isInstanceOf(UrlNotAllowed.class);
    }

    /** Otherwise merchants could find out which names exist in our network. */
    @Test
    void unknownAndInternalNamesGetTheSameAnswer() {
        PublicInternetOnly nothing = new PublicInternetOnly(host -> {
            throw new UnknownHostException(host);
        });
        URI url = URI.create("https://ledger-service/");

        assertThatThrownBy(() -> leadingTo("10.0.0.7").require(url))
                .hasMessage(messageOf(nothing, url))
                .hasMessageNotContaining("10.0.0.7");
    }

    private static String messageOf(PublicInternetOnly targets, URI url) {
        try {
            targets.require(url);
        } catch (UrlNotAllowed e) {
            return e.getMessage();
        }
        throw new AssertionError(url + " was allowed");
    }

    private static PublicInternetOnly leadingTo(String... addresses) {
        List<InetAddress> found =
                Arrays.stream(addresses).map(InetAddress::ofLiteral).toList();
        return new PublicInternetOnly(_ -> found);
    }
}
