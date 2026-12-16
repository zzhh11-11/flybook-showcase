package com.flight.controller;

import com.flight.dto.response.Result;
import com.flight.exception.ForbiddenException;
import com.flight.service.FileStorageService;
import com.flight.util.SecurityUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Locale;
import java.util.Map;

@RestController
@RequestMapping("/api/files")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "文件存储", description = "文件上传、下载、删除（S3 / MinIO）")
public class FileController {

    private static final int HTTP_BAD_REQUEST = 400;
    private static final int HTTP_NOT_FOUND = 404;

    private final FileStorageService fileStorageService;

    private static final long MAX_FILE_SIZE = 10 * 1024 * 1024; // 10 MB
    private static final List<String> ALLOWED_EXTENSIONS = List.of("jpg", "jpeg", "png", "pdf", "csv", "xlsx");
    /** Maximum length for the prefix parameter. */
    private static final int MAX_PREFIX_LENGTH = 50;
    /** Object-key prefixes that regular users may access via presigned URL. */
    private static final String AVATARS_PREFIX = "avatars/";
    /** Object-key prefix restricted to administrators (admin exports). */
    private static final String EXPORTS_PREFIX = "exports/";

    /**
     * Validate that the current user is permitted to access/delete the given
     * object key. Prevents IDOR by restricting access to specific prefixes and
     * — for avatar objects — by object ownership:
     * <ul>
     *   <li>{@code avatars/{publicId}/...} — only the owner or an ADMIN
     *       (avatar images are personal data; prefix-only checks let any
     *       authenticated user delete someone else's avatar by key)</li>
     *   <li>{@code exports/} — requires ADMIN role (admin-only export files)</li>
     *   <li>any other prefix — denied</li>
     * </ul>
     *
     * <p>Avatar object keys are written by
     * {@code UserController#uploadAvatar} as
     * {@code avatars/{publicId}/{uuid}.{ext}}, so the owning publicId is the
     * second path segment. A key under {@code avatars/} that carries no
     * publicId segment (legacy flat layout) has no owner information and is
     * therefore restricted to administrators rather than being opened to
     * everyone.</p>
     *
     * @param objectKey the object key to validate
     * @throws ForbiddenException if the key is not allowed for the current user
     */
    private void validateObjectKeyAccess(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            throw new ForbiddenException("文件 key 不能为空");
        }
        if (objectKey.startsWith(AVATARS_PREFIX)) {
            if (isAdmin()) {
                return;
            }
            String ownerPublicId = extractAvatarOwnerPublicId(objectKey);
            if (ownerPublicId == null || !ownerPublicId.equals(currentPublicIdOrNull())) {
                throw new ForbiddenException("无权访问该文件");
            }
            return;
        }
        if (objectKey.startsWith(EXPORTS_PREFIX)) {
            if (!isAdmin()) {
                throw new ForbiddenException("无权访问该文件");
            }
            return;
        }
        throw new ForbiddenException("无权访问该文件");
    }

    /**
     * Extract the owning user's publicId from an avatar object key laid out as
     * {@code avatars/{publicId}/{filename}}.
     *
     * @param objectKey a key that starts with {@code avatars/}
     * @return the publicId segment, or {@code null} when the key has no
     *         owner segment (legacy flat layout) or the segment is unusable
     */
    private String extractAvatarOwnerPublicId(String objectKey) {
        String remainder = objectKey.substring(AVATARS_PREFIX.length());
        int separator = remainder.indexOf('/');
        if (separator <= 0) {
            return null;
        }
        String publicId = remainder.substring(0, separator).trim();
        if (publicId.isEmpty() || publicId.contains("..")) {
            return null;
        }
        return publicId;
    }

    /**
     * Resolve the current user's publicId without throwing when the security
     * context has no usable principal (e.g. a partially authenticated request);
     * an unknown identity must never be treated as the owner.
     */
    private String currentPublicIdOrNull() {
        try {
            return SecurityUtil.getCurrentPublicId();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Check whether the current authenticated user has the ADMIN role.
     */
    private boolean isAdmin() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            return false;
        }
        for (GrantedAuthority authority : auth.getAuthorities()) {
            if ("ROLE_ADMIN".equals(authority.getAuthority())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Sanitize the upload prefix to prevent path traversal and S3 key injection.
     * Only alphanumeric characters, hyphens, and underscores are allowed.
     *
     * @param prefix the raw prefix from the request
     * @return a sanitized prefix, or "general" if the input is blank/invalid
     */
    private String sanitizePrefix(String prefix) {
        if (prefix == null || prefix.isBlank()) {
            return "general";
        }
        String trimmed = prefix.trim();
        if (trimmed.length() > MAX_PREFIX_LENGTH) {
            trimmed = trimmed.substring(0, MAX_PREFIX_LENGTH);
        }
        // Only allow [a-zA-Z0-9-_], strip everything else
        String sanitized = trimmed.replaceAll("[^a-zA-Z0-9\\-_]", "");
        return sanitized.isEmpty() ? "general" : sanitized;
    }

    @Operation(summary = "上传文件")
    @PostMapping("/upload")
    public Result<Map<String, String>> upload(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "prefix", defaultValue = "general") String prefix) {
        if (file.isEmpty()) {
            return Result.fail(HTTP_BAD_REQUEST, "文件不能为空");
        }
        if (file.getSize() > MAX_FILE_SIZE) {
            return Result.fail(HTTP_BAD_REQUEST, "文件大小不能超过 10MB");
        }
        String originalName = file.getOriginalFilename();
        if (originalName != null && originalName.contains(".")) {
            String ext = originalName.substring(originalName.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
            if (!ALLOWED_EXTENSIONS.contains(ext)) {
                return Result.fail(HTTP_BAD_REQUEST, "不支持的文件类型: " + ext);
            }
        }
        try {
            String safePrefix = sanitizePrefix(prefix);
            // Avatar objects carry their owner in the key so that
            // validateObjectKeyAccess() can enforce ownership. A flat
            // "avatars/{uuid}.png" key would have no owner information and is
            // therefore reserved for administrators.
            String uploadPrefix = safePrefix;
            if ((safePrefix + "/").equals(AVATARS_PREFIX)) {
                String publicId = currentPublicIdOrNull();
                if (publicId == null) {
                    return Result.fail(HTTP_BAD_REQUEST, "无法确定当前用户，请重新登录");
                }
                uploadPrefix = AVATARS_PREFIX + publicId;
            }
            String objectKey = fileStorageService.upload(uploadPrefix, file);
            String presignedUrl = fileStorageService.getPresignedUrl(objectKey);
            return Result.ok(Map.of("key", objectKey, "url", presignedUrl));
        } catch (Exception e) {
            log.error("File upload failed for prefix={}", prefix, e);
            return Result.fail(HTTP_BAD_REQUEST, "文件上传失败，请稍后重试");
        }
    }

    @Operation(summary = "获取文件预签名 URL（query: ?key=avatars/uuid.jpg）")
    @GetMapping
    public Result<Map<String, String>> getUrl(@RequestParam("key") String objectKey) {
        validateObjectKeyAccess(objectKey);
        try {
            String url = fileStorageService.getPresignedUrl(objectKey);
            return Result.ok(Map.of("key", objectKey, "url", url));
        } catch (Exception e) {
            log.error("Failed to generate presigned URL for key={}", objectKey, e);
            return Result.fail(HTTP_NOT_FOUND, "文件不存在或无法访问");
        }
    }

    @Operation(summary = "删除文件（query: ?key=avatars/uuid.jpg）")
    @DeleteMapping
    public Result<String> delete(@RequestParam("key") String objectKey) {
        validateObjectKeyAccess(objectKey);
        try {
            fileStorageService.delete(objectKey);
            return Result.ok("文件已删除");
        } catch (Exception e) {
            log.error("File deletion failed for key={}", objectKey, e);
            return Result.fail(HTTP_NOT_FOUND, "文件删除失败，请稍后重试");
        }
    }
}