package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.flight.dto.request.LoginRequest;
import com.flight.dto.request.PhoneLoginRequest;
import com.flight.dto.request.RegisterRequest;
import com.flight.dto.request.UpdateUserRequest;
import com.flight.dto.response.LoginResponse;
import com.flight.entity.User;
import com.flight.exception.BadRequestException;
import com.flight.exception.ForbiddenException;
import com.flight.exception.ResourceNotFoundException;
import com.flight.mapper.UserMapper;
import com.flight.util.JwtUtil;
import com.flight.util.PasswordValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Service
@Slf4j
@RequiredArgsConstructor
public class UserService {

    private final UserMapper userMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;
    private final EmailCodeService emailCodeService;
    private final SmsCodeService smsCodeService;
    private final StringRedisTemplate redisTemplate;
    private final PiiCryptoService piiCryptoService;

    @Value("${admin.init-password:}")
    private String adminInitPassword;

    /** Blacklist TTL in days for refresh tokens on logout. */
    /** refresh token 刷新锁持有秒数。 */
    private static final long REFRESH_LOCK_TTL_SECONDS = 30L;
    private static final long REFRESH_TOKEN_BLACKLIST_DAYS = 7;

    /**
     * Return the provided version if non-null, otherwise generate a new UUID.
     * Guarantees every user always has a valid, unpredictable version string.
     */
    private String versionOrDefault(String version) {
        return version != null ? version : UUID.randomUUID().toString();
    }

    /**
     * 确保用户已分配 publicId；对历史无 publicId 的用户临时补充分配并持久化。
     */
    private String ensurePublicId(User user) {
        if (user.getPublicId() == null) {
            String publicId = UUID.randomUUID().toString();
            user.setPublicId(publicId);
            // 定向更新：仅写 public_id。本方法会在登录链路中被调用，而此时 user 可能已被
            // decryptPii 解出明文 PII，若走 updateById 整行回写会把明文 PII 落库。
            userMapper.update(null, new LambdaUpdateWrapper<User>()
                    .eq(User::getId, user.getId())
                    .set(User::getPublicId, publicId));
        }
        return user.getPublicId();
    }

    private void encryptPii(User user) {
        user.setRealName(piiCryptoService.encrypt(user.getRealName()));
        user.setIdCard(piiCryptoService.encrypt(user.getIdCard()));
        user.setPhone(piiCryptoService.encrypt(user.getPhone()));
        user.setEmail(piiCryptoService.encrypt(user.getEmail()));
    }

    private User decryptPii(User user) {
        if (user == null) {
            return null;
        }
        user.setRealName(piiCryptoService.decrypt(user.getRealName()));
        user.setIdCard(piiCryptoService.decrypt(user.getIdCard()));
        user.setPhone(piiCryptoService.decrypt(user.getPhone()));
        user.setEmail(piiCryptoService.decrypt(user.getEmail()));
        return user;
    }

