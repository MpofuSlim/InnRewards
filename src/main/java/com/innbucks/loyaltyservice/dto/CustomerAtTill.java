package com.innbucks.loyaltyservice.dto;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A till request that names the customer either by phone (POS guide v2.6) or by
 * the presence code the customer shows (2026-12-09).
 *
 * <p>{@link PhoneOrPresenceCode} keeps the phone-only form's validation exactly
 * as it was when {@code phoneNumber} carried {@code @NotBlank}: with no presence
 * code, a blank phone is the same {@code 400 "Validation failed"},
 * {@code data.phoneNumber = "must not be blank"}.
 */
public interface CustomerAtTill {

    String phoneNumber();

    String presenceCode();

    default boolean hasPresenceCode() {
        return presenceCode() != null && !presenceCode().isBlank();
    }

    default boolean hasPhoneNumber() {
        return phoneNumber() != null && !phoneNumber().isBlank();
    }

    /** Class-level: without a presence code, {@code phoneNumber} must not be blank. */
    @Documented
    @Constraint(validatedBy = PhoneOrPresenceCodeValidator.class)
    @Target(ElementType.TYPE)
    @Retention(RetentionPolicy.RUNTIME)
    @interface PhoneOrPresenceCode {
        String message() default "{jakarta.validation.constraints.NotBlank.message}";

        Class<?>[] groups() default {};

        Class<? extends Payload>[] payload() default {};
    }

    /** Reports a missing phone on {@code phoneNumber}, with {@code @NotBlank}'s own message. */
    class PhoneOrPresenceCodeValidator implements ConstraintValidator<PhoneOrPresenceCode, CustomerAtTill> {
        @Override
        public boolean isValid(CustomerAtTill value, ConstraintValidatorContext ctx) {
            if (value == null || value.hasPresenceCode() || value.hasPhoneNumber()) {
                return true;
            }
            ctx.disableDefaultConstraintViolation();
            ctx.buildConstraintViolationWithTemplate("{jakarta.validation.constraints.NotBlank.message}")
                    .addPropertyNode("phoneNumber")
                    .addConstraintViolation();
            return false;
        }
    }
}
