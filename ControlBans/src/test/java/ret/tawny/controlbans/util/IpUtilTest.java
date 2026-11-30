package ret.tawny.controlbans.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IpUtilTest {

    @Test
    void normalizesIpv4AndIpv6() {
        assertEquals("192.0.2.1", IpUtil.normalizeIp("192.0.2.1"));
        assertEquals("2001:db8::1", IpUtil.normalizeIp("2001:0DB8:0:0:0:0:0:1"));
        assertEquals("::1", IpUtil.normalizeIp("0:0:0:0:0:0:0:1"));
        assertEquals("::ffff:192.0.2.1", IpUtil.normalizeIp("::ffff:192.0.2.1"));
    }

    @Test
    void stripsBracketsAndPorts() {
        assertEquals("192.0.2.1", IpUtil.normalizeIp("192.0.2.1:25565"));
        assertEquals("2001:db8::1", IpUtil.normalizeIp("[2001:db8::1]:25565"));
    }

    @Test
    void acceptsCommonProxyForwardingHeaders() {
        assertEquals("203.0.113.7", IpUtil.normalizeIp("X-Forwarded-For: 203.0.113.7, 10.0.0.1"));
        assertEquals("2001:db8::1", IpUtil.normalizeIp("Forwarded: for=\"[2001:db8::1]:443\""));
    }

    @Test
    void canonicalisesCidrNetworks() {
        assertEquals("192.0.2.0/24", IpUtil.normalizeCidr("192.0.2.99/24"));
        assertEquals("2001:db8::/32", IpUtil.normalizeCidr("2001:db8::/32"));
        assertNull(IpUtil.normalizeCidr("192.0.2.1/33"));
        assertNull(IpUtil.normalizeCidr("not-a-network/24"));
    }

    @Test
    void matchesIpv4AndIpv6Networks() {
        assertTrue(IpUtil.matches("192.0.2.0/24", "192.0.2.55"));
        assertFalse(IpUtil.matches("192.0.2.0/24", "192.0.3.55"));
        assertTrue(IpUtil.matches("2001:db8::/32", "2001:db8:1234::1"));
        assertFalse(IpUtil.matches("192.0.2.0/24", "2001:db8::1"));
        assertTrue(IpUtil.matches("192.0.2.0/24", "192.0.2.0/24"));
    }

    @Test
    void rejectsLocalAndPrivatePunishmentTargets() {
        assertTrue(IpUtil.isUnsafeNetwork("127.0.0.1"));
        assertTrue(IpUtil.isUnsafeNetwork("10.0.0.0/8"));
        assertTrue(IpUtil.isUnsafeNetwork("192.168.1.0/24"));
        assertTrue(IpUtil.isUnsafeNetwork("::1"));
        assertTrue(IpUtil.isUnsafeNetwork("fc00::/7"));
        assertFalse(IpUtil.isUnsafeNetwork("203.0.113.0/24"));
        assertFalse(IpUtil.isUnsafeNetwork("2001:db8::/32"));
    }

    @Test
    void rejectsNetworksThatOverlapPrivateSpaceEvenWithPublicEndpoints() {
        assertTrue(IpUtil.isUnsafeNetwork("8.0.0.0/6"));
        assertTrue(IpUtil.isUnsafeNetwork("::ffff:8.0.0.0/102"));
        assertFalse(IpUtil.isUnsafeNetwork("11.0.0.0/8"));
        assertFalse(IpUtil.isUnsafeNetwork("203.0.113.0/24"));
    }

    @Test
    void rejectsHostnamesAndMalformedAddresses() {
        assertNull(IpUtil.normalizeIp("example.com"));
        assertNull(IpUtil.normalizeIp("192.0.2.999"));
        assertNull(IpUtil.normalizeIp("192.0.2.1/24"));
        assertFalse(IpUtil.isIpOrCidr("example.com"));
    }
}
