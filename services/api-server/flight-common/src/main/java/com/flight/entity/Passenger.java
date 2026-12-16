package com.flight.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.flight.util.IdCardValidator;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Frequently-used passenger information saved by users.
 * Each user can save up to 10 passengers for quick selection during booking.
 *
 * SECURITY (PIPL/GDPR Compliance):
 * The following fields contain PII and MUST be encrypted at rest:
 *   - name:   passenger's real name
 *   - idCard: national ID card number
 *   - phone:  phone number
 * See User.java for detailed encryption guidance.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("passengers")
public class Passenger {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** Owning user ID */
    private Long userId;

    /** Passenger name (required) — PII: encrypt at rest */
    @NotBlank(message = "姓名不能为空")
    @Size(max = 50, message = "姓名长度不能超过50")
    private String name;

    /** ID card number (required, 18 digits) — PII: encrypt at rest */
    @NotBlank(message = "身份证号不能为空")
    @Size(max = 20, message = "身份证号长度不能超过20")
    private String idCard;

    @AssertTrue(message = "身份证号格式不正确")
    private boolean isIdCardValid() {
        return IdCardValidator.validate(idCard, ticketType);
    }

    /** Phone number (optional) — PII: encrypt at rest */
    @Size(max = 20, message = "手机号长度不能超过20")
    private String phone;

    /** Email (optional) — PII: encrypt at rest */
    @Size(max = 100, message = "邮箱长度不能超过100")
    @Email(message = "邮箱格式不正确")
    private String email;

    /** Birth date (optional) */
    private LocalDate birthDate;

    /** Gender: MALE / FEMALE / OTHER (optional) */
    @Size(max = 10, message = "性别长度不能超过10")
    private String gender;

    /** Nationality (optional) */
    @Size(max = 50, message = "国籍长度不能超过50")
    private String nationality;

    /** Passport number (optional) — PII: encrypt at rest */
    @Size(max = 30, message = "护照号长度不能超过30")
    private String passportNo;

    /** Passport expiry date (optional) */
    private LocalDate passportExpiry;

    /** Default ticket type: ADULT, CHILD, or INFANT. Defaults to ADULT. */
    @Size(max = 10, message = "票种长度不能超过10")
    private String ticketType = "ADULT";

    /** Whether this is the user's default passenger for booking. At most one per user. */
    private Boolean isDefault = false;

    /** Preferred seat ID for this passenger (optional). Allows users to pre-select a seat. */
    private Long seatId;

    /**
     * For CHILD/INFANT passengers: the linked ADULT passenger ID.
     * Must point to an ADULT passenger of the same user. Null for adults.
     * Implements the "儿童/婴儿票自动关联成人" requirement.
     */
    private Long linkedAdultId;

    /**
     * Transient: name of the linked adult passenger, populated on read for
     * display purposes only (e.g. on the passenger card). Not persisted.
     */
    @TableField(exist = false)
    private String linkedAdultName;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
