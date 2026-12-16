package com.flight.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

import java.time.LocalDateTime;

/**
 * User entity.
 *
 * SECURITY (PIPL/GDPR Compliance):
 * The following fields contain Personally Identifiable Information (PII) and
 * MUST be encrypted at rest in production:
 *   - realName: user's real name
 *   - idCard:   national ID card number (18-digit Chinese resident ID)
 *   - phone:    phone number
 *   - email:    email address
 *
 * Recommended approach:
 *   1. Use field-level encryption with @Encrypted annotation + a TypeHandler
 *      (e.g., MyBatis-Plus @TableField with an EncryptedTypeHandler).
 *   2. Or use database-level column encryption (MySQL AES_ENCRYPT / pgcrypto).
 *   3. Store encryption keys in a KMS (AWS KMS, HashiCorp Vault), never in config files.
 *
 * Example:
 *   @TableField(typeHandler = AesEncryptTypeHandler.class)
 *   private String realName;
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("users")
public class User {
    @TableId(type = IdType.AUTO)
    @JsonIgnore
    private Long id;
    @TableField("public_id")
    private String publicId;
    private String username;
    @ToString.Exclude
    @JsonIgnore
    private String password;
    // PII: encrypt at rest
    private String realName;
    // PII: encrypt at rest (government ID)
    private String idCard;
    // PII: encrypt at rest
    private String phone;
    // PII: encrypt at rest
    private String email;
    private String role;
    private Integer miles;
    private String memberLevel;
    private String oauthProvider;
    private String oauthId;
    /** Token version (UUID v4) — embedded in access tokens to enable server-side revocation. */
    private String tokenVersion;
    /** Refresh token version (UUID v4) — embedded in refresh tokens to enable server-side revocation. */
    private String refreshTokenVersion;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    /** User-uploaded avatar URL (relative path returned by /api/user/avatar). */
    private String avatarUrl;

    /** Whether the user account is enabled (false = disabled by admin). */
    private Boolean enabled = true;
}
