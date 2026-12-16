package io.github.dimipaun.besh.http.protocol.request;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Stateless confirm tokens (F17, F44): {@code base64url(expiryMillis || HMAC-SHA256)} over the user, script,
 * {@code Var}, {@code Set} and {@code File} values and the expiry, under the host's key. A request that
 * is identical in parsed values verifies until the expiry; any other input, or a bad token, does not.
 */
final class ConfirmToken {
    static final long TTL_MILLIS = 60_000;
    private static final int MAC_LEN = 32;
    private static final int MAX_TOKEN = 128;

    private final byte[] key;
    private final Clock clock;

    ConfirmToken(byte[] key, Clock clock) {
        this.key = key.clone();
        this.clock = clock;
    }

    String mint(String user, String script, Map<String, Object> vars, Map<String, String> files, Set<String> flags) {
        long expiry = clock.millis() + TTL_MILLIS;
        byte[] mac = mac(expiry, user, script, vars, files, flags);
        byte[] raw = ByteBuffer.allocate(8 + MAC_LEN).putLong(expiry).put(mac).array();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    /** Returns true only for an unexpired token minted by this key for exactly these values. */
    boolean verify(String token, String user, String script, Map<String, Object> vars, Map<String, String> files,
            Set<String> flags) {
        if (token == null || token.length() > MAX_TOKEN) {
            return false;
        }
        byte[] raw;
        try {
            raw = Base64.getUrlDecoder().decode(token);
        } catch (IllegalArgumentException e) {
            return false;
        }
        if (raw.length != 8 + MAC_LEN) {
            return false;
        }
        long expiry = ByteBuffer.wrap(raw).getLong();
        byte[] given = new byte[MAC_LEN];
        System.arraycopy(raw, 8, given, 0, MAC_LEN);
        boolean same = MessageDigest.isEqual(given, mac(expiry, user, script, vars, files, flags)); // constant time
        return same && clock.millis() < expiry;
    }

    private byte[] mac(long expiry, String user, String script, Map<String, Object> vars, Map<String, String> files,
            Set<String> flags) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(key, "HmacSHA256"));
            return m.doFinal(canonical(expiry, user, script, vars, files, flags));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC unavailable");
        }
    }

    /** Length-prefixed fields in a fixed order, so no two different requests share bytes. */
    static byte[] canonical(long expiry, String user, String script, Map<String, Object> vars,
            Map<String, String> files, Set<String> flags) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            str(out, "besh-confirm-v1");
            out.writeLong(expiry);
            str(out, user);
            str(out, script);
            value(out, new TreeMap<>(vars));
            value(out, new TreeMap<>(files));
            value(out, new ArrayList<>(new TreeSet<>(flags)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    private static void str(DataOutputStream out, String s) throws IOException {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        out.writeInt(b.length);
        out.write(b);
    }

    @SuppressWarnings("unchecked")
    private static void value(DataOutputStream out, Object v) throws IOException {
        switch (v) {
            case null -> out.writeByte('z');
            case String s -> {
                out.writeByte('s');
                str(out, s);
            }
            case Boolean b -> out.writeByte(b ? 't' : 'f');
            case Number n -> { // by exact decimal value, ignoring trailing zeros: 1.0 equals 1
                out.writeByte('n');
                str(out, new BigDecimal(n.toString()).stripTrailingZeros().toString());
            }
            case Map<?, ?> m -> {
                out.writeByte('m');
                out.writeInt(m.size());
                for (Map.Entry<String, ?> e : new TreeMap<>((Map<String, ?>) m).entrySet()) { // keys are Strings
                    str(out, e.getKey());
                    value(out, e.getValue());
                }
            }
            case List<?> l -> {
                out.writeByte('l');
                out.writeInt(l.size());
                for (Object o : l) {
                    value(out, o);
                }
            }
            default -> throw new IllegalArgumentException("unsupported value type");
        }
    }
}
