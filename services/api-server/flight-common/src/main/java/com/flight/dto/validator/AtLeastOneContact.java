package com.flight.dto.validator;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 类级自定义校验注解：要求 {@link RegisterRequest} 中的 {@code email} 与 {@code phone} 至少一项非空。
 *
 * <p>当邮箱和手机号均为空（null 或空白字符）时校验失败。</p>
 *
 * @see AtLeastOneContactValidator
 */
@Target({ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Constraint(validatedBy = AtLeastOneContactValidator.class)
public @interface AtLeastOneContact {

    /**
     * 校验失败时的默认消息。
     */
    String message() default "邮箱或手机号必须填写一项";

    /**
     * 校验分组。
     */
    Class<?>[] groups() default {};

    /**
     * 校验负载。
     */
    Class<? extends Payload>[] payload() default {};
}
