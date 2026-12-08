package com.innbucks.loyaltyservice.util;

import com.innbucks.loyaltyservice.exception.LoyaltyDataException;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The one name rule for every customer message (FC-82), shared by the partner
 * API and every staff path: HTML and unsendable characters cleaned, a link
 * refused, at most 40 characters.
 */
class PersonNamesTest {

    @Test
    void anOrdinaryName_passesUntouched() {
        assertThat(PersonNames.normalize("Sedrick Nyanyiwa")).isEqualTo("Sedrick Nyanyiwa");
        assertThat(PersonNames.problem("Sedrick Nyanyiwa")).isNull();
        // An initial and a surname written together is a name, not a domain.
        assertThat(PersonNames.problem("T.Mpofu")).isNull();
        assertThat(PersonNames.problem("J.R. Moyo")).isNull();
    }

    @Test
    void htmlAndUnsendableCharacters_areCleanedNotRefused() {
        assertThat(PersonNames.normalize("<b>Tawanda</b>\nMpofu")).isEqualTo("Tawanda Mpofu");
        // bidi override and zero-width space become spaces, then collapse
        assertThat(PersonNames.normalize("Tawanda‮​Mpofu")).isEqualTo("Tawanda Mpofu");
        assertThat(PersonNames.normalize("  \t ")).isNull();
        assertThat(PersonNames.normalize(null)).isNull();
    }

    @Test
    void aLinkOrWebAddress_isAProblem() {
        for (String phishing : new String[] {
                "Your account is blocked, verify at innbucks-help.com",
                "http://evil.example",
                "https:evil",
                "www.anything",
                "visit bit.ly/x",
                "Pay at secure.co.zw now"}) {
            assertThat(PersonNames.problem(PersonNames.normalize(phishing))).as(phishing)
                    .isEqualTo("can't contain a link or a web address");
        }
    }

    @Test
    void longerThanTheCap_isAProblem_atTheCapIsNot() {
        assertThat(PersonNames.problem("x".repeat(PersonNames.MAX_LENGTH))).isNull();
        assertThat(PersonNames.problem("x".repeat(PersonNames.MAX_LENGTH + 1)))
                .isEqualTo("can be at most 40 characters");
        assertThat(PersonNames.MAX_LENGTH).isEqualTo(40);
    }

    @Test
    void aCheck_reportsEveryBadField_inTheValidationFailedShape() {
        PersonNames.Check check = PersonNames.check();
        assertThat(check.clean("assigneeName", "x".repeat(41))).hasSize(41);
        assertThat(check.clean("senderName", "go to evil.com")).isEqualTo("go to evil.com");
        assertThat(check.clean("other", "Fine Name")).isEqualTo("Fine Name");

        assertThatThrownBy(check::throwIfInvalid)
                .isInstanceOfSatisfying(LoyaltyDataException.class, ex -> {
                    assertThat(ex.getStatus().value()).isEqualTo(400);
                    assertThat(ex.getCode()).isEqualTo("400 BAD_REQUEST");
                    assertThat(ex.getMessage()).isEqualTo("Validation failed");
                    assertThat(ex.getData()).isEqualTo(Map.of(
                            "assigneeName", "can be at most 40 characters",
                            "senderName", "can't contain a link or a web address"));
                });
    }

    @Test
    void aCheckWithOnlyGoodNames_doesNotThrow() {
        PersonNames.Check check = PersonNames.check();
        check.clean("assigneeName", "Alice Moyo");
        check.clean("senderName", null);
        check.throwIfInvalid();
    }
}
