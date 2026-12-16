package com.flight.dto.validator;

import com.flight.dto.request.RegisterRequest;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

/**
 * {@link AtLeastOneContact} 注解的校验器实现。
 *
 * <p>校验 {@link RegisterRequest} 中的 {@code email} 与 {@code phone} 至少一项非空
 * （非 null 且去除首尾空白后非空字符串）。</p>
 */
public class AtLeastOneContactValidator implements ConstraintValidator<AtLeastOneContact, RegisterRequest> {

    @Override
    public boolean isValid(RegisterRequest value, ConstraintValidatorContext context) {
        if (value == null) {
            return true;
        }
        boolean hasEmail = value.getEmail() != null && !value.getEmail().trim().isEmpty();
        boolean hasPhone = value.getPhone() != null && !value.getPhone().trim().isEmpty();
        return hasEmail || hasPhone;
    }
}
