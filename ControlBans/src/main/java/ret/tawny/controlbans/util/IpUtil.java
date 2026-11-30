package ret.tawny.controlbans.util;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Parsing, normalisation and matching helpers for IPv4, IPv6 and CIDR values.
 *
 * <p>All parsing is numeric-only. Hostnames are never resolved, so this class
 * cannot be tricked into performing a DNS lookup for attacker-controlled
 * input.</p>
 */
public final class IpUtil {

    private static final int IPV4_BITS = 32;
    private static final int IPV6_BITS = 128;
    private static final String[] UNSAFE_NETWORKS = {
            "0.0.0.0/8", "10.0.0.0/8", "100.64.0.0/10", "127.0.0.0/8",
            "169.254.0.0/16", "172.16.0.0/12", "192.168.0.0/16", "224.0.0.0/4",
            "::/128", "::1/128", "fc00::/7", "fe80::/10", "ff00::/8"
    };

    private IpUtil() {}

    /**
     * Normalises an IP address. IPv4, IPv6, bracketed IPv6, an address with a
     * port, and common proxy forwarding header forms are accepted. CIDR values
     * are rejected by this method; use {@link #normalizeIpOrCidr(String)}.
     *
     * @return the canonical address, or {@code null} when the input is invalid
     */
    public static String normalizeIp(String input) {
        ParsedNetwork parsed = parseNetwork(input, false);
        return parsed == null ? null : formatAddress(parsed.address());
    }

    /**
     * Normalises a CIDR network to its canonical network address and prefix.
     * For example, {@code 192.0.2.99/24} becomes {@code 192.0.2.0/24}.
     *
     * @return the canonical CIDR value, or {@code null} when the input is invalid
     */
    public static String normalizeCidr(String input) {
        ParsedNetwork parsed = parseNetwork(input, true);
        if (parsed == null || !parsed.cidr()) return null;
        return formatAddress(parsed.address()) + "/" + parsed.prefix();
    }

    /** Normalises either a single address or a CIDR network. */
    public static String normalizeIpOrCidr(String input) {
        ParsedNetwork parsed = parseNetwork(input, true);
        if (parsed == null) return null;
        if (parsed.cidr()) return formatAddress(parsed.address()) + "/" + parsed.prefix();
        return formatAddress(parsed.address());
    }

    public static boolean isValidIpv4(String input) {
        byte[] address = parseAddress(input);
        return address != null && address.length == 4;
    }

    public static boolean isValidIpv6(String input) {
        byte[] address = parseAddress(input);
        return address != null && address.length == 16;
    }

    public static boolean isIpAddress(String input) {
        if (input == null || input.indexOf('/') >= 0) return false;
        return normalizeIp(input) != null;
    }

    public static boolean isCidr(String input) {
        return input != null && input.indexOf('/') >= 0 && normalizeCidr(input) != null;
    }

    public static boolean isIpOrCidr(String input) {
        return normalizeIpOrCidr(input) != null;
    }

    /**
     * Tests an address against an exact-IP or CIDR pattern.
     *
     * <p>When the candidate is itself a CIDR value, it must exactly equal the
     * canonical pattern. This keeps administrative operations such as
     * {@code /unipban 192.0.2.0/24} deterministic.</p>
     */
    public static boolean matches(String pattern, String candidate) {
        ParsedNetwork parsedPattern = parseNetwork(pattern, true);
        ParsedNetwork parsedCandidate = parseNetwork(candidate, true);
        if (parsedPattern == null || parsedCandidate == null) return false;

        if (parsedCandidate.cidr()) {
            return parsedPattern.cidr()
                    && parsedPattern.prefix() == parsedCandidate.prefix()
                    && Arrays.equals(parsedPattern.address(), parsedCandidate.address());
        }

        if (parsedPattern.address().length != parsedCandidate.address().length) return false;

        byte[] maskedCandidate = mask(parsedCandidate.address(), parsedPattern.prefix());
        return Arrays.equals(parsedPattern.address(), maskedCandidate);
    }

