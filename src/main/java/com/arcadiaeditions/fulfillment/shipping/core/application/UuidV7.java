package com.arcadiaeditions.fulfillment.shipping.core.application;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.UUID;

/** Minimal UUIDv7 (RFC 9562): 48-bit unix millis, version 7, variant 2, 74 random bits. */
final class UuidV7 {

    private static final SecureRandom RANDOM = new SecureRandom();

    private UuidV7() {}

    static UUID generate(Instant now) {
        long millis = now.toEpochMilli();
        long msb = (millis << 16) | 0x7000L | (RANDOM.nextLong() & 0x0FFFL);
        long lsb = (RANDOM.nextLong() & 0x3FFFFFFFFFFFFFFFL) | 0x8000000000000000L;
        return new UUID(msb, lsb);
    }
}