    public User register(RegisterRequest request) {
        // 1. 密码强度校验
        PasswordValidator.ValidationResult validationResult = PasswordValidator.validate(request.getPassword());
        if (!validationResult.isValid()) {
            String errorMsg = validationResult.getErrors().isEmpty()
                    ? "密码强度不足" : String.join("; ", validationResult.getErrors());
            throw new BadRequestException(errorMsg);
        }

        // 2. 双通道验证码校验
        //    邮箱与手机号至少一项非空（@AtLeastOneContact 已在 controller 层校验，service 层兜底）
        String email = request.getEmail();
        String phone = request.getPhone();
        String verifyCode = request.getVerifyCode();
        String phoneVerifyCode = request.getPhoneVerifyCode();

        boolean hasEmail = email != null && !email.isBlank();
        boolean hasPhone = phone != null && !phone.isBlank();
        if (!hasEmail && !hasPhone) {
            // 理论上 @AtLeastOneContact 已校验，service 层兜底
            throw new BadRequestException("邮箱或手机号必须填写一项");
        }

        // 邮箱通道：email 非空时 verifyCode 必填，并校验
        if (hasEmail) {
            if (verifyCode == null || verifyCode.isBlank()) {
                throw new BadRequestException("邮箱验证码不能为空");
            }
            if (!emailCodeService.verifyCode(email, verifyCode)) {
                throw new BadRequestException("验证码错误或已过期");
            }
        }

        // 手机号通道：
        //   - 未提供邮箱时，phone 就是本次注册的验证通道，phoneVerifyCode 必填并校验；
        //   - 已提供邮箱时，phone 只是可选的资料字段。前端「邮箱注册」表单里的手机号是选填项，
        //     页面上没有短信验证码输入框（验证码只用于邮箱通道），因此不能强制要求
        //     phoneVerifyCode —— 否则用户只要顺手填了手机号，注册就会恒定失败并报
        //     「手机号验证码不能为空」，而 UI 上根本没有可填该验证码的地方。
        //     若调用方主动带上了 phoneVerifyCode，仍然校验它，避免无效验证码被当作已消费。
        boolean phoneCodeVerified = false;
        if (hasPhone && !hasEmail) {
            if (phoneVerifyCode == null || phoneVerifyCode.isBlank()) {
                throw new BadRequestException("手机号验证码不能为空");
            }
            if (!smsCodeService.verifyCode(phone, phoneVerifyCode)) {
                throw new BadRequestException("验证码错误或已过期");
            }
            phoneCodeVerified = true;
        } else if (hasPhone && phoneVerifyCode != null && !phoneVerifyCode.isBlank()) {
            if (!smsCodeService.verifyCode(phone, phoneVerifyCode)) {
                throw new BadRequestException("验证码错误或已过期");
            }
            phoneCodeVerified = true;
        }

        // 3. 用户名唯一性校验
        Long count = userMapper.selectCount(
                new LambdaQueryWrapper<User>().eq(User::getUsername, request.getUsername()));
        if (count > 0) {
            throw new BadRequestException("注册信息不可用，请尝试登录或找回密码");
        }

        // 4. 邮箱唯一性校验（若 email 提供）：查询条件使用密文
        if (hasEmail) {
            Long emailCount = userMapper.selectCount(
                    new LambdaQueryWrapper<User>().eq(User::getEmail, piiCryptoService.encrypt(email)));
            if (emailCount > 0) {
                throw new BadRequestException("注册信息不可用，请尝试登录或找回密码");
            }
        }

        // 5. 手机号唯一性校验（若 phone 提供）：查询条件使用密文
        //    DB 已有唯一索引兜底，应用层预检返回友好错误
        if (hasPhone) {
            Long phoneCount = userMapper.selectCount(
                    new LambdaQueryWrapper<User>().eq(User::getPhone, piiCryptoService.encrypt(phone)));
            if (phoneCount > 0) {
                throw new BadRequestException("注册信息不可用，请尝试登录或找回密码");
            }
        }

        // 6. 落库（注意 password 加密、phone 写入、publicId 生成）
        User user = new User();
        user.setPublicId(UUID.randomUUID().toString());
        user.setUsername(request.getUsername());
        user.setPassword(passwordEncoder.encode(request.getPassword()));
        user.setRealName(request.getRealName());
        user.setPhone(request.getPhone());
        user.setEmail(request.getEmail());
        user.setIdCard(request.getIdCard());
        user.setRole("USER");
        user.setTokenVersion(UUID.randomUUID().toString());
        user.setRefreshTokenVersion(UUID.randomUUID().toString());
        user.setCreatedAt(LocalDateTime.now());
        user.setUpdatedAt(LocalDateTime.now());

        encryptPii(user);
        userMapper.insert(user);
        decryptPii(user);

        // 7. 消费验证码（仅在对应通道成功）
        if (hasEmail) {
            emailCodeService.removeCode(email);
        }
        // 只有真正校验过短信验证码的通道才消费，避免把未使用的手机号验证码误删
        if (phoneCodeVerified) {
            smsCodeService.removeCode(phone);
        }

        // Clear password before returning
        user.setPassword(null);
        return user;
    }