    /**
     * Returns how specific a stored IP pattern is. Exact addresses score the
     * full address width; CIDR patterns score their prefix length. Larger
     * values are more specific.
     */
    public static int matchSpecificity(String pattern) {
        ParsedNetwork parsed = parseNetwork(pattern, true);
        if (parsed == null) return -1;
        return parsed.cidr() ? parsed.prefix() : parsed.address().length * 8;
    }

    /**
     * Returns whether an address or network is local, private, link-local,
     * multicast, unspecified, or otherwise unsuitable for a public IP ban.
     */
    public static boolean isUnsafeNetwork(String input) {
        ParsedNetwork parsed = parseNetwork(input, true);
        if (parsed == null) return true;

        if (parsed.address().length == 16 && parsed.prefix() >= 96
                && isIpv4Mapped(parsed.address())) {
            String ipv4 = formatAddress(Arrays.copyOfRange(parsed.address(), 12, 16))
                    + "/" + (parsed.prefix() - 96);
            return isUnsafeNetwork(ipv4);
        }
        if (isUnsafeAddress(parsed.address())) return true;
        if (isUnsafeAddress(lastAddress(parsed.address(), parsed.prefix()))) return true;

        // Checking only the two endpoints misses broad ranges whose endpoints
        // are public but which contain an entire private or local network.
        for (String unsafe : UNSAFE_NETWORKS) {
            ParsedNetwork blocked = parseSingleNetwork(unsafe, true);
            if (blocked != null && networksOverlap(parsed, blocked)) return true;
        }
        return false;
    }

