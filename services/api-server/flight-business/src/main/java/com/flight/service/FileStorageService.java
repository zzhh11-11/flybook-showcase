package com.flight.service;

import com.flight.exception.BadRequestException;
import com.flight.exception.ResourceNotFoundException;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * File storage service supporting S3-compatible object stores
 * (AWS S3, MinIO, Alibaba Cloud OSS).
 *
 * <p>Configuration is read from {@code storage.s3.*} properties.
 * If the S3/MinIO endpoint is unreachable at startup, the service
 * degrades gracefully (logging a warning) without blocking application
 * startup, and all operations will throw {@link IOException} at runtime.
 */
@Slf4j
@Service
public class FileStorageService {

    @Value("${storage.s3.endpoint:http://localhost:9000}")
    private String endpoint;

    @Value("${storage.s3.access-key:minioadmin}")
    private String accessKey;

    @Value("${storage.s3.secret-key:minioadmin}")
    private String secretKey;

    @Autowired
    private Environment environment;

    @Value("${storage.s3.bucket:flight-booking}")
    private String bucket;

    @Value("${storage.s3.region:us-east-1}")
    private String region;

    @Value("${storage.s3.presigned-url-expiration-seconds:3600}")
    private long presignedUrlExpirationSeconds;

    @Value("${storage.s3.max-file-size:10485760}")
    private long maxFileSize;

    @Value("${storage.s3.allowed-extensions:jpg,jpeg,png,pdf}")
    private String allowedExtensions;

    private static final Set<String> ALLOWED_CONTENT_TYPES = Set.of(
            "image/jpeg", "image/png", "application/pdf",
            "text/csv", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.ms-excel",
            "application/octet-stream"
    );

    /** Bytes per kilobyte, used for file-size display. */
    private static final long BYTES_PER_KB = 1024;

    /** In-memory registry of exported files: exportKey -> S3 object key */
    private final Map<String, String> exportRegistry = new ConcurrentHashMap<>();

    private S3Client s3Client;
    private S3Presigner s3Presigner;

    @PostConstruct
    public void init() {
        // Fail fast on the well-known MinIO default credentials outside dev, so
        // object storage is never silently accessible with public credentials.
        boolean dev = environment != null
                && Arrays.asList(environment.getActiveProfiles()).contains("dev");
        if ("minioadmin".equals(accessKey) || "minioadmin".equals(secretKey)) {
            if (dev) {
                log.warn("S3/MinIO credentials use the well-known default 'minioadmin'. "
                        + "Override storage.s3.access-key/secret-key for production deployments.");
            } else {
                throw new IllegalStateException(
                        "S3/MinIO credentials are set to the well-known default 'minioadmin'. "
                        + "This is insecure and must be overridden via storage.s3.access-key / "
                        + "storage.s3.secret-key (or env STORAGE_S3_ACCESS_KEY / STORAGE_S3_SECRET_KEY) "
                        + "in any non-dev environment.");
            }
        }
        try {
            AwsBasicCredentials credentials = AwsBasicCredentials.create(accessKey, secretKey);
            this.s3Client = S3Client.builder()
                    .region(Region.of(region))
                    .endpointOverride(URI.create(endpoint))
                    .forcePathStyle(true)
                    .credentialsProvider(StaticCredentialsProvider.create(credentials))
                    .build();
            this.s3Presigner = S3Presigner.builder()
                    .region(Region.of(region))
                    .endpointOverride(URI.create(endpoint))
                    .credentialsProvider(StaticCredentialsProvider.create(credentials))
                    .build();
            createBucketIfNotExists();
            log.info("FileStorageService initialized - endpoint={}, bucket={}, region={}",
                    endpoint, bucket, region);
        } catch (Exception e) {
            log.warn("FileStorageService unavailable (S3/MinIO not reachable?): {}", e.getMessage());
            this.s3Client = null;
            this.s3Presigner = null;
        }
    }

    // ========================================================================
    // Bucket management
    // ========================================================================

    private void createBucketIfNotExists() {
        try {
            s3Client.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
            log.debug("Bucket '{}' already exists", bucket);
        } catch (NoSuchBucketException e) {
            log.info("Bucket '{}' not found, creating...", bucket);
            s3Client.createBucket(CreateBucketRequest.builder().bucket(bucket).build());
            log.info("Bucket '{}' created", bucket);
        }
    }

    // ========================================================================
    // Multipart file upload (existing API, backward compatible)
    // ========================================================================

