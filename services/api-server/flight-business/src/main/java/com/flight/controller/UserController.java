package com.flight.controller;

import com.flight.config.RiskControlService;
import com.flight.dto.request.BindEmailRequest;
import com.flight.dto.request.BindPhoneRequest;
import com.flight.dto.request.ChangePasswordRequest;
import com.flight.dto.request.UpdateUserRequest;
import com.flight.dto.response.Result;
import com.flight.entity.User;
import com.flight.exception.BadRequestException;
import com.flight.service.EmailCodeService;
import com.flight.service.FileStorageService;
import com.flight.service.MemberService;
import com.flight.service.SmsCodeService;
import com.flight.service.UserService;
import com.flight.util.DataMaskingUtil;
import com.flight.util.PageParamValidator;
import com.flight.util.SecurityUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static com.flight.util.SecurityUtil.getCurrentUserId;

@RestController
@RequestMapping("/api/user")
@RequiredArgsConstructor
@Slf4j
public class UserController {

    private static final long MAX_AVATAR_SIZE = 10L * 1024 * 1024;
    private static final List<String> ALLOWED_AVATAR_EXTENSIONS = List.of("jpg", "jpeg", "png", "gif", "webp");

    /** 图片文件头最小校验长度（JPEG 魔数长度）。 */
    private static final int MIN_IMAGE_HEADER_BYTES = 3;
    /** 图片文件头最大校验长度（WebP 需读到第 12 字节）。 */
    private static final int MAX_IMAGE_HEADER_BYTES = 12;
    /** WebP 容器中 "WEBP" 标识相对 RIFF 头的偏移。 */
    private static final int WEBP_FORMAT_OFFSET = 8;
    /** 字节取无符号值的掩码。 */
    private static final int BYTE_MASK = 0xFF;
    /** JPEG 魔数：FF D8 FF。 */
    private static final int[] JPEG_MAGIC = {0xFF, 0xD8, 0xFF};
    /** PNG 魔数：89 50 4E 47 0D 0A 1A 0A。 */
    private static final int[] PNG_MAGIC = {0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
    /** 白金会员额外行李额（kg）。 */
    private static final int PLATINUM_EXTRA_BAGGAGE_KG = 30;
    /** 黄金会员额外行李额（kg）。 */
    private static final int GOLD_EXTRA_BAGGAGE_KG = 10;

    private final UserService userService;
    private final MemberService memberService;
    private final FileStorageService fileStorageService;
    private final EmailCodeService emailCodeService;
    private final SmsCodeService smsCodeService;
    private final RiskControlService riskControlService;

    /**
     * Upload avatar. Validates extension, size and magic numbers, then stores
     * the file in the configured S3/MinIO object storage under
     * {@code avatars/{publicId}/{uuid}.{ext}} and returns a pre-signed URL.
     */
    @PostMapping("/avatar")
    public Result<Map<String, String>> uploadAvatar(@RequestParam("file") MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) {
            return Result.fail("请选择图片");
        }

        String originalFilename = file.getOriginalFilename();
        String ext = extractExtension(originalFilename);
        if (ext == null || !ALLOWED_AVATAR_EXTENSIONS.contains(ext)) {
            return Result.fail("仅支持 jpg、jpeg、png、gif、webp 格式的图片");
        }
        if (file.getSize() > MAX_AVATAR_SIZE) {
            return Result.fail("图片大小不能超过 10MB");
        }

        byte[] content = file.getBytes();
        String mediaType = detectImageMediaType(content);
        if (mediaType == null) {
            return Result.fail("文件内容不是有效的图片");
        }

        String publicId = SecurityUtil.getCurrentPublicId();
        User user = userService.getByPublicId(publicId);
        if (user == null) {
            return Result.fail("用户不存在");
        }

        String storageExt = extensionForMediaType(mediaType);
        String objectKey = "avatars/" + publicId + "/" + UUID.randomUUID().toString().replace("-", "") + "." + storageExt;

        fileStorageService.uploadFile(objectKey, content, mediaType);
        userService.updateAvatarUrl(user.getId(), objectKey);

        String url = fileStorageService.getPresignedUrl(objectKey);
        Map<String, String> data = new HashMap<>();
        data.put("url", url != null ? url : objectKey);
        return Result.ok(data);
    }