    private static boolean networksOverlap(ParsedNetwork first, ParsedNetwork second) {
        if (first.address().length != second.address().length) return false;
        int sharedPrefix = Math.min(first.prefix(), second.prefix());
        for (int bit = 0; bit < sharedPrefix; bit++) {
            int index = bit / 8;
            int mask = 1 << (7 - bit % 8);
            if ((first.address()[index] & mask) != (second.address()[index] & mask)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isIpv4Mapped(byte[] address) {
        if (address.length != 16) return false;
        for (int index = 0; index < 10; index++) {
            if (address[index] != 0) return false;
        }
        return (address[10] & 0xff) == 0xff && (address[11] & 0xff) == 0xff;
    }

    /** Masks an address for staff-facing messages without exposing its host portion. */
    public static String maskIp(String ip) {
        if (ip == null || ip.isBlank()) return "?.?.?.?";

        ParsedNetwork parsed = parseNetwork(ip, true);
        if (parsed == null) return "?.?.?.?";

        byte[] address = parsed.address();
        if (address.length == 4) {
            int first = address[0] & 0xff;
            int second = address[1] & 0xff;
            return first + "." + second + ".*.*";
        }

        int first = ((address[0] & 0xff) << 8) | (address[1] & 0xff);
        int second = ((address[2] & 0xff) << 8) | (address[3] & 0xff);
        return Integer.toHexString(first) + ":" + Integer.toHexString(second) + ":****";
    }

    private static ParsedNetwork parseNetwork(String input, boolean allowCidr) {
        if (input == null) return null;

        for (String candidate : forwardingCandidates(input)) {
            ParsedNetwork parsed = parseSingleNetwork(candidate, allowCidr);
            if (parsed != null) return parsed;
        }
        return null;
    }

    private static ParsedNetwork parseSingleNetwork(String input, boolean allowCidr) {
        if (input == null) return null;
        String value = stripTransport(input.trim());
        if (value == null || value.isEmpty()) return null;

        int slash = value.indexOf('/');
        if (slash >= 0) {
            if (!allowCidr) return null;
            if (value.indexOf('/', slash + 1) >= 0) return null;

            String base = value.substring(0, slash);
            String prefixText = value.substring(slash + 1);
            if (prefixText.isEmpty() || !prefixText.chars().allMatch(Character::isDigit)) return null;

            byte[] address = parseAddress(base);
            if (address == null) return null;

            int maxBits = address.length * 8;
            int prefix;
            try {
                prefix = Integer.parseInt(prefixText);
            } catch (NumberFormatException exception) {
                return null;
            }
            if (prefix < 0 || prefix > maxBits) return null;
            return new ParsedNetwork(mask(address, prefix), prefix, true);
        }

        byte[] address = parseAddress(value);
        if (address == null) return null;
        return new ParsedNetwork(address, address.length * 8, false);
    }

    /** Extracts possible client addresses from X-Forwarded-For/Forwarded values. */
    private static List<String> forwardingCandidates(String input) {
        String value = input.trim();
        String lower = value.toLowerCase(Locale.ROOT);
        List<String> candidates = new ArrayList<>();

        if (lower.startsWith("x-forwarded-for:")) {
            value = value.substring(value.indexOf(':') + 1).trim();
            addCommaSeparated(candidates, value);
            return candidates;
        }

        if (lower.startsWith("forwarded:")) {
            value = value.substring(value.indexOf(':') + 1).trim();
            for (String element : value.split(",")) {
                String trimmed = element.trim();
                int equals = trimmed.indexOf('=');
                if (equals < 0) continue;
                String key = trimmed.substring(0, equals).trim().toLowerCase(Locale.ROOT);
                if ("for".equals(key)) {
                    candidates.add(stripQuotes(trimmed.substring(equals + 1).trim()));
                }
            }
            if (!candidates.isEmpty()) return candidates;
        }

        addCommaSeparated(candidates, value);
        if (candidates.isEmpty()) candidates.add(value);
        return candidates;
    }

    private static void addCommaSeparated(List<String> candidates, String value) {
        for (String element : value.split(",")) {
            String candidate = stripQuotes(element.trim());
            if (!candidate.isEmpty()) candidates.add(candidate);
        }
    }

    private static String stripQuotes(String value) {
        String result = value.trim();
        if (result.length() >= 2 && result.startsWith("\"") && result.endsWith("\"")) {
            result = result.substring(1, result.length() - 1).trim();
        }
        return result;
    }

    /** Removes an optional transport port from a numeric address. */
    private static String stripTransport(String value) {
        if (value.startsWith("[")) {
            int closingBracket = value.indexOf(']');
            if (closingBracket <= 1) return null;
            String address = value.substring(1, closingBracket);
            String remainder = value.substring(closingBracket + 1);
            if (!remainder.isEmpty()) {
                if (!remainder.startsWith(":") || remainder.length() == 1
                        || !remainder.substring(1).chars().allMatch(Character::isDigit)) {
                    return null;
                }
            }
            return address;
        }

        int firstColon = value.indexOf(':');
        int lastColon = value.lastIndexOf(':');
        if (firstColon < 0) return value;

        if (firstColon == lastColon) {
            String address = value.substring(0, firstColon);
            String port = value.substring(firstColon + 1);
            if (!port.isEmpty() && port.chars().allMatch(Character::isDigit) && parseIpv4(address) != null) {
                return address;
            }
            return value;
        }

        // If the complete value is a valid IPv6 address it is not a port suffix.
        if (parseAddress(value) != null) return value;

        String address = value.substring(0, lastColon);
        String port = value.substring(lastColon + 1);
        if (!port.isEmpty() && port.chars().allMatch(Character::isDigit) && parseAddress(address) != null) {
            return address;
        }
        return value;
    }

    private static byte[] parseAddress(String input) {
        if (input == null) return null;
        String value = input.trim();
        if (value.isEmpty()) return null;
        if (value.indexOf(':') >= 0) return parseIpv6(value);
        return parseIpv4(value);
    }

    private static byte[] parseIpv4(String input) {
        String value = input.trim();
        String[] parts = value.split("\\.", -1);
        if (parts.length != 4) return null;

        byte[] result = new byte[4];
        for (int index = 0; index < parts.length; index++) {
            String part = parts[index];
            if (part.isEmpty() || part.length() > 3 || !part.chars().allMatch(Character::isDigit)) {
                return null;
            }
            int number;
            try {
                number = Integer.parseInt(part);
            } catch (NumberFormatException exception) {
                return null;
            }
            if (number < 0 || number > 255) return null;
            result[index] = (byte) number;
        }
        return result;
    }

    private static byte[] parseIpv6(String input) {
        String value = input.trim();
        int zone = value.indexOf('%');
        if (zone >= 0) value = value.substring(0, zone);
        if (value.isEmpty() || !value.matches("[0-9A-Fa-f:.]+")) return null;

        int lastColon = value.lastIndexOf(':');
        String tail = value.substring(lastColon + 1);
        if (tail.indexOf('.') >= 0) {
            byte[] embeddedIpv4 = parseIpv4(tail);
            if (embeddedIpv4 == null) return null;
            int first = ((embeddedIpv4[0] & 0xff) << 8) | (embeddedIpv4[1] & 0xff);
            int second = ((embeddedIpv4[2] & 0xff) << 8) | (embeddedIpv4[3] & 0xff);
            value = value.substring(0, lastColon + 1)
                    + Integer.toHexString(first) + ":" + Integer.toHexString(second);
        }

        int compression = value.indexOf("::");
        if (compression >= 0 && value.indexOf("::", compression + 1) >= 0) return null;

        String leftText = compression >= 0 ? value.substring(0, compression) : value;
        String rightText = compression >= 0 ? value.substring(compression + 2) : "";
        String[] leftParts = leftText.isEmpty() ? new String[0] : leftText.split(":", -1);
        String[] rightParts = rightText.isEmpty() ? new String[0] : rightText.split(":", -1);

        int explicitGroups = leftParts.length + rightParts.length;
        if (explicitGroups > 8 || (compression < 0 && explicitGroups != 8)) return null;
        if (compression >= 0 && explicitGroups >= 8) return null;

        int[] groups = new int[8];
        int groupIndex = 0;
        for (String part : leftParts) {
            Integer parsed = parseIpv6Group(part);
            if (parsed == null) return null;
            groups[groupIndex++] = parsed;
        }

        int zeros = 8 - explicitGroups;
        groupIndex += zeros;
        for (String part : rightParts) {
            Integer parsed = parseIpv6Group(part);
            if (parsed == null) return null;
            groups[groupIndex++] = parsed;
        }

        byte[] result = new byte[16];
        for (int index = 0; index < groups.length; index++) {
            result[index * 2] = (byte) (groups[index] >>> 8);
            result[index * 2 + 1] = (byte) groups[index];
        }
        return result;
    }

    private static Integer parseIpv6Group(String value) {
        if (value == null || value.isEmpty() || value.length() > 4) return null;
        if (!value.chars().allMatch(character -> Character.digit(character, 16) >= 0)) return null;
        try {
            return Integer.parseInt(value, 16);
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private static byte[] mask(byte[] address, int prefix) {
        byte[] result = address.clone();
        int completeBytes = prefix / 8;
        int remainingBits = prefix % 8;

        if (remainingBits == 0) {
            for (int index = completeBytes; index < result.length; index++) result[index] = 0;
            return result;
        }

        if (completeBytes < result.length) {
            int mask = 0xff << (8 - remainingBits);
            result[completeBytes] = (byte) (result[completeBytes] & mask);
            completeBytes++;
        }
        for (int index = completeBytes; index < result.length; index++) result[index] = 0;
        return result;
    }

    private static byte[] lastAddress(byte[] networkAddress, int prefix) {
        byte[] result = networkAddress.clone();
        int completeBytes = prefix / 8;
        int remainingBits = prefix % 8;
        if (remainingBits != 0 && completeBytes < result.length) {
            int hostMask = (1 << (8 - remainingBits)) - 1;
            result[completeBytes] = (byte) (result[completeBytes] | hostMask);
            completeBytes++;
        }
        for (int index = completeBytes; index < result.length; index++) result[index] = (byte) 0xff;
        return result;
    }

    private static String formatAddress(byte[] address) {
        if (address.length == 4) {
            return (address[0] & 0xff) + "." + (address[1] & 0xff) + "."
                    + (address[2] & 0xff) + "." + (address[3] & 0xff);
        }
        if (address.length != 16) return null;

        boolean mappedIpv4 = true;
        for (int index = 0; index < 10; index++) {
            if (address[index] != 0) {
                mappedIpv4 = false;
                break;
            }
        }
        if (mappedIpv4 && (address[10] & 0xff) == 0xff && (address[11] & 0xff) == 0xff) {
            return "::ffff:" + (address[12] & 0xff) + "." + (address[13] & 0xff) + "."
                    + (address[14] & 0xff) + "." + (address[15] & 0xff);
        }

        int[] groups = new int[8];
        for (int index = 0; index < groups.length; index++) {
            groups[index] = ((address[index * 2] & 0xff) << 8) | (address[index * 2 + 1] & 0xff);
        }

        int bestStart = -1;
        int bestLength = 0;
        int index = 0;
        while (index < groups.length) {
            if (groups[index] != 0) {
                index++;
                continue;
            }
            int start = index;
            while (index < groups.length && groups[index] == 0) index++;
            int length = index - start;
            if (length > bestLength) {
                bestStart = start;
                bestLength = length;
            }
        }

        if (bestLength < 2) {
            StringBuilder result = new StringBuilder();
            for (int group = 0; group < groups.length; group++) {
                if (group > 0) result.append(':');
                result.append(Integer.toHexString(groups[group]));
            }
            return result.toString();
        }

        StringBuilder left = new StringBuilder();
        for (int group = 0; group < bestStart; group++) {
            if (group > 0) left.append(':');
            left.append(Integer.toHexString(groups[group]));
        }

        StringBuilder right = new StringBuilder();
        for (int group = bestStart + bestLength; group < groups.length; group++) {
            if (right.length() > 0) right.append(':');
            right.append(Integer.toHexString(groups[group]));
        }

        return left + "::" + right;
    }

    private static boolean isUnsafeAddress(byte[] address) {
        if (address.length == 4) {
            int first = address[0] & 0xff;
            int second = address[1] & 0xff;
            return first == 0
                    || first == 127
                    || first == 10
                    || (first == 172 && second >= 16 && second <= 31)
                    || (first == 192 && second == 168)
                    || (first == 169 && second == 254)
                    || (first == 100 && second >= 64 && second <= 127)
                    || first >= 224;
        }

        if (address.length != 16) return true;

        boolean mappedIpv4 = true;
        for (int index = 0; index < 10; index++) {
            if (address[index] != 0) {
                mappedIpv4 = false;
                break;
            }
        }
        if (mappedIpv4 && (address[10] & 0xff) == 0xff && (address[11] & 0xff) == 0xff) {
            return isUnsafeAddress(Arrays.copyOfRange(address, 12, 16));
        }

        boolean allZero = true;
        for (byte value : address) {
            if (value != 0) {
                allZero = false;
                break;
            }
        }
        if (allZero) return true;

        if (address[15] == 1 && Arrays.equals(Arrays.copyOf(address, 15), new byte[15])) return true;
        if ((address[0] & 0xfe) == 0xfc) return true;
        if ((address[0] & 0xff) == 0xfe && (address[1] & 0xc0) == 0x80) return true;
        return (address[0] & 0xff) == 0xff;
    }

    private record ParsedNetwork(byte[] address, int prefix, boolean cidr) {}
}