    /**
     * Upload a file and return the generated object key.
     *
     * @param prefix directory prefix (e.g. "avatars", "attachments")
     * @param file   the multipart file to upload
     * @return the S3 object key
     */
    public String upload(String prefix, MultipartFile file) throws IOException {
        ensureAvailable();
        validate(file);

        String extension = getExtension(file.getOriginalFilename());
        String objectKey = prefix + "/" + UUID.randomUUID() + "." + extension;

        PutObjectRequest request = PutObjectRequest.builder()
                .bucket(bucket)
                .key(objectKey)
                .contentType(file.getContentType())
                .build();

        s3Client.putObject(request, RequestBody.fromBytes(file.getBytes()));
        log.info("File uploaded - key={}, size={} bytes", objectKey, file.getSize());
        return objectKey;
    }

    // ========================================================================
    // Stream-based file upload (new API: for exports, programmatic uploads)
    // ========================================================================

    /**
     * Upload content from an InputStream with explicit key and content type.
     *
     * <p>This is the preferred method for programmatic uploads (e.g., exporting
     * CSV/Excel to S3). The caller provides the full object key.
     *
     * @param key         the full S3 object key (e.g. "exports/orders-20240101.csv")
     * @param inputStream the content stream (will be read into memory)
     * @param contentType the MIME type (e.g. "text/csv")
     * @param contentLength the byte length of the stream (use -1 if unknown)
     * @throws IOException if the storage is unavailable or the upload fails
     */
    public String uploadFile(String key, InputStream inputStream,
                             String contentType, long contentLength) throws IOException {
        ensureAvailable();

        PutObjectRequest request = PutObjectRequest.builder()
                .bucket(bucket)
                .key(key)
                .contentType(contentType)
                .build();

        byte[] bytes = inputStream.readAllBytes();
        s3Client.putObject(request, RequestBody.fromBytes(bytes));
        log.info("File uploaded - key={}, size={} bytes, contentType={}",
                key, bytes.length, contentType);
        return key;
    }

    /**
     * Convenience overload without explicit content length.
     */
    public String uploadFile(String key, InputStream inputStream, String contentType) throws IOException {
        return uploadFile(key, inputStream, contentType, -1);
    }

    /**
     * Upload a byte array with explicit key and content type.
     *
     * @param key         the full S3 object key
     * @param content     the byte content
     * @param contentType the MIME type
     * @return the S3 object key
     * @throws IOException if the storage is unavailable
     */
    public String uploadFile(String key, byte[] content, String contentType) throws IOException {
        ensureAvailable();

        PutObjectRequest request = PutObjectRequest.builder()
                .bucket(bucket)
                .key(key)
                .contentType(contentType)
                .build();

        s3Client.putObject(request, RequestBody.fromBytes(content));
        log.info("File uploaded - key={}, size={} bytes, contentType={}",
                key, content.length, contentType);
        return key;
    }

    // ========================================================================
    // Pre-signed URL generation
    // ========================================================================

    /**
     * Generate a pre-signed URL for downloading/viewing the file.
     * Uses the default expiration duration from configuration.
     *
     * @param objectKey the S3 object key
     * @return pre-signed URL (valid for configured duration, default 1 hour)
     */
    public String getPresignedUrl(String objectKey) {
        return getPresignedUrl(objectKey, Duration.ofSeconds(presignedUrlExpirationSeconds));
    }

    /**
     * Generate a pre-signed URL with a custom expiration duration.
     *
     * @param objectKey the S3 object key
     * @param duration  how long the URL should be valid (e.g. Duration.ofHours(24))
     * @return pre-signed URL, or null if storage is unavailable
     * @throws ResourceNotFoundException if the object does not exist
     */
    public String getPresignedUrl(String objectKey, Duration duration) {
        if (s3Client == null) {
            return null;
        }
        headOrThrow(objectKey);

        GetObjectRequest getObjectRequest = GetObjectRequest.builder()
                .bucket(bucket)
                .key(objectKey)
                .build();

        GetObjectPresignRequest presignRequest = GetObjectPresignRequest.builder()
                .signatureDuration(duration)
                .getObjectRequest(getObjectRequest)
                .build();

        return s3Presigner.presignGetObject(presignRequest).url().toString();
    }

    /**
     * Generate a pre-signed PUT URL for direct-to-S3 uploads (e.g. from frontend).
     *
     * @param objectKey   the target S3 object key
     * @param contentType the expected content type
     * @param duration    how long the URL should be valid
     * @return pre-signed PUT URL
     */
    public String getPresignedUploadUrl(String objectKey, String contentType, Duration duration) {
        if (s3Client == null) {
            return null;
        }

        PutObjectRequest putObjectRequest = PutObjectRequest.builder()
                .bucket(bucket)
                .key(objectKey)
                .contentType(contentType)
                .build();

        PutObjectPresignRequest presignRequest = PutObjectPresignRequest.builder()
                .signatureDuration(duration)
                .putObjectRequest(putObjectRequest)
                .build();

        return s3Presigner.presignPutObject(presignRequest).url().toString();
    }

