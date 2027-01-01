package com.example.platform.shared.digest;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ContentDigestTest {
    private static final String SHA256_HEX = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
    @Test void sha256_canonicalization() {
        ContentDigest d1 = ContentDigest.sha256(SHA256_HEX.toUpperCase());
        ContentDigest d2 = ContentDigest.sha256(SHA256_HEX.toLowerCase());
        assertEquals(d1.canonicalValue(), d2.canonicalValue());
        assertTrue(d1.matches(d2));
    }
    @Test void sha256_validLength() {
        ContentDigest digest = ContentDigest.sha256(SHA256_HEX);
        assertEquals(64, digest.canonicalValue().length());
    }
    @Test void sha256_rejectsInvalidHex() {
        assertThrows(IllegalArgumentException.class, () -> ContentDigest.sha256("ZZZZ" + SHA256_HEX.substring(4)));
    }
    @Test void sha256_rejectsWrongLength() {
        assertThrows(IllegalArgumentException.class, () -> ContentDigest.sha256("abc123"));
    }
    @Test void digest_matchesSameContent() {
        ContentDigest d1 = ContentDigest.sha256(SHA256_HEX);
        ContentDigest d2 = ContentDigest.sha256(SHA256_HEX);
        assertTrue(d1.matches(d2));
    }
    @Test void digest_doesNotMatchDifferentContent() {
        ContentDigest d1 = ContentDigest.sha256(SHA256_HEX);
        ContentDigest d2 = ContentDigest.sha256("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertNotEquals(d1.canonicalValue(), d2.canonicalValue());
        assertFalse(d1.matches(d2));
        assertFalse(d2.matches(d1));
    }
}
