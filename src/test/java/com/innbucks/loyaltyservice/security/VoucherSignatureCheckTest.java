package com.innbucks.loyaltyservice.security;

import com.innbucks.loyaltyservice.service.VoucherService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class VoucherSignatureCheckTest {

    private static final String SECRET = "a-real-host-secret-a-real-host-secret-0001";
    private static final String PAYLOAD = "tenant:-:9087876598764566";

    @Test
    void aSignatureUnderTheConfiguredSecret_isValid() {
        var check = new VoucherSignatureCheck(SECRET, VoucherService.LEGACY_PLACEHOLDER_SECRET, null);
        assertThat(check.valid(PAYLOAD, new CryptoSigner(SECRET).sign(PAYLOAD))).isTrue();
    }

    @Test
    void aPlaceholderSignature_isValidWhileLegacyIsAccepted_andCounted() {
        Counter accepted = new SimpleMeterRegistry().counter("legacy");
        var check = new VoucherSignatureCheck(SECRET, VoucherService.LEGACY_PLACEHOLDER_SECRET, accepted);
        String legacy = new CryptoSigner(VoucherService.LEGACY_PLACEHOLDER_SECRET).sign(PAYLOAD);

        assertThat(check.valid(PAYLOAD, legacy)).isTrue();
        assertThat(accepted.count()).isEqualTo(1);
    }

    @Test
    void aPlaceholderSignature_isRefusedOnceLegacyIsSwitchedOff() {
        var check = new VoucherSignatureCheck(SECRET, null, null);
        String legacy = new CryptoSigner(VoucherService.LEGACY_PLACEHOLDER_SECRET).sign(PAYLOAD);

        assertThat(check.acceptsLegacy()).isFalse();
        assertThat(check.valid(PAYLOAD, legacy)).isFalse();
    }

    @Test
    void anyOtherSignature_isRefused() {
        var check = new VoucherSignatureCheck(SECRET, VoucherService.LEGACY_PLACEHOLDER_SECRET, null);
        assertThat(check.valid(PAYLOAD, new CryptoSigner("someone-else's-secret-0123456789").sign(PAYLOAD))).isFalse();
        assertThat(check.valid(PAYLOAD, null)).isFalse();
        assertThat(check.valid("tenant:-:1111222233334444", new CryptoSigner(SECRET).sign(PAYLOAD))).isFalse();
    }

    @Test
    void whenTheConfiguredSecretIsThePlaceholder_thereIsNoSeparateLegacyKey() {
        var check = new VoucherSignatureCheck(VoucherService.LEGACY_PLACEHOLDER_SECRET,
                VoucherService.LEGACY_PLACEHOLDER_SECRET, null);
        assertThat(check.acceptsLegacy()).isFalse();
    }
}
