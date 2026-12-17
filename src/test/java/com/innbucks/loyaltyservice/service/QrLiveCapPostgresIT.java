package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.client.UserServiceClient;
import com.innbucks.loyaltyservice.dto.CustomerTierResponseDTO;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.QrToken;
import com.innbucks.loyaltyservice.entity.Tenant;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.exception.TooManyRequestsException;
import com.innbucks.loyaltyservice.repository.QrTokenRepository;
import com.innbucks.loyaltyservice.repository.TenantRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.testsupport.PostgresIntegrationTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * The live-QR cap against real Postgres (V83, 2026-12-17): the count reads only
 * the issuer's unused, unexpired rows; V83's partial index matches it; and a
 * customer at the cap (enforced by default) is refused before a row is written,
 * with the issuer stamped on every row it does write.
 */
class QrLiveCapPostgresIT extends PostgresIntegrationTestBase {

    @Autowired TenantRepository tenants;
    @Autowired MerchantService merchantService;
    @Autowired UserService userService;
    @Autowired QrService qrService;
    @Autowired QrTokenRepository qrs;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;

    @MockitoBean UserServiceClient userServiceClient;

    private UUID tenantId;
    private UUID accountId;
    private String phone;
    private final UUID issuer = UUID.randomUUID();
    private final Instant now = Instant.now();

    @BeforeEach
    void seed() {
        when(userServiceClient.getCustomerTier(anyString()))
                .thenAnswer(inv -> Optional.of(new CustomerTierResponseDTO(inv.getArgument(0), 1, 2)));
        Tenant t = new Tenant();
        t.setCode("qrcap-" + UUID.randomUUID().toString().substring(0, 8));
        t.setName("QR cap");
        tenantId = tenants.save(t).getId();
        UUID merchantId = merchantService.create(tenantId, new Dtos.MerchantRequest("QR Store " + UUID.randomUUID(),
                "Retail", "USD", Merchant.BillingCycle.MONTHLY,
                new Dtos.FeeModel(Merchant.FeeType.FIXED, BigDecimal.ZERO, null),
                new Dtos.FeeModel(Merchant.FeeType.FIXED, BigDecimal.ZERO, null))).id();
        phone = "+26377" + String.format("%07d", Math.floorMod(System.nanoTime(), 10_000_000L));
        accountId = userService.findOrEnrol(tenantId, phone, merchantId).getId();
    }

    private void qr(UUID issuedBy, Duration expiresIn, boolean used) {
        jdbc.update("""
                INSERT INTO qr_tokens (id, tenant_id, source_type, source_id, transaction_type, currency, token,
                                       signature, expires_at, used_at, created_at, issued_by)
                VALUES (?, ?, 'USER', ?, 'TRANSFER', 'USD', ?, 'sig', ?, ?, ?, ?)
                """, UUID.randomUUID(), tenantId, accountId, UUID.randomUUID().toString(),
                Timestamp.from(now.plus(expiresIn)), used ? Timestamp.from(now) : null, Timestamp.from(now), issuedBy);
    }

    private void asCustomer() {
        var auth = new UsernamePasswordAuthenticationToken(phone, null,
                List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
        auth.setDetails(new CallerDetails(null, null, phone, issuer, null, true));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    @Test
    @DisplayName("the count reads only the issuer's unused, unexpired QR codes")
    void theCount_isTheIssuersLiveCodesOnly() {
        qr(issuer, Duration.ofMinutes(5), false);
        qr(issuer, Duration.ofMinutes(10), false);
        qr(issuer, Duration.ofMinutes(5), true);          // used
        qr(issuer, Duration.ofMinutes(-1), false);        // expired
        qr(UUID.randomUUID(), Duration.ofMinutes(5), false); // someone else's
        assertThat(qrs.countLiveIssuedBy(issuer, now)).isEqualTo(2);
        Instant first = qrs.firstLiveExpiryIssuedBy(issuer, now);
        assertThat(Duration.between(now.plus(Duration.ofMinutes(5)), first).abs()).isLessThan(Duration.ofSeconds(1));
    }

    @Test
    @DisplayName("EXPLAIN: the count can use V83's partial index")
    void theCountUsesItsIndex() {
        String plan = new TransactionTemplate(transactionManager).execute(status -> {
            jdbc.execute("SET LOCAL enable_seqscan = off");
            return String.join("\n", jdbc.queryForList("EXPLAIN SELECT count(*) FROM qr_tokens WHERE issued_by = '"
                    + issuer + "'::uuid AND used_at IS NULL AND expires_at > now()", String.class));
        });
        assertThat(plan).contains("idx_qr_issued_by_live");
    }

    @Test
    @DisplayName("a customer at the cap is refused 429 and nothing is written; under it, the row names the issuer")
    void aCustomerAtTheCap_isRefused_andNothingIsWritten() {
        for (int i = 0; i < 49; i++) {
            qr(issuer, Duration.ofMinutes(5), false);
        }
        asCustomer();
        Dtos.QrIssueRequest req = new Dtos.QrIssueRequest(QrToken.SourceType.USER, accountId,
                TransactionType.TRANSFER, null, "USD", 86_400);
        Dtos.QrPayload payload = qrService.issue(tenantId, req);
        assertThat(qrs.findByToken(payload.token()).orElseThrow().getIssuedBy()).isEqualTo(issuer);
        // The customer's long TTL was lowered to the 900-second cap.
        assertThat(payload.expiresAt()).isBefore(Instant.now().plusSeconds(901));

        assertThatThrownBy(() -> qrService.issue(tenantId, req))
                .isInstanceOfSatisfying(TooManyRequestsException.class,
                        e -> assertThat(e.getCode()).isEqualTo("QR_LIMIT_REACHED"));
        assertThat(qrs.countLiveIssuedBy(issuer, Instant.now())).isEqualTo(50);
    }
}