    // ========================================================================
    // Deletion
    // ========================================================================

    /**
     * Delete a file by object key.
     *
     * @param objectKey the S3 object key
     */
    public void delete(String objectKey) {
        ensureConnected();
        s3Client.deleteObject(DeleteObjectRequest.builder()
                .bucket(bucket)
                .key(objectKey)
                .build());
        log.info("File deleted - key={}", objectKey);
    }

    /**
     * Alias for {@link #delete(String)} - cleaner method name.
     */
    public void deleteFile(String objectKey) {
        delete(objectKey);
    }

    // ========================================================================
    // Export helpers (store CSV/Excel exports in S3, return pre-signed URL)
    // ========================================================================

    /**
     * Store an exported file (CSV/Excel) in S3 and return a pre-signed download URL.
     *
     * @param exportType  descriptive prefix (e.g. "orders", "flights")
     * @param content     the file content as a byte array
     * @param contentType MIME type (e.g. "text/csv")
     * @param extension   file extension (e.g. "csv", "xlsx")
     * @return a map with "objectKey" and "downloadUrl"
     * @throws IOException if storage is unavailable or upload fails
     */
    public Map<String, String> storeExport(String exportType, byte[] content,
                                           String contentType, String extension) throws IOException {
        String timestamp = java.time.LocalDateTime.now()
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        String objectKey = "exports/" + exportType + "-" + timestamp + "." + extension;

        uploadFile(objectKey, content, contentType);

        String downloadUrl = getPresignedUrl(objectKey);
        exportRegistry.put(exportType, objectKey);

        return Map.of("objectKey", objectKey, "downloadUrl", downloadUrl);
    }

    /**
     * Store an export from an InputStream (streaming, avoids OOM on large exports).
     *
     * @param exportType  descriptive prefix (e.g. "orders", "flights")
     * @param inputStream the file content as a stream
     * @param contentType MIME type (e.g. "text/csv")
     * @param extension   file extension (e.g. "csv", "xlsx")
     * @return a map with "objectKey" and "downloadUrl"
     * @throws IOException if storage is unavailable or upload fails
     */
    public Map<String, String> storeExport(String exportType, java.io.InputStream inputStream,
                                           String contentType, String extension) throws IOException {
        String timestamp = java.time.LocalDateTime.now()
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        String objectKey = "exports/" + exportType + "-" + timestamp + "." + extension;

        uploadFile(objectKey, inputStream, contentType);

        String downloadUrl = getPresignedUrl(objectKey);
        exportRegistry.put(exportType, objectKey);

        return Map.of("objectKey", objectKey, "downloadUrl", downloadUrl);
    }

    // ========================================================================
    // Validation
    // ========================================================================

    private void validate(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("文件不能为空");
        }
        if (file.getSize() > maxFileSize) {
            throw new IllegalArgumentException("文件大小超过限制（最大 " + (maxFileSize / BYTES_PER_KB / BYTES_PER_KB) + "MB）");
        }
        String contentType = file.getContentType();
        if (contentType == null || !ALLOWED_CONTENT_TYPES.contains(contentType)) {
            throw new IllegalArgumentException("不支持的文件类型: " + contentType);
        }
    }

    private String getExtension(String originalFilename) {
        if (originalFilename == null || !originalFilename.contains(".")) {
            return "bin";
        }
        String ext = originalFilename.substring(originalFilename.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        if (!allowedExtensions.contains(ext)) {
            throw new IllegalArgumentException("不支持的文件扩展名: ." + ext);
        }
        return ext;
    }

    private void headOrThrow(String objectKey) {
        try {
            s3Client.headObject(HeadObjectRequest.builder().bucket(bucket).key(objectKey).build());
        } catch (NoSuchKeyException e) {
            throw new ResourceNotFoundException("文件(" + objectKey + ")");
        } catch (SdkException e) {
            throw new BadRequestException("获取文件信息失败: " + e.getMessage());
        }
    }

    /**
     * Check that the S3 client is initialised; throw if not.
     */
    private void ensureAvailable() throws IOException {
        if (s3Client == null) {
            throw new IOException("File storage is unavailable (S3/MinIO not reachable)");
        }
    }

    /**
     * Check that the S3 client is initialised without a checked exception.
     */
    private void ensureConnected() {
        if (s3Client == null) {
            throw new BadRequestException("File storage is currently unavailable");
        }
    }
}