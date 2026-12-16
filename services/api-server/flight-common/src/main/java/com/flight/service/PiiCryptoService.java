package com.flight.service;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;

/**
 * Application-layer PII encryption service using deterministic AES-256-GCM.
 *
 * <p>The same plaintext always produces the same ciphertext so that equality
 * queries (e.g. lookup by phone or email) continue to work at the database
 * layer. Ciphertext values are prefixed with {@code enc:} so the application
 * can distinguish encrypted values from legacy plaintext during migrations.</p>
 *
 * <p><strong>Security note:</strong> deterministic encryption intentionally
 * leaks equality of plaintexts. This is a trade-off to support existing unique
 * indexes and lookup queries without introducing separate hash columns. Random
 * IVs are not used here; the IV is deterministically derived from the plaintext.
 * Production deployments should rotate the key periodically and store it in a
 * KMS or vault.</p>
 */
@Service
public class PiiCryptoService {

    private static final String ALGORITHM = "AES/GCM/NoPadding";
    private static final String KEY_ALGORITHM = "AES";
    private static final int GCM_IV_LENGTH = 12;
    private static final int GCM_TAG_LENGTH = 16;
    private static final int AES_KEY_LENGTH = 32;
    private static final int BITS_PER_BYTE = 8;
    private static final String CIPHERTEXT_PREFIX = "enc:";
    private static final String DEV_KEY_SEED =
            "flight-booking-pii-dev-key-seed-do-not-use-in-production";

    @Value("${PII_ENCRYPTION_KEY:}")
    private String configuredKey;

    private SecretKeySpec secretKey;

    /**
     * Initialise the AES key from the configured environment variable, or
     * fall back to a deterministic dev key when running in dev without a key.
     */
    @PostConstruct
    public void init() {
        String key = configuredKey;
        if (key == null || key.isBlank()) {
            key = deriveDevKey();
        }
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
        if (keyBytes.length < AES_KEY_LENGTH) {
            throw new IllegalStateException(
                    "PII_ENCRYPTION_KEY must be at least " + AES_KEY_LENGTH + " bytes");
        }
        byte[] aesKey = Arrays.copyOf(keyBytes, AES_KEY_LENGTH);
        this.secretKey = new SecretKeySpec(aesKey, KEY_ALGORITHM);
    }

    private String deriveDevKey() {
        byte[] hash = sha256(DEV_KEY_SEED.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(hash);
    }

    /**
     * Encrypt a plaintext value. Null/blank values are returned unchanged.
     * Values that already carry the {@code enc:} prefix are returned unchanged
     * to avoid double encryption.
     */
    public String encrypt(String plaintext) {
        if (plaintext == null || plaintext.isBlank()) {
            return plaintext;
        }
        if (isEncrypted(plaintext)) {
            return plaintext;
        }
        try {
            byte[] iv = deriveIv(plaintext);
            Cipher cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, new GCMParameterSpec(GCM_TAG_LENGTH * BITS_PER_BYTE, iv));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));

            ByteBuffer buffer = ByteBuffer.allocate(iv.length + ciphertext.length);
            buffer.put(iv);
            buffer.put(ciphertext);
            return CIPHERTEXT_PREFIX + Base64.getEncoder().encodeToString(buffer.array());
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("Failed to encrypt PII value", e);
        }
    }

    /**
     * Decrypt a ciphertext value. Null/blank values are returned unchanged.
     * Values without the {@code enc:} prefix are treated as plaintext and
     * returned unchanged.
     */
    public String decrypt(String ciphertext) {
        if (ciphertext == null || ciphertext.isBlank()) {
            return ciphertext;
        }
        if (!isEncrypted(ciphertext)) {
            return ciphertext;
        }
        try {
            String base64 = ciphertext.substring(CIPHERTEXT_PREFIX.length());
            byte[] combined = Base64.getDecoder().decode(base64);
            ByteBuffer buffer = ByteBuffer.wrap(combined);

            byte[] iv = new byte[GCM_IV_LENGTH];
            buffer.get(iv);
            byte[] encrypted = new byte[buffer.remaining()];
            buffer.get(encrypted);

            Cipher cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(Cipher.DECRYPT_MODE, secretKey, new GCMParameterSpec(GCM_TAG_LENGTH * BITS_PER_BYTE, iv));
            byte[] plaintext = cipher.doFinal(encrypted);
            return new String(plaintext, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("Failed to decrypt PII value", e);
        }
    }

    /**
     * Return true if the value appears to already be encrypted.
     */
    public boolean isEncrypted(String value) {
        return value != null && value.startsWith(CIPHERTEXT_PREFIX);
    }

    private byte[] deriveIv(String plaintext) {
        return Arrays.copyOf(sha256(plaintext.getBytes(StandardCharsets.UTF_8)), GCM_IV_LENGTH);
    }

    private byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }
}