    /**
     * 忘记密码 — 通过验证码重置密码。
     *
     * <p>流程：
     * <ol>
     *   <li>校验邮箱或手机号至少一项非空</li>
     *   <li>校验验证码（邮箱渠道 / 短信渠道）</li>
     *   <li>校验新密码强度</li>
     *   <li>查找用户并重置密码</li>
     *   <li>递增 token 版本号使所有设备下线</li>
     *   <li>消费验证码防止重放</li>
     * </ol>
     */
    public void resetPassword(String email, String phone, String code, String newPassword) {
        boolean hasEmail = email != null && !email.isBlank();
        boolean hasPhone = phone != null && !phone.isBlank();

        if (!hasEmail && !hasPhone) {
            throw new BadRequestException("邮箱或手机号必须填写一项");
        }

        boolean codeValid;
        if (hasEmail) {
            codeValid = emailCodeService.verifyCode(email, code);
        } else {
            codeValid = smsCodeService.verifyCode(phone, code);
        }

        if (!codeValid) {
            throw new BadRequestException("验证码错误或已过期");
        }

        PasswordValidator.ValidationResult validationResult = PasswordValidator.validate(newPassword);
        if (!validationResult.isValid()) {
            String errorMsg = validationResult.getErrors().isEmpty()
                    ? "密码强度不足" : String.join("; ", validationResult.getErrors());
            throw new BadRequestException(errorMsg);
        }

        User user;
        if (hasEmail) {
            user = userMapper.selectOne(
                    new LambdaQueryWrapper<User>()
                            .eq(User::getEmail, piiCryptoService.encrypt(email)));
        } else {
            user = userMapper.selectOne(
                    new LambdaQueryWrapper<User>()
                            .eq(User::getPhone, piiCryptoService.encrypt(phone)));
        }

        if (user == null) {
            throw new BadRequestException("该账号不存在");
        }

        // 定向更新：仅写 password 与 token 版本，绝不触碰 PII 列。
        //
        // 此前实现为 decryptPii(user) 后 updateById(user)：decryptPii 会把内存实体就地改成
        // 明文，updateById 又是整行回写，于是 realName/idCard/phone/email 的明文被写回库。
        // 由于登录按 encrypt(email) 查询，明文行永远匹配不到，账号立即被永久锁死，同时
        // 破坏 PII 静态加密（PIPL/GDPR）。改为按 id 定位、只 set 必要列即可根除该问题。
        userMapper.update(null, new LambdaUpdateWrapper<User>()
                .eq(User::getId, user.getId())
                .set(User::getPassword, passwordEncoder.encode(newPassword))
                .set(User::getTokenVersion, UUID.randomUUID().toString())
                .set(User::getRefreshTokenVersion, UUID.randomUUID().toString())
                .set(User::getUpdatedAt, LocalDateTime.now()));

        if (hasEmail) {
            emailCodeService.removeCode(email);
        }
        if (hasPhone) {
            smsCodeService.removeCode(phone);
        }
    }

