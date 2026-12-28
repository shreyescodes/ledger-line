package dev.ledgerline.notification.adapter.out.http;

import dev.ledgerline.notification.application.TargetCheck;
import dev.ledgerline.notification.domain.WebhookException.UrlNotAllowed;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Keeps webhooks out of our own network. Otherwise a merchant could make us call the ledger or a
 * cloud's metadata service for them (server-side request forgery, ADR-0035).
 *
 * <p>It looks at the addresses behind the name, because any name can lead anywhere. A name can also
 * lead somewhere else a moment later. That is why only HTTPS is allowed: an internal service has no
 * certificate for the merchant's name, so the connection ends before a request is sent.
 */
public final class PublicInternetOnly implements TargetCheck {

    private static final Set<Integer> PORTS = Set.of(-1, 443, 8443);

    /** Networks that aren't on the internet, from IANA's registry of special-purpose addresses. */
    private static final List<Range> NOT_PUBLIC = Stream.of(
                    "0.0.0.0/8", // this host
                    "10.0.0.0/8", // private
                    "100.64.0.0/10", // carriers' NAT, some clouds' internal services
                    "127.0.0.0/8", // loopback
                    "169.254.0.0/16", // link-local, clouds' metadata services
                    "172.16.0.0/12", // private
                    "192.0.0.0/24", // protocol assignments
                    "192.0.2.0/24", // documentation
                    "192.88.99.0/24", // old 6to4 relays
                    "192.168.0.0/16", // private
                    "198.18.0.0/15", // benchmarks
                    "198.51.100.0/24", // documentation
                    "203.0.113.0/24", // documentation
                    "224.0.0.0/3", // multicast, reserved, broadcast
                    "2001::/23", // protocol assignments, Teredo
                    "2001:db8::/32", // documentation
                    "2002::/16", // 6to4, which wraps any IPv4 address
                    "3fff::/20") // documentation
            .map(Range::of)
            .toList();

    /** All public IPv6 addresses are in here. The rest is loopback, private, link-local or reserved. */
    private static final Range PUBLIC_IPV6 = Range.of("2000::/3");

    private final Names names;

    public PublicInternetOnly() {
        this(host -> List.of(InetAddress.getAllByName(host)));
    }

    PublicInternetOnly(Names names) {
        this.names = names;
    }

    /** Finds the addresses behind a name. */
    @FunctionalInterface
    interface Names {
        List<InetAddress> addresses(String host) throws UnknownHostException;
    }

    @Override
    public void require(URI url) {
        if (!"https".equalsIgnoreCase(url.getScheme())
                || url.getHost() == null
                || url.getUserInfo() != null
                || url.getFragment() != null
                || !PORTS.contains(url.getPort())) {
            throw new UrlNotAllowed(
                    "a webhook URL starts with https://, has port 443 or 8443, and no user name or fragment");
        }
        if (!leadsToTheInternet(url.getHost())) {
            // The same answer for unknown and for internal names, or this would be a way to find ours.
            throw new UrlNotAllowed("the host of a webhook URL must lead to a public internet address");
        }
    }

    private boolean leadsToTheInternet(String host) {
        try {
            List<InetAddress> addresses = names.addresses(host);
            return !addresses.isEmpty() && addresses.stream().allMatch(PublicInternetOnly::isPublic);
        } catch (UnknownHostException e) {
            return false;
        }
    }

    static boolean isPublic(InetAddress address) {
        byte[] bytes = address.getAddress();
        return (bytes.length == 4 || PUBLIC_IPV6.contains(bytes))
                && NOT_PUBLIC.stream().noneMatch(range -> range.contains(bytes));
    }

    /** A network such as {@code 10.0.0.0/8}: all addresses that share its first {@code prefix} bits. */
    private record Range(BigInteger network, int length, int prefix) {

        static Range of(String cidr) {
            String[] parts = cidr.split("/", -1);
            byte[] network = InetAddress.ofLiteral(parts[0]).getAddress();
            return new Range(new BigInteger(1, network), network.length * 8, Integer.parseInt(parts[1]));
        }

        boolean contains(byte[] address) {
            return address.length * 8 == length
                    && new BigInteger(1, address)
                                    .xor(network)
                                    .shiftRight(length - prefix)
                                    .signum()
                            == 0;
        }
    }
}
