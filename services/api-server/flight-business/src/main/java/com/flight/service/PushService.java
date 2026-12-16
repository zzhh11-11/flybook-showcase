package com.flight.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.InvalidAlgorithmParameterException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.InvalidKeySpecException;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Push notification service using the Web Push Protocol (RFC 8291 + RFC 8292).
 * <p>
 * Stores subscriptions in Redis with expiration for horizontal scaling
 * and persistence across server restarts.
 */
@Slf4j
@Service
public class PushService {

    private static final String CURVE = "secp256r1";
    private static final String HMAC_SHA256 = "HmacSHA256";
    private static final String ECDH = "ECDH";
    private static final String AES_GCM_NO_PADDING = "AES/GCM/NoPadding";
    private static final String PUSH_SUBSCRIPTION_KEY_PREFIX = "push:subscription:";
    private static final String PUSH_SUBSCRIPTION_SET_KEY = "push:subscriptions:all";
    private static final long SUBSCRIPTION_EXPIRE_DAYS = 30;
    private static final int CONNECT_TIMEOUT_SECONDS = 10;
    private static final int PUBLIC_KEY_PREFIX_LENGTH = 20;
    private static final int HTTP_STATUS_GONE = 410;
    private static final int HTTP_STATUS_NOT_FOUND = 404;
    private static final int CEK_LENGTH_BYTES = 16;
    private static final int NONCE_LENGTH_BYTES = 12;
    private static final int GCM_TAG_LENGTH_BITS = 128;
    private static final int SALT_LENGTH_BYTES = 16;
    private static final int RECORD_SIZE_FIELD_BYTES = 4;
    private static final int RECORD_SIZE = 4096;
    private static final int EC_PUBLIC_KEY_LENGTH = 65;
    private static final int JWT_EXPIRY_SECONDS = 86400;
    private static final byte EC_UNCOMPRESSED_PREFIX = 0x04;
    private static final int EC_COORDINATE_LENGTH_BYTES = 32;
    private static final int DER_RAW_SIGNATURE_LENGTH = 64;
    private static final byte DER_SEQUENCE_TAG = 0x30;
    private static final int DER_R_LENGTH_INDEX = 3;
    private static final int DER_R_START_INDEX = 4;

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public PushService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS))
            .build();

    // VAPID key pair (generated at startup — persist for production)
    private KeyPair vapidKeyPair;
    private String vapidPublicKeyBase64;
    private java.security.spec.ECParameterSpec ecSpec;

    @Value("${VAPID_SUBJECT:mailto:admin@example.com}")
    private String vapidSubject;

    @PostConstruct
    public void init() {
        try {
            KeyPairGenerator kg = KeyPairGenerator.getInstance("EC");
            kg.initialize(new ECGenParameterSpec(CURVE));
            vapidKeyPair = kg.generateKeyPair();
            ecSpec = ((ECPublicKey) vapidKeyPair.getPublic()).getParams();

            ECPublicKey pub = (ECPublicKey) vapidKeyPair.getPublic();
            byte[] encoded = toUncompressedPoint(pub);
            vapidPublicKeyBase64 = base64UrlEncode(encoded);

            log.info("VAPID key pair generated (public key prefix: {})",
                    vapidPublicKeyBase64.substring(0, Math.min(PUBLIC_KEY_PREFIX_LENGTH, vapidPublicKeyBase64.length())) + "...");
        } catch (NoSuchAlgorithmException | InvalidAlgorithmParameterException e) {
            log.error("Failed to generate VAPID key pair", e);
            throw new IllegalStateException("VAPID initialization failed", e);
        }
    }

    // ---------------------------------------------------------------
    // Subscription management
    // ---------------------------------------------------------------

    public void subscribe(Long userId, PushSubscription sub) {
        try {
            String key = PUSH_SUBSCRIPTION_KEY_PREFIX + userId;
            String json = objectMapper.writeValueAsString(sub);
            redisTemplate.opsForValue().set(key, json, SUBSCRIPTION_EXPIRE_DAYS, TimeUnit.DAYS);
            redisTemplate.opsForSet().add(PUSH_SUBSCRIPTION_SET_KEY, String.valueOf(userId));
            log.info("Push subscription saved for userId={}", userId);
        } catch (JsonProcessingException e) {
            log.error("Failed to serialize push subscription for userId={}", userId, e);
        }
    }

    public void unsubscribe(Long userId) {
        String key = PUSH_SUBSCRIPTION_KEY_PREFIX + userId;
        redisTemplate.delete(key);
        redisTemplate.opsForSet().remove(PUSH_SUBSCRIPTION_SET_KEY, String.valueOf(userId));
        log.info("Push subscription removed for userId={}", userId);
    }

    public String getVapidPublicKey() {
        return vapidPublicKeyBase64;
    }

    private PushSubscription getSubscription(Long userId) {
        try {
            String key = PUSH_SUBSCRIPTION_KEY_PREFIX + userId;
            String json = redisTemplate.opsForValue().get(key);
            if (json == null) {
                return null;
            }
            return objectMapper.readValue(json, PushSubscription.class);
        } catch (JsonProcessingException e) {
            log.error("Failed to deserialize push subscription for userId={}", userId, e);
            return null;
        }
    }

    private Set<Long> getAllSubscriptionUserIds() {
        Set<String> ids = redisTemplate.opsForSet().members(PUSH_SUBSCRIPTION_SET_KEY);
        if (ids == null) {
            return Collections.emptySet();
        }
        Set<Long> userIds = new HashSet<>();
        for (String id : ids) {
            try {
                userIds.add(Long.parseLong(id));
            } catch (NumberFormatException e) {
                log.warn("Invalid userId in subscription set: {}", id);
            }
        }
        return userIds;
    }

    // ---------------------------------------------------------------
    // Sending
    // ---------------------------------------------------------------

    /**
     * Send a push notification to a specific user.
     */
    public void sendPush(Long userId, String title, String body) {
        PushSubscription sub = getSubscription(userId);
        if (sub == null) {
            log.debug("No push subscription for userId={}, skipping push", userId);
            return;
        }
        sendPush(sub, title, body);
    }

    private void sendPush(PushSubscription sub, String title, String body) {
        try {
            String payloadJson = objectMapper.writeValueAsString(Map.of(
                    "title", title,
                    "body", body,
                    "icon", "/icon-192.png",
                    "badge", "/icon-72.png"
            ));

            // Encrypt payload per RFC 8291
            byte[] encryptedPayload = encryptPayload(payloadJson, sub);

            // Generate VAPID JWT per RFC 8292
            URI endpointUri = URI.create(sub.endpoint());
            String vapidJwt = generateVapidJwt(endpointUri);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(endpointUri)
                    .header("Content-Type", "application/octet-stream")
                    .header("Content-Encoding", "aes128gcm")
                    .header("TTL", "86400")
                    .header("Authorization", "vapid t=" + vapidJwt + ", k=" + vapidPublicKeyBase64)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(encryptedPayload))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            log.info("Push sent to {} — status {}: {}", sub.endpoint(), response.statusCode(), response.body());

            // Handle stale subscriptions (410 Gone / 404)
            // Note: automatic removal requires endpoint->userId reverse lookup which is not currently implemented
            // Admin or user-initiated unsubscribe will handle cleanup
            if (response.statusCode() == HTTP_STATUS_GONE || response.statusCode() == HTTP_STATUS_NOT_FOUND) {
                log.warn("Push subscription expired for endpoint={}, user should unsubscribe manually", sub.endpoint());
            }
        } catch (Exception e) {
            log.error("Failed to send push to {}: {}", sub.endpoint(), e.getMessage(), e);
        }
    }

    /**
     * Broadcast a push notification to all subscribed users.
     */
    public void broadcastPush(String title, String body) {
        Set<Long> userIds = getAllSubscriptionUserIds();
        if (userIds.isEmpty()) {
            log.debug("No push subscriptions, skipping broadcast");
            return;
        }
        for (Long userId : userIds) {
            try {
                sendPush(userId, title, body);
            } catch (Exception e) {
                log.warn("Broadcast push failed for userId={}: {}", userId, e.getMessage());
            }
        }
    }

    // ---------------------------------------------------------------
    // RFC 8291 — Message Encryption (aes128gcm)
    // ---------------------------------------------------------------

    private byte[] encryptPayload(String payload, PushSubscription sub) throws Exception {
        byte[] plaintext = payload.getBytes(StandardCharsets.UTF_8);

        // Generate per-message ECDH key pair
        KeyPairGenerator kg = KeyPairGenerator.getInstance("EC");
        kg.initialize(new ECGenParameterSpec(CURVE));
        KeyPair localKeyPair = kg.generateKeyPair();

        ECPublicKey localPub = (ECPublicKey) localKeyPair.getPublic();
        ECPublicKey remotePub = decodeUserPublicKey(sub.p256dh());
        byte[] authSecret = base64UrlDecode(sub.auth());

        // ECDH shared secret
        KeyAgreement ka = KeyAgreement.getInstance(ECDH);
        ka.init(localKeyPair.getPrivate());
        ka.doPhase(remotePub, true);
        byte[] sharedSecret = ka.generateSecret();

        // PRK = HKDF-Extract(salt=auth_secret, IKM=shared_secret)
        //       = HMAC-SHA-256(auth_secret, shared_secret)
        byte[] prk = hmacSha256(authSecret, sharedSecret);

        // CEK = first 16 bytes of HMAC-SHA-256(PRK, "Content-Encoding: aes128gcm\0" || 0x01)
        byte[] cekInfo = concat("Content-Encoding: aes128gcm".getBytes(StandardCharsets.US_ASCII), (byte) 0x00);
        byte[] cekFull = hmacSha256(prk, concat(cekInfo, (byte) 0x01));
        byte[] cek = Arrays.copyOf(cekFull, CEK_LENGTH_BYTES);

        // NONCE = first 12 bytes of HMAC-SHA-256(PRK, "Content-Encoding: nonce\0" || 0x01)
        byte[] nonceInfo = concat("Content-Encoding: nonce".getBytes(StandardCharsets.US_ASCII), (byte) 0x00);
        byte[] nonceFull = hmacSha256(prk, concat(nonceInfo, (byte) 0x01));
        byte[] nonce = Arrays.copyOf(nonceFull, NONCE_LENGTH_BYTES);

        // AES-128-GCM encrypt
        Cipher cipher = Cipher.getInstance(AES_GCM_NO_PADDING);
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(cek, "AES"),
                new GCMParameterSpec(GCM_TAG_LENGTH_BITS, nonce));
        byte[] ciphertext = cipher.doFinal(plaintext);

        // Build the encrypted message body:
        // [salt (16)] [record_size (4) = 4096] [keyid_len (1) = 65] [local_public_key (65)] [ciphertext]
        byte[] randomSalt = new byte[SALT_LENGTH_BYTES];
        SecureRandom.getInstanceStrong().nextBytes(randomSalt);

        byte[] localPubBytes = toUncompressedPoint(localPub);

        ByteBuffer bb = ByteBuffer.allocate(SALT_LENGTH_BYTES + RECORD_SIZE_FIELD_BYTES + 1
                + EC_PUBLIC_KEY_LENGTH + ciphertext.length);
        bb.put(randomSalt);
        bb.putInt(RECORD_SIZE);
        bb.put((byte) EC_PUBLIC_KEY_LENGTH);
        bb.put(localPubBytes);
        bb.put(ciphertext);

        return bb.array();
    }

    // ---------------------------------------------------------------
    // RFC 8292 — VAPID JWT
    // ---------------------------------------------------------------

    private String generateVapidJwt(URI endpoint) throws Exception {
        // JWT header: {"typ":"JWT","alg":"ES256"}
        String headerJson = objectMapper.writeValueAsString(Map.of(
                "typ", "JWT",
                "alg", "ES256"
        ));
        String headerB64 = base64UrlEncode(headerJson.getBytes(StandardCharsets.UTF_8));

        // JWT payload: {"aud":"<origin>","exp":<timestamp>,"sub":"<mailto>"}
        String origin = endpoint.getScheme() + "://" + endpoint.getHost();
        long now = Instant.now().getEpochSecond();
        String payloadJson = objectMapper.writeValueAsString(Map.of(
                "aud", origin,
                "exp", now + JWT_EXPIRY_SECONDS,
                "sub", vapidSubject
        ));
        String payloadB64 = base64UrlEncode(payloadJson.getBytes(StandardCharsets.UTF_8));

        // Sign with ES256 (ECDSA with SHA-256)
        String signingInput = headerB64 + "." + payloadB64;
        Signature sig = Signature.getInstance("SHA256withECDSA");
        sig.initSign(vapidKeyPair.getPrivate());
        sig.update(signingInput.getBytes(StandardCharsets.US_ASCII));
        byte[] signatureBytes = sig.sign();

        // Convert DER-encoded signature to raw r||s (fixed 64 bytes)
        byte[] rawSig = derToRaw(signatureBytes);
        String sigB64 = base64UrlEncode(rawSig);

        return signingInput + "." + sigB64;
    }

    // ---------------------------------------------------------------
    // Helpers — HMAC
    // ---------------------------------------------------------------

    private byte[] hmacSha256(byte[] key, byte[] data) throws Exception {
        Mac mac = Mac.getInstance(HMAC_SHA256);
        mac.init(new SecretKeySpec(key, HMAC_SHA256));
        return mac.doFinal(data);
    }

    // ---------------------------------------------------------------
    // Helpers — EC keys
    // ---------------------------------------------------------------

    /**
     * Decode a URL-safe base64 user public key into an ECPublicKey.
     * The key is in uncompressed format (65 bytes: 0x04 || x || y).
     */
    private ECPublicKey decodeUserPublicKey(String base64Key) throws Exception {
        byte[] keyBytes = base64UrlDecode(base64Key);
        return bytesToECPublicKey(keyBytes);
    }

    private ECPublicKey bytesToECPublicKey(byte[] keyBytes)
            throws NoSuchAlgorithmException, InvalidKeySpecException {
        if (keyBytes[0] != EC_UNCOMPRESSED_PREFIX) {
            throw new IllegalArgumentException("Only uncompressed EC points (0x04 prefix) are supported");
        }
        int coordLen = (keyBytes.length - 1) / 2;
        byte[] x = Arrays.copyOfRange(keyBytes, 1, 1 + coordLen);
        byte[] y = Arrays.copyOfRange(keyBytes, 1 + coordLen, keyBytes.length);

        KeyFactory kf = KeyFactory.getInstance("EC");
        return (ECPublicKey) kf.generatePublic(
                new ECPublicKeySpec(
                        new ECPoint(new java.math.BigInteger(1, x),
                                new java.math.BigInteger(1, y)),
                        ecSpec));
    }

    /**
     * Convert an ECPublicKey to uncompressed point encoding (65 bytes: 0x04 || x || y).
     */
    private byte[] toUncompressedPoint(ECPublicKey pub) {
        ECPoint point = pub.getW();
        byte[] x = toFixedLengthByteArray(point.getAffineX().toByteArray(), EC_COORDINATE_LENGTH_BYTES);
        byte[] y = toFixedLengthByteArray(point.getAffineY().toByteArray(), EC_COORDINATE_LENGTH_BYTES);
        ByteBuffer bb = ByteBuffer.allocate(EC_PUBLIC_KEY_LENGTH);
        bb.put(EC_UNCOMPRESSED_PREFIX);
        bb.put(x);
        bb.put(y);
        return bb.array();
    }

    /**
     * Pad or truncate a byte array to the given length (MSB-aligned).
     */
    private byte[] toFixedLengthByteArray(byte[] input, int length) {
        if (input.length == length) {
            return input;
        }
        if (input.length > length) {
            return Arrays.copyOfRange(input, input.length - length, input.length);
        }
        byte[] padded = new byte[length];
        System.arraycopy(input, 0, padded, length - input.length, input.length);
        return padded;
    }

    /**
     * Convert DER-encoded ECDSA signature to raw r || s (fixed 64 bytes).
     * DER structure: 0x30 [totalLen] 0x02 [rLen] [rBytes] 0x02 [sLen] [sBytes]
     */
    private byte[] derToRaw(byte[] der) {
        if (der[0] != DER_SEQUENCE_TAG) {
            throw new IllegalArgumentException("Invalid DER signature");
        }
        int rlength = der[DER_R_LENGTH_INDEX];
        byte[] r = Arrays.copyOfRange(der, DER_R_START_INDEX, DER_R_START_INDEX + rlength);
        int soffset = DER_R_START_INDEX + rlength;
        if (der[soffset] != 0x02) {
            throw new IllegalArgumentException("Invalid DER signature");
        }
        int slength = der[soffset + 1];
        byte[] s = Arrays.copyOfRange(der, soffset + 2, soffset + 2 + slength);

        ByteBuffer bb = ByteBuffer.allocate(DER_RAW_SIGNATURE_LENGTH);
        bb.put(toFixedLengthByteArray(r, EC_COORDINATE_LENGTH_BYTES));
        bb.put(toFixedLengthByteArray(s, EC_COORDINATE_LENGTH_BYTES));
        return bb.array();
    }

    // ---------------------------------------------------------------
    // Helpers — Base64 URL-safe encoding
    // ---------------------------------------------------------------

    private static String base64UrlEncode(byte[] data) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
    }

    private static byte[] base64UrlDecode(String encoded) {
        return Base64.getUrlDecoder().decode(encoded);
    }

    // ---------------------------------------------------------------
    // Helpers — byte array utilities
    // ---------------------------------------------------------------

    private static byte[] concat(byte[] a, byte b) {
        ByteBuffer bb = ByteBuffer.allocate(a.length + 1);
        bb.put(a);
        bb.put(b);
        return bb.array();
    }

    // ---------------------------------------------------------------
    // Inner types
    // ---------------------------------------------------------------

    /**
     * A Web Push subscription as received from the browser's PushManager.subscribe().
     * Fields match the output of pushSubscription.toJSON() in the browser.
     */
    public record PushSubscription(String endpoint, String p256dh, String auth) {
    }
}