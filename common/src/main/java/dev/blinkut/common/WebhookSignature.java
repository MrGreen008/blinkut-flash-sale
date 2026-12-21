package dev.blinkut.common;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public final class WebhookSignature {
    private static final Pattern HEADER = Pattern.compile("t=([0-9]+),v1=([0-9a-fA-F]{64})");
    private final SecretKeySpec key;

    public WebhookSignature(String secret) {
        if (secret.isBlank()) throw new IllegalArgumentException("Missing webhook secret");
        key = new SecretKeySpec(secret.getBytes(UTF_8), "HmacSHA256");
    }

    public String sign(long seconds, byte[] body) {
        return "t=" + seconds + ",v1=" + HexFormat.of().formatHex(digest(Long.toString(seconds), body));
    }

    public boolean verify(String header, byte[] body) {
        if (header == null) return false;
        var match = HEADER.matcher(header);
        return match.matches() && MessageDigest.isEqual(
                digest(match.group(1), body), HexFormat.of().parseHex(match.group(2)));
    }

    private byte[] digest(String timestamp, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            mac.update((timestamp + ".").getBytes(UTF_8));
            return mac.doFinal(body);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
