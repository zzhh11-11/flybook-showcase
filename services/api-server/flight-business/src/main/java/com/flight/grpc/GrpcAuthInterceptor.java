package com.flight.grpc;

import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * gRPC server interceptor that authenticates incoming calls using a shared secret.
 *
 * <p>SECURITY: By default, if no {@code grpc.shared-secret} is configured, all gRPC
 * calls are DENIED. To run without authentication (e.g. local development), set
 * the environment variable {@code GRPC_DISABLE_AUTH=true}.
 *
 * <p>The shared secret is sent by the client in gRPC metadata under the key
 * {@code "X-Grpc-Shared-Secret"}. The comparison uses a constant-time digest
 * to prevent timing side-channel attacks.
 *
 * <p>This interceptor is automatically registered via
 * {@link net.devh.boot.grpc.server.interceptor.GrpcGlobalServerInterceptor}.
 */
@Slf4j
@Component
@net.devh.boot.grpc.server.interceptor.GrpcGlobalServerInterceptor
public class GrpcAuthInterceptor implements ServerInterceptor {

    /** Metadata key for the shared secret. */
    private static final Metadata.Key<String> AUTH_METADATA_KEY =
            Metadata.Key.of("X-Grpc-Shared-Secret", Metadata.ASCII_STRING_MARSHALLER);

    /** gRPC status for unauthenticated calls. */
    private static final Status UNAUTHENTICATED =
            Status.UNAUTHENTICATED.withDescription("Missing or invalid gRPC authentication");

    @Value("${grpc.shared-secret:}")
    private String sharedSecret;

    private boolean authDisabled;

    @PostConstruct
    void init() {
        if (sharedSecret == null || sharedSecret.isBlank()) {
            String envOverride = System.getenv("GRPC_DISABLE_AUTH");
            boolean disableAuth = "1".equals(envOverride) || "true".equalsIgnoreCase(envOverride);
            if (disableAuth) {
                log.warn("GRPC_DISABLE_AUTH=true — gRPC authentication DISABLED. NOT for production!");
                authDisabled = true;
            } else {
                log.warn("No grpc.shared-secret configured and GRPC_DISABLE_AUTH not set — ALL gRPC calls will be DENIED.");
                authDisabled = false;
            }
        } else {
            log.info("gRPC authentication enabled via shared secret");
            authDisabled = false;
        }
    }

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
            ServerCall<ReqT, RespT> call,
            Metadata headers,
            ServerCallHandler<ReqT, RespT> next) {

        // Auth explicitly disabled — allow all calls
        if (authDisabled) {
            return next.startCall(call, headers);
        }

        // No shared secret configured — deny (should not happen because init()
        // sets authDisabled, but guard anyway)
        if (sharedSecret == null || sharedSecret.isBlank()) {
            call.close(UNAUTHENTICATED, new Metadata());
            return new ServerCall.Listener<>() {};
        }

        // Extract the secret from request metadata
        String supplied = headers.get(AUTH_METADATA_KEY);
        if (supplied == null || !constantTimeEquals(sharedSecret, supplied)) {
            log.warn("gRPC auth failed for method={}", call.getMethodDescriptor().getFullMethodName());
            call.close(UNAUTHENTICATED, new Metadata());
            return new ServerCall.Listener<>() {};
        }

        // Authenticated — proceed
        return next.startCall(call, headers);
    }

    /**
     * Constant-time comparison of two strings to prevent timing side-channel attacks.
     * Uses SHA-256 digest comparison rather than short-circuit equality.
     */
    private static boolean constantTimeEquals(String a, String b) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashA = digest.digest(a.getBytes(StandardCharsets.UTF_8));
            byte[] hashB = digest.digest(b.getBytes(StandardCharsets.UTF_8));
            return MessageDigest.isEqual(hashA, hashB);
        } catch (NoSuchAlgorithmException e) {
            // Fallback to basic comparison (should never happen on standard JVM)
            return a.equals(b);
        }
    }
}