    /**
     * Redirect to the stored avatar URL (pre-signed S3/MinIO URL or public URL).
     */
    @GetMapping("/avatar/file/{publicId}/{filename:.+}")
    public ResponseEntity<Void> getAvatarFile(
            @PathVariable String publicId,
            @PathVariable String filename) {
        User user = userService.getByPublicId(publicId);
        if (user == null) {
            return ResponseEntity.notFound().build();
        }
        String avatarUrl = user.getAvatarUrl();
        if (avatarUrl == null || avatarUrl.isBlank()) {
            return ResponseEntity.notFound().build();
        }

        String redirectUrl;
        if (avatarUrl.startsWith("http://") || avatarUrl.startsWith("https://")) {
            redirectUrl = avatarUrl;
        } else if (avatarUrl.startsWith("avatars/")) {
            redirectUrl = fileStorageService.getPresignedUrl(avatarUrl);
            if (redirectUrl == null) {
                return ResponseEntity.notFound().build();
            }
        } else {
            // Legacy local paths are no longer served
            return ResponseEntity.notFound().build();
        }

        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create(redirectUrl))
                .build();
    }

    private String extractExtension(String filename) {
        if (filename == null) {
            return null;
        }
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) {
            return null;
        }
        return filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private String detectImageMediaType(byte[] content) {
        if (content == null || content.length < MIN_IMAGE_HEADER_BYTES) {
            return null;
        }
        if (startsWithMagic(content, JPEG_MAGIC)) {
            return "image/jpeg";
        }
        if (startsWithMagic(content, PNG_MAGIC)) {
            return "image/png";
        }
        // GIF87a / GIF89a
        if (startsWithAscii(content, "GIF87a") || startsWithAscii(content, "GIF89a")) {
            return "image/gif";
        }
        // WebP: RIFF....WEBP
        if (content.length >= MAX_IMAGE_HEADER_BYTES
                && startsWithAscii(content, "RIFF")
                && startsWithAscii(content, WEBP_FORMAT_OFFSET, "WEBP")) {
            return "image/webp";
        }
        return null;
    }

    /** 判断字节数组是否以给定魔数开头。 */
    private static boolean startsWithMagic(byte[] content, int[] magic) {
        if (content.length < magic.length) {
            return false;
        }
        for (int i = 0; i < magic.length; i++) {
            if ((content[i] & BYTE_MASK) != magic[i]) {
                return false;
            }
        }
        return true;
    }

    /** 判断字节数组从 offset 起是否为给定 ASCII 串。 */
    private static boolean startsWithAscii(byte[] content, String prefix) {
        return startsWithAscii(content, 0, prefix);
    }

    /** 判断字节数组从 offset 起是否为给定 ASCII 串。 */
    private static boolean startsWithAscii(byte[] content, int offset, String prefix) {
        if (content.length < offset + prefix.length()) {
            return false;
        }
        for (int i = 0; i < prefix.length(); i++) {
            if ((content[offset + i] & BYTE_MASK) != (byte) prefix.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private String extensionForMediaType(String mediaType) {
        return switch (mediaType) {
            case "image/jpeg" -> "jpg";
            case "image/png" -> "png";
            case "image/gif" -> "gif";
            case "image/webp" -> "webp";
            default -> "jpg";
        };
    }

    @GetMapping("/profile")
    public Result<User> getProfile() {
        Long userId = getCurrentUserId();
        User user = userService.getUserById(userId);
        // Mask PII fields: only show last 4 digits of idCard and phone
        user.setIdCard(DataMaskingUtil.maskIdCard(user.getIdCard()));
        user.setPhone(DataMaskingUtil.maskPhone(user.getPhone()));
        // Resolve avatar object key to redirect URL so the frontend can display it
        user.setAvatarUrl(userService.resolveAvatarUrl(user.getAvatarUrl()));
        return Result.ok(user);
    }

    @PutMapping("/profile")
    public Result<User> updateProfile(@Valid @RequestBody UpdateUserRequest request) {
        Long userId = getCurrentUserId();
        userService.updateProfile(userId, request);
        User user = userService.getUserById(userId);
        // Mask PII fields: only show last 4 digits of idCard and phone
        user.setIdCard(DataMaskingUtil.maskIdCard(user.getIdCard()));
        user.setPhone(DataMaskingUtil.maskPhone(user.getPhone()));
        // Resolve avatar object key to redirect URL so the frontend can display it
        user.setAvatarUrl(userService.resolveAvatarUrl(user.getAvatarUrl()));
        return Result.ok(user);
    }

    @PutMapping("/password")
    public Result<String> changePassword(@Valid @RequestBody ChangePasswordRequest request) {
        Long userId = getCurrentUserId();
        userService.changePassword(userId, request.getOldPassword(), request.getNewPassword());
        return Result.ok("密码修改成功");
    }

    @PostMapping("/send-bind-code")
    public Result<String> sendBindCode(@RequestBody Map<String, String> body,
                                       HttpServletRequest httpRequest) {
        String email = body.get("email");
        String phone = body.get("phone");

        if (email != null && !email.isBlank()) {
            try {
                emailCodeService.sendCode(email);
                return Result.ok("验证码已发送");
            } catch (Exception e) {
                log.error("绑定邮箱验证码发送失败: email={}", email, e);
                return Result.fail(HttpStatus.INTERNAL_SERVER_ERROR.value(), "验证码发送失败");
            }
        }

        if (phone != null && !phone.isBlank()) {
            String ip = RiskControlService.getClientIp(httpRequest);
            String deviceId = RiskControlService.getDeviceId(httpRequest);
            if (smsCodeService.isLocked(phone)) {
                return Result.fail(HttpStatus.TOO_MANY_REQUESTS.value(), "短信发送过于频繁，请稍后再试");
            }
            if (!riskControlService.checkSmsFrequency(ip, phone)) {
                return Result.fail(HttpStatus.TOO_MANY_REQUESTS.value(), "短信发送过于频繁，请稍后再试");
            }
            if (!riskControlService.checkSmsDeviceFingerprint(ip, phone, deviceId)) {
                return Result.fail(HttpStatus.TOO_MANY_REQUESTS.value(), "短信发送过于频繁，请稍后再试");
            }
            boolean sent = smsCodeService.sendCode(phone);
            if (!sent) {
                return Result.fail(HttpStatus.INTERNAL_SERVER_ERROR.value(), "短信发送失败，请稍后再试");
            }
            return Result.ok("验证码已发送");
        }

        return Result.fail("邮箱或手机号必须填写一项");
    }

    @PutMapping("/bind-email")
    public Result<String> bindEmail(@Valid @RequestBody BindEmailRequest request) {
        Long userId = getCurrentUserId();
        try {
            userService.bindEmail(userId, request.getEmail(), request.getCode());
            return Result.ok("邮箱绑定成功");
        } catch (BadRequestException e) {
            return Result.fail(e.getMessage());
        }
    }

    @PutMapping("/bind-phone")
    public Result<String> bindPhone(@Valid @RequestBody BindPhoneRequest request) {
        Long userId = getCurrentUserId();
        try {
            userService.bindPhone(userId, request.getPhone(), request.getCode());
            return Result.ok("手机号绑定成功");
        } catch (BadRequestException e) {
            return Result.fail(e.getMessage());
        }
    }

    @DeleteMapping("/unbind-email")
    public Result<String> unbindEmail() {
        Long userId = getCurrentUserId();
        userService.unbindEmail(userId);
        return Result.ok("邮箱已解绑");
    }

    @DeleteMapping("/unbind-phone")
    public Result<String> unbindPhone() {
        Long userId = getCurrentUserId();
        userService.unbindPhone(userId);
        return Result.ok("手机号已解绑");
    }

    @GetMapping("/member")
    public Result<Map<String, Object>> getMemberInfo() {
        Long userId = getCurrentUserId();
        User user = memberService.getMemberInfo(userId);
        if (user == null) {
            return Result.fail("用户不存在");
        }
        String level = user.getMemberLevel() != null ? user.getMemberLevel() : "BRONZE";
        int miles = user.getMiles() != null ? user.getMiles() : 0;
        String nextLevel = MemberService.getNextLevelName(level);

        Map<String, Object> info = new HashMap<>();
        info.put("memberLevel", level);
        info.put("miles", miles);
        info.put("totalMiles", miles);
        info.put("discountRate", MemberService.getDiscountRate(level));
        info.put("freeChange", MemberService.FREE_CHANGE.getOrDefault(level, false));
        info.put("freeRefund", MemberService.FREE_REFUND.getOrDefault(level, false));
        info.put("loungeAccess", "GOLD".equals(level) || "PLATINUM".equals(level));
        info.put("priorityBoarding", "GOLD".equals(level) || "PLATINUM".equals(level));
        info.put("extraBaggage", "PLATINUM".equals(level) ? PLATINUM_EXTRA_BAGGAGE_KG
                : ("GOLD".equals(level) ? GOLD_EXTRA_BAGGAGE_KG : 0));
        info.put("milesToNextLevel", MemberService.getMilesToNextLevel(level, miles));
        info.put("nextLevelName", nextLevel);
        info.put("nextLevelMiles", nextLevel != null ? MemberService.getLevelThreshold(nextLevel) : 0);
        info.put("yearlyMiles", memberService.getYearlyMiles(userId));
        info.put("yearlyFlights", memberService.getYearlyFlights(userId));
        return Result.ok(info);
    }

    @GetMapping("/mileage/records")
    public Result<Object> getMileageRecords(
            @RequestParam(required = false) String type,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        PageParamValidator.validate(page, size);
        Long userId = getCurrentUserId();
        com.baomidou.mybatisplus.core.metadata.IPage<com.flight.entity.MileageRecord> records =
                memberService.getMileageRecords(userId, type, page, size);
        Map<String, Object> result = new HashMap<>();
        result.put("records", records.getRecords());
        result.put("total", records.getTotal());
        result.put("current", records.getCurrent());
        result.put("size", records.getSize());
        return Result.ok(result);
    }
}