    public void changePassword(Long userId, String oldPassword, String newPassword) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new ResourceNotFoundException("用户");
        }

        // Validate new password strength
        PasswordValidator.ValidationResult validationResult = PasswordValidator.validate(newPassword);
        if (!validationResult.isValid()) {
            String errorMsg = validationResult.getErrors().isEmpty()
                    ? "密码强度不足" : String.join("; ", validationResult.getErrors());
            throw new BadRequestException(errorMsg);
        }

        if (!passwordEncoder.matches(oldPassword, user.getPassword())) {
            throw new BadRequestException("原密码错误");
        }
        user.setPassword(passwordEncoder.encode(newPassword));
        // Rotate token versions to unpredictable UUIDs to invalidate all existing JWTs
        user.setTokenVersion(UUID.randomUUID().toString());
        user.setRefreshTokenVersion(UUID.randomUUID().toString());
        userMapper.updateById(user);
    }

    public void createAdminIfNotExist() {
        // 先保证超管层级可达（见方法注释），再处理种子账号。
        ensureSuperAdminExists();

        if (adminInitPassword == null || adminInitPassword.isBlank()) {
            log.warn("Admin init password not configured, skipping auto-creation. "
                    + "Set ADMIN_INIT_PASSWORD env var to enable.");
            return;
        }
        // Reject well-known weak defaults to prevent accidental production deployment
        if (WEAK_ADMIN_PASSWORDS.contains(adminInitPassword)) {
            log.error("SECURITY: Refusing to create admin with weak default password '{}'. "
                    + "Set ADMIN_INIT_PASSWORD to a strong value (>= 12 chars, mixed case, digits, symbols).",
                    adminInitPassword);
            return;
        }
        Long count = userMapper.selectCount(
                new LambdaQueryWrapper<User>().eq(User::getUsername, "admin"));
        if (count == 0) {
            User admin = new User();
            admin.setPublicId(UUID.randomUUID().toString());
            admin.setUsername("admin");
            admin.setPassword(passwordEncoder.encode(adminInitPassword));
            admin.setRole(ROLE_SUPER_ADMIN);
            admin.setEmail("admin@example.com");
            admin.setCreatedAt(LocalDateTime.now());
            admin.setUpdatedAt(LocalDateTime.now());
            encryptPii(admin);
            userMapper.insert(admin);
            log.warn("SECURITY: Created admin user with password from ADMIN_INIT_PASSWORD. "
                    + "Change this password immediately after first login.");
        }
    }

    /**
     * 确保系统存在至少一个超级管理员。
     *
     * <p>全新安装时种子账号（admin）直接以 SUPER_ADMIN 创建；已存在的安装里 admin 早已是
     * ADMIN，这里把最早的 ADMIN 提升为 SUPER_ADMIN —— 否则升级后没有任何账号能调整角色，
     * 提权面会被「锁死」而不是「收紧」。</p>
     */
    private void ensureSuperAdminExists() {
        Long superCount = userMapper.selectCount(
                new LambdaQueryWrapper<User>().eq(User::getRole, ROLE_SUPER_ADMIN));
        if (superCount != null && superCount > 0) {
            return;
        }
        User oldestAdmin = userMapper.selectOne(new LambdaQueryWrapper<User>()
                .eq(User::getRole, ROLE_ADMIN)
                .orderByAsc(User::getId)
                .last("LIMIT 1"));
        if (oldestAdmin == null) {
            return;
        }
        oldestAdmin.setRole(ROLE_SUPER_ADMIN);
        oldestAdmin.setUpdatedAt(LocalDateTime.now());
        userMapper.updateById(oldestAdmin);
        log.warn("SECURITY: Promoted existing administrator '{}' to SUPER_ADMIN so that role "
                + "management stays reachable. Review the administrator list and demote any "
                + "account that should not hold this tier.", oldestAdmin.getUsername());
    }

    /** 超级管理员角色标识。 */
    private static final String ROLE_SUPER_ADMIN = "SUPER_ADMIN";

    /** 普通管理员角色标识。 */
    private static final String ROLE_ADMIN = "ADMIN";

    /** Well-known weak defaults that must never be accepted, even in dev. */
    private static final java.util.Set<String> WEAK_ADMIN_PASSWORDS = java.util.Set.of(
            "admin123", "password", "123456", "admin", "root", "12345678");

    public User getUserById(Long userId) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new ResourceNotFoundException("用户");
        }
        user.setPassword(null);
        return decryptPii(user);
    }

    public User getByPublicId(String publicId) {
        User user = userMapper.selectOne(
                new LambdaQueryWrapper<User>().eq(User::getPublicId, publicId));
        return decryptPii(user);
    }

    /**
     * 绑定/修改邮箱 — 需要验证码校验。
     */
    public void bindEmail(Long userId, String email, String code) {
        if (!emailCodeService.verifyCode(email, code)) {
            throw new BadRequestException("验证码错误或已过期");
        }

        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new ResourceNotFoundException("用户");
        }

        String encrypted = piiCryptoService.encrypt(email);
        Long count = userMapper.selectCount(
                new LambdaQueryWrapper<User>()
                        .eq(User::getEmail, encrypted)
                        .ne(User::getId, userId));
        if (count > 0) {
            throw new BadRequestException("该邮箱已被其他账号使用");
        }

        user.setEmail(email);
        encryptPii(user);
        userMapper.updateById(user);
        emailCodeService.removeCode(email);
    }

    /**
     * 绑定/修改手机号 — 需要验证码校验。
     */
    public void bindPhone(Long userId, String phone, String code) {
        if (!smsCodeService.verifyCode(phone, code)) {
            throw new BadRequestException("验证码错误或已过期");
        }

        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new ResourceNotFoundException("用户");
        }

        String encrypted = piiCryptoService.encrypt(phone);
        Long count = userMapper.selectCount(
                new LambdaQueryWrapper<User>()
                        .eq(User::getPhone, encrypted)
                        .ne(User::getId, userId));
        if (count > 0) {
            throw new BadRequestException("该手机号已被其他账号使用");
        }

        user.setPhone(phone);
        encryptPii(user);
        userMapper.updateById(user);
        smsCodeService.removeCode(phone);
    }

    /**
     * 解绑邮箱 — 将 email 设为 null。
     */
    public void unbindEmail(Long userId) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new ResourceNotFoundException("用户");
        }
        user.setEmail(null);
        userMapper.updateById(user);
    }

    /**
     * 解绑手机号 — 将 phone 设为 null。
     */
    public void unbindPhone(Long userId) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new ResourceNotFoundException("用户");
        }
        user.setPhone(null);
        userMapper.updateById(user);
    }

    public void updateProfile(Long userId, UpdateUserRequest request) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new ResourceNotFoundException("用户");
        }
        decryptPii(user);

        if (request.getRealName() != null) {
            user.setRealName(request.getRealName());
        }
        // Email and phone MUST be changed via bindEmail/bindPhone with
        // verification code — direct modification via updateProfile is not allowed.
        String newEmail = request.getEmail();
        String newPhone = request.getPhone();
        if (newPhone != null && !newPhone.equals(user.getPhone())) {
            throw new BadRequestException("手机号需要通过验证码绑定，请使用绑定手机功能");
        }
        if (newEmail != null && !newEmail.equals(user.getEmail())) {
            throw new BadRequestException("邮箱需要通过验证码绑定，请使用绑定邮箱功能");
        }
        // Allow setting email/phone to the same value (no-op) so the form
        // submit doesn't fail when the user hasn't changed these fields.
        if (request.getPhone() != null) {
            user.setPhone(request.getPhone());
        }
        if (newEmail != null) {
            user.setEmail(newEmail);
        }
        if (request.getIdCard() != null) {
            user.setIdCard(request.getIdCard());
        }

        encryptPii(user);
        userMapper.updateById(user);
    }

    /**
     * Resolve the stored avatar object key (e.g. {@code avatars/abc/def.jpg})
     * into a frontend-usable redirect URL. The redirect endpoint
     * {@code /api/user/avatar/file/{publicId}/{filename}} dynamically generates
     * a fresh pre-signed S3 URL on every request, so avatars never go stale.
     *
     * @param rawUrl the stored avatar value (S3 object key or full http URL)
     * @return a frontend-usable URL, or {@code null} if no avatar is set
     */
    public String resolveAvatarUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }
        if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) {
            return rawUrl;
        }
        if (rawUrl.startsWith("avatars/")) {
            // "avatars/{publicId}/{filename}" → "/api/user/avatar/file/{publicId}/{filename}"
            return "/api/user/avatar/file/" + rawUrl.substring("avatars/".length());
        }
        return null;
    }

    /**
     * Persist the avatar URL uploaded by the user. No validation is performed
     * here -- the controller already constrained the upload to image files
     * with a 2MB limit.
     */
    public void updateAvatarUrl(Long userId, String avatarUrl) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new ResourceNotFoundException("用户");
        }
        user.setAvatarUrl(avatarUrl);
        userMapper.updateById(user);
    }

    /** users.username 列宽（V1__init_schema.sql: {@code username VARCHAR(50) NOT NULL UNIQUE}）。 */
    private static final int USERNAME_MAX_LENGTH = 50;

    /** username 撞唯一键时，最多尝试插入的次数（含首次）。 */
    private static final int OAUTH_INSERT_MAX_ATTEMPTS = 3;

    /** oauth_id 后缀取 SHA-256 摘要的前 N 个字节（5 字节 = 10 个十六进制字符 / 40 bit）。 */
    private static final int OAUTH_SUFFIX_DIGEST_BYTES = 5;

    /** 兜底随机后缀的长度（UUID 去掉连字符后截取的字符数）。 */
    private static final int RANDOM_SUFFIX_LENGTH = 10;

    /**
     * 构造 OAuth 新用户的 username：{@code provider_name_<oauthId 后缀>}。
     *
     * <p><b>为什么必须带 oauth_id 派生后缀</b>：微信回调固定传 {@code name = "微信用户"}
     * （AuthController#wechatCallback），旧实现只用 {@code provider + "_" + name} 拼 username，
     * 于是所有不同 oauth_id 的微信新用户都生成同一个 {@code wechat_微信用户}；从第二个新用户起
     * insert 就撞 {@code users.username} 唯一键，接口 500「数据库操作异常」。
     *
     * <p><b>为什么后缀用 oauth_id 的稳定哈希，而不是随机数或 oauth_id 原文</b>：
     * <ul>
     *   <li>稳定（同一 oauth_id 每次算出同一个名字）：日志/客服排查时 username 可复现，
     *       不会因为重试而在库里留下语义不明的随机名；</li>
     *   <li>不用 oauth_id 原文：oauth_id 列宽 100，与 {@code provider_name} 拼起来必然要截断，
     *       而截断后的前缀对同前缀的 id 会再次冲突；且 openid 属于外部身份凭据，
     *       username 会出现在登录响应里，不应原样外露；</li>
     *   <li>10 位十六进制 = 40 bit，几千用户量级下碰撞概率可忽略，同时给可读前缀留足长度。</li>
     * </ul>
     *
     * <p>总长度严格截断到 {@link #USERNAME_MAX_LENGTH}，避免超长 name/oauth_id 触发
     * {@code Data too long for column 'username'} 这类 500。
     */
    private String buildOAuthUsername(String provider, String oauthId, String name, String suffix) {
        String base = (name != null && !name.isBlank())
                ? provider + "_" + name
                : provider + "_" + oauthId;
        int reserved = 1 + suffix.length();
        int maxBaseLength = Math.max(0, USERNAME_MAX_LENGTH - reserved);
        if (base.length() > maxBaseLength) {
            base = base.substring(0, maxBaseLength);
            // 不要把代理对（emoji 等）从中间截断，否则 username 会变成非法 UTF-16
            if (!base.isEmpty() && Character.isHighSurrogate(base.charAt(base.length() - 1))) {
                base = base.substring(0, base.length() - 1);
            }
        }
        return base + "_" + suffix;
    }

    /** oauth_id 的稳定短后缀：SHA-256 前 5 字节的十六进制（10 字符 / 40 bit）。 */
    private String oauthIdSuffix(String oauthId) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(oauthId == null ? new byte[0] : oauthId.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, OAUTH_SUFFIX_DIGEST_BYTES);
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 是 JDK 必须实现的算法，正常不会走到这里；退化为 hashCode 保证功能可用。
            return Integer.toHexString(String.valueOf(oauthId).hashCode());
        }
    }

    /** 兜底重试用的随机短后缀。 */
    private String randomUsernameSuffix() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, RANDOM_SUFFIX_LENGTH);
    }

    private User newOAuthUser(String provider, String oauthId, String email, String name, String username) {
        User user = new User();
        user.setPublicId(UUID.randomUUID().toString());
        user.setUsername(username);
        // OAuth users have no password — generate a random bcrypt hash to satisfy
        // the NOT NULL constraint on the `password` column. The generated hash is
        // cryptographically unusable because no one knows the pre-image UUID.
        user.setPassword(passwordEncoder.encode(UUID.randomUUID().toString()));
        user.setRealName(name != null ? name : username);
        user.setEmail(email != null ? email : oauthId + "@" + provider + ".oauth");
        user.setOauthProvider(provider);
        user.setOauthId(oauthId);
        user.setRole("USER");
        user.setMiles(0);
        user.setMemberLevel("BRONZE");
        user.setTokenVersion(UUID.randomUUID().toString());
        user.setRefreshTokenVersion(UUID.randomUUID().toString());
        user.setCreatedAt(LocalDateTime.now());
        user.setUpdatedAt(LocalDateTime.now());
        encryptPii(user);
        return user;
    }

    /**
     * 创建 OAuth 新用户，并保证 username 在 {@code users.username} 唯一键下可用。
     *
     * <p><b>为什么在「带 oauth_id 后缀」之外还要重试兜底</b>：oauth_id 后缀只保证
     * 「同一 provider 的不同 oauth_id」互不冲突；但 username 还可能被<b>普通注册用户</b>
     * 自填占用（普通注册没有 provider 前缀约束），或两个 oauth_id 的 40 bit 后缀恰好相同。
     * 这些残余冲突如果直接冒泡，用户看到的仍然是 500，所以这里捕获
     * {@link DuplicateKeyException} 换随机后缀重试。
     *
     * <p><b>为什么重试前先按 oauth 身份复查</b>：同一 oauth_id 的首次登录并发进来时，
     * 两个请求都会走到 insert；后到者撞键后若直接换名重试，就会给同一个 OAuth 身份
     * 建出两个账号（{@code (oauth_provider, oauth_id)} 只有普通索引、没有唯一约束）。
     * 所以撞键后先复查一次：若已被并发请求插入成功则复用该账号。
     *
     * <p>重试次数用尽时抛出最后一次的 {@link DuplicateKeyException}，保持原有
     * 「数据库操作异常」500 语义，而不是静默返回一个错误结果。
     */
    private User createOAuthUser(String provider, String oauthId, String email, String name) {
        DuplicateKeyException lastError = null;
        for (int attempt = 0; attempt < OAUTH_INSERT_MAX_ATTEMPTS; attempt++) {
            String suffix = attempt == 0 ? oauthIdSuffix(oauthId) : randomUsernameSuffix();
            User candidate = newOAuthUser(
                    provider, oauthId, email, name, buildOAuthUsername(provider, oauthId, name, suffix));
            try {
                userMapper.insert(candidate);
                decryptPii(candidate);
                return candidate;
            } catch (DuplicateKeyException e) {
                lastError = e;
                log.warn("OAuth 用户创建时 username 冲突，attempt={}, provider={}, username={}",
                        attempt + 1, provider, candidate.getUsername());
                User concurrent = decryptPii(userMapper.selectOne(
                        new LambdaQueryWrapper<User>()
                                .eq(User::getOauthProvider, provider)
                                .eq(User::getOauthId, oauthId)));
                if (concurrent != null) {
                    log.info("OAuth 身份已被并发请求创建，复用已有账号: provider={}, userId={}",
                            provider, concurrent.getId());
                    return concurrent;
                }
            }
        }
        throw lastError;
    }

    public LoginResponse loginOrCreateOAuthUser(String provider, String oauthId, String email, String name) {
        // 1. 尝试按 oauth_provider + oauth_id 查找
        User user = userMapper.selectOne(
                new LambdaQueryWrapper<User>()
                        .eq(User::getOauthProvider, provider)
                        .eq(User::getOauthId, oauthId));
        user = decryptPii(user);

        if (user == null && email != null) {
            // 2. 尝试按邮箱查找（已有账号绑定）：查询条件使用密文
            user = userMapper.selectOne(
                    new LambdaQueryWrapper<User>().eq(User::getEmail, piiCryptoService.encrypt(email)));
            user = decryptPii(user);
            if (user != null) {
                user.setOauthProvider(provider);
                user.setOauthId(oauthId);
                // 定向更新：仅写 oauth 绑定列。user 已被 decryptPii 解成明文，
                // updateById 整行回写会把明文 PII 落库，导致同账号被锁死。
                userMapper.update(null, new LambdaUpdateWrapper<User>()
                        .eq(User::getId, user.getId())
                        .set(User::getOauthProvider, provider)
                        .set(User::getOauthId, oauthId)
                        .set(User::getUpdatedAt, LocalDateTime.now()));
            }
        }

        if (user == null) {
            // 3. 创建新 OAuth 用户（username 带 oauth_id 派生后缀，并对残余唯一键冲突做兜底重试）
            user = createOAuthUser(provider, oauthId, email, name);
        }

        String tokenVer = versionOrDefault(user.getTokenVersion());
        String refreshVer = versionOrDefault(user.getRefreshTokenVersion());
        String publicId = ensurePublicId(user);
        String accessToken = jwtUtil.generateToken(publicId, user.getUsername(), tokenVer);
        String refreshToken = jwtUtil.generateRefreshToken(publicId, refreshVer);

        return LoginResponse.builder()
                .token(accessToken)
                .refreshToken(refreshToken)
                .publicId(publicId)
                .username(user.getUsername())
                .role(user.getRole())
                .memberLevel(user.getMemberLevel() != null ? user.getMemberLevel() : "BRONZE")
                .miles(user.getMiles() != null ? user.getMiles() : 0)
                .avatarUrl(user.getAvatarUrl())
                .build();
    }

    public LoginResponse login(LoginRequest request) {
        User user = userMapper.selectOne(
                new LambdaQueryWrapper<User>()
                        .eq(User::getEmail, piiCryptoService.encrypt(request.getEmail())));
        decryptPii(user);

        if (user == null || !passwordEncoder.matches(request.getPassword(), user.getPassword())) {
            throw new BadRequestException("邮箱或密码错误");
        }
        if (Boolean.FALSE.equals(user.getEnabled())) {
            throw new ForbiddenException("账号已被禁用");
        }

        String tokenVer = versionOrDefault(user.getTokenVersion());
        String refreshVer = versionOrDefault(user.getRefreshTokenVersion());
        String publicId = ensurePublicId(user);
        String accessToken = jwtUtil.generateToken(publicId, user.getUsername(), tokenVer);
        String refreshToken = jwtUtil.generateRefreshToken(publicId, refreshVer);

        return LoginResponse.builder()
                .token(accessToken)
                .refreshToken(refreshToken)
                .publicId(publicId)
                .username(user.getUsername())
                .role(user.getRole())
                .memberLevel(user.getMemberLevel() != null ? user.getMemberLevel() : "BRONZE")
                .miles(user.getMiles() != null ? user.getMiles() : 0)
                .avatarUrl(user.getAvatarUrl())
                .build();
    }

    /**
     * 手机号 + 验证码登录。
     *
     * <p>流程：
     * <ol>
     *   <li>校验验证码（{@link SmsCodeService#verifyCode}），错误/过期抛 BusinessException("验证码错误或已过期")</li>
     *   <li>按 phone 查询 user（phone 已加唯一索引，使用 selectOne）</li>
     *   <li>手机号未注册抛 BusinessException("该手机号未注册，请先注册")</li>
     *   <li>登录成功：签发 JWT（access + refresh），消费验证码（{@link SmsCodeService#removeCode}）</li>
     *   <li>返回 {@link LoginResponse}，与邮箱密码登录返回结构完全一致</li>
     * </ol>
     */
    public LoginResponse loginByPhone(PhoneLoginRequest request) {
        String phone = request.getPhone();
        String code = request.getCode();

        // 1. 校验验证码（错误/过期统一返回该错误，避免泄露手机号是否注册）
        if (!smsCodeService.verifyCode(phone, code)) {
            throw new BadRequestException("验证码错误或已过期");
        }

        // 2. 按 phone 查询 user：查询条件使用密文
        User user = userMapper.selectOne(
                new LambdaQueryWrapper<User>().eq(User::getPhone, piiCryptoService.encrypt(phone)));
        decryptPii(user);

        // 3. 手机号未注册
        if (user == null) {
            throw new BadRequestException("该手机号未注册，请先注册");
        }
        if (Boolean.FALSE.equals(user.getEnabled())) {
            throw new ForbiddenException("账号已被禁用");
        }

        // 4. 签发 JWT（复用邮箱密码登录的 token 生成逻辑）
        String tokenVer = versionOrDefault(user.getTokenVersion());
        String refreshVer = versionOrDefault(user.getRefreshTokenVersion());
        String publicId = ensurePublicId(user);
        String accessToken = jwtUtil.generateToken(publicId, user.getUsername(), tokenVer);
        String refreshToken = jwtUtil.generateRefreshToken(publicId, refreshVer);

        // 5. 消费验证码，防止重放
        smsCodeService.removeCode(phone);

        log.info("手机号验证码登录成功 phone={} userId={}", phone, user.getId());

        return LoginResponse.builder()
                .token(accessToken)
                .refreshToken(refreshToken)
                .publicId(publicId)
                .username(user.getUsername())
                .role(user.getRole())
                .memberLevel(user.getMemberLevel() != null ? user.getMemberLevel() : "BRONZE")
                .miles(user.getMiles() != null ? user.getMiles() : 0)
                .avatarUrl(user.getAvatarUrl())
                .build();
    }

    /**
     * 刷新 Access Token
     */
    public LoginResponse refreshAccessToken(String refreshToken) {
        if (!jwtUtil.validateRefreshToken(refreshToken)) {
            throw new BadRequestException("Refresh Token 无效或已过期");
        }
        String publicId = jwtUtil.getPublicIdFromToken(refreshToken);

        // 原子锁：防止同一 refresh token 并发刷新导致 check-then-blacklist 竞态重放
        String lockKey = "token:refresh:lock:" + refreshToken;
        Boolean lockAcquired = redisTemplate.opsForValue().setIfAbsent(lockKey, "1", REFRESH_LOCK_TTL_SECONDS, TimeUnit.SECONDS);
        if (Boolean.FALSE.equals(lockAcquired)) {
            // 另一个请求正在刷新该 token
            throw new BadRequestException("Token 正在刷新，请重试");
        }
        try {
            // 检查是否在黑名单中
            String blacklisted = redisTemplate.opsForValue().get("token:blacklist:" + refreshToken);
            if (blacklisted != null) {
                throw new ForbiddenException("Token 已被吊销");
            }

            User user = getByPublicId(publicId);
            if (user == null) {
                throw new ResourceNotFoundException("用户");
            }
            if (Boolean.FALSE.equals(user.getEnabled())) {
                throw new ForbiddenException("账号已被禁用");
            }

            String refreshVer = jwtUtil.getRefreshTokenVersionFromToken(refreshToken);
            String dbRefreshVer = user.getRefreshTokenVersion();
            if (dbRefreshVer != null && !dbRefreshVer.equals(refreshVer)) {
                throw new BadRequestException("登录已过期，请重新登录");
            }

            String tokenVer = versionOrDefault(user.getTokenVersion());
            String newAccessToken = jwtUtil.generateToken(publicId, user.getUsername(), tokenVer);
            String currentRefreshVer = versionOrDefault(user.getRefreshTokenVersion());
            String newRefreshToken = jwtUtil.generateRefreshToken(publicId, currentRefreshVer);

            // Rotate: invalidate the old refresh token so it cannot be reused.
            // This prevents refresh-token replay attacks — a leaked token is
            // only usable once before the attacker and legitimate user race.
            long remainingTtlMs = jwtUtil.getRefreshTokenRemainingTtl(refreshToken);
            long remainingSeconds = Math.max(remainingTtlMs / 1000, 1);
            redisTemplate.opsForValue().set(
                    "token:blacklist:" + refreshToken, "1",
                    remainingSeconds, java.util.concurrent.TimeUnit.SECONDS);

            return LoginResponse.builder()
                    .token(newAccessToken)
                    .refreshToken(newRefreshToken)
                    .publicId(publicId)
                    .username(user.getUsername())
                    .role(user.getRole())
                    .memberLevel(user.getMemberLevel() != null ? user.getMemberLevel() : "BRONZE")
                    .miles(user.getMiles() != null ? user.getMiles() : 0)
                    .avatarUrl(user.getAvatarUrl())
                    .build();
        } finally {
            redisTemplate.delete(lockKey);
        }
    }

    /**
     * 退出登录（将 Refresh Token 加入黑名单）
     */
    public void logout(String refreshToken) {
        if (refreshToken != null && !refreshToken.isBlank()) {
            // 将 refresh token 加入黑名单 7 天（与 refresh token 有效期一致）
            redisTemplate.opsForValue().set(
                    "token:blacklist:" + refreshToken,
                    "1",
                    REFRESH_TOKEN_BLACKLIST_DAYS,
                    java.util.concurrent.TimeUnit.DAYS
            );
        }
    }
}