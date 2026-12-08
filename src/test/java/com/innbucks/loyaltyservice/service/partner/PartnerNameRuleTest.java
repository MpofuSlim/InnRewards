package com.innbucks.loyaltyservice.service.partner;

import com.innbucks.loyaltyservice.exception.LoyaltyException;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The partner API's published answers to the shared name rule (FC-82 moved the
 * rule into {@code PersonNames}; the partner's answers must not move with it):
 * a link is {@code 400 BAD_NAME} "The customer's name can't contain a link.",
 * a longer name is cut at 40, control characters become spaces.
 */
class PartnerNameRuleTest {

    private static String cleanName(String raw) throws Throwable {
        Method m = PartnerVoucherService.class.getDeclaredMethod("cleanName", String.class);
        m.setAccessible(true);
        try {
            return (String) m.invoke(null, raw);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    @Test
    void aLink_isStillBadName() {
        assertThatThrownBy(() -> cleanName("Prize at www.evil.example"))
                .isInstanceOfSatisfying(LoyaltyException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo("BAD_NAME");
                    assertThat(ex.getMessage()).isEqualTo("The customer's name can't contain a link.");
                });
    }

    @Test
    void aLongName_isStillCutAt40_andControlCharactersStillBecomeSpaces() throws Throwable {
        assertThat(cleanName("x".repeat(60))).hasSize(40);
        assertThat(cleanName("<i>Tendai</i> Moyo")).isEqualTo("Tendai Moyo");
        assertThat(cleanName("   ")).isNull();
        assertThat(cleanName(null)).isNull();
    }
}
