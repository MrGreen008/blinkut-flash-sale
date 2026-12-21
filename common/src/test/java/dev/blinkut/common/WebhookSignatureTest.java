package dev.blinkut.common;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class WebhookSignatureTest {
    @Test
    void signsTimestampDotAndExactBody() throws Exception {
        String secret = UUID.randomUUID().toString();
        var signature = new WebhookSignature(secret);
        String json = "{ \"text\": \"₹\" }\n";
        var mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(secret.getBytes(UTF_8), "HmacSHA256"));
        String expected = "t=123,v1=" + HexFormat.of().formatHex(mac.doFinal(("123." + json).getBytes(UTF_8)));
        assertEquals(expected, signature.sign(123, json.getBytes(UTF_8)));
        assertTrue(signature.verify(expected, json.getBytes(UTF_8)));
        assertFalse(signature.verify(expected, json.trim().getBytes(UTF_8)));
        assertFalse(signature.verify(expected.replace("t=123", "t=124"), json.getBytes(UTF_8)));
        assertFalse(signature.verify(null, json.getBytes(UTF_8)));
        assertFalse(signature.verify("t=123,v1=bad", json.getBytes(UTF_8)));
    }
}
