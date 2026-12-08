package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.config.SupportedCurrencies;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.exception.LoyaltyDataException;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
import com.innbucks.loyaltyservice.repository.ExchangeRateRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyRuleRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.VoucherBatchRepository;
import com.innbucks.loyaltyservice.repository.VoucherRedemptionRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * FC-82 on the voucher side:
 *
 * <ul>
 *   <li>{@code POST /loyalty/vouchers/issue} applies the partner API's name rule
 *       to both names (no link, at most 40 characters), refusing with the
 *       standard "Validation failed" naming the field, before anything is
 *       created;</li>
 *   <li>{@link VoucherService#requireIssuableRecipient} is what a purchase order
 *       asks at CREATE, so an order a customer pays for is one issue accepts;</li>
 *   <li>{@link VoucherService#recipientPhones} gives the confirmation guards
 *       the phone of a recipient named by account alone.</li>
 * </ul>
 */
class VoucherIssueNamesAndRecipientTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID MERCHANT = UUID.randomUUID();
    private static final String RECIPIENT_PHONE = "+263786546765";
    private static final SupportedCurrencies CURRENCIES = new SupportedCurrencies("USD", "USD");

    private final VoucherRepository vouchers = mock(VoucherRepository.class);
    private final MerchantAuthz merchantAuthz = mock(MerchantAuthz.class);
    private final LoyaltyRuleRepository rules = mock(LoyaltyRuleRepository.class);
    private final LoyaltyUserRepository users = mock(LoyaltyUserRepository.class);
    private final UserService userService = mock(UserService.class);
    private final NotificationGateway notifications = mock(NotificationGateway.class);

    private VoucherService service;

    @BeforeEach
    void setUp() {
        LoyaltyProperties props = mock(LoyaltyProperties.class, RETURNS_DEEP_STUBS);
        when(props.voucher().secret()).thenReturn("test-voucher-secret-value");
        when(props.voucher().defaultValidityDays()).thenReturn(365);
        service = new VoucherService(vouchers, mock(VoucherBatchRepository.class),
                mock(VoucherRedemptionRepository.class),
                mock(MerchantService.class), merchantAuthz, CURRENCIES, rules, users,
                userService, notifications,
                mock(FraudService.class), new LoyaltyMetrics(new SimpleMeterRegistry()),
                mock(com.innbucks.loyaltyservice.integration.MemberActivityNotifier.class),
                props, new ExchangeRateService(mock(ExchangeRateRepository.class), CURRENCIES, new BigDecimal("25")),
                mock(org.springframework.context.ApplicationEventPublisher.class));
        when(vouchers.findByCode(anyString())).thenReturn(Optional.empty());
        when(rules.findApplicable(eq(TENANT), eq(MERCHANT), eq(TransactionType.PURCHASE))).thenReturn(List.of());
        Merchant m = new Merchant();
        m.setId(MERCHANT);
        m.setTenantId(TENANT);
        m.setName("Test Merchant");
        m.setCurrency("USD");
        when(merchantAuthz.requireCallerAdministersMerchant(TENANT, MERCHANT)).thenReturn(m);
        LoyaltyUser recipient = user(UUID.randomUUID(), TENANT, RECIPIENT_PHONE);
        when(userService.findOrCreatePending(eq(TENANT), anyString(), eq(MERCHANT))).thenReturn(recipient);
        when(userService.normalizePhone(anyString())).thenAnswer(inv -> {
            String raw = inv.getArgument(0);
            if (!raw.replaceAll("[^0-9]", "").matches("(263|0)7\\d{8}")) {
                throw LoyaltyException.badRequest("BAD_PHONE", "Invalid phone number: " + raw);
            }
            return "+263" + raw.replaceAll("[^0-9]", "").replaceFirst("^(263|0)", "");
        });
    }

    private static LoyaltyUser user(UUID id, UUID tenant, String phone) {
        LoyaltyUser u = new LoyaltyUser();
        u.setId(id);
        u.setTenantId(tenant);
        u.setPhoneNumber(phone);
        return u;
    }

    private static Dtos.IssueVoucherRequest request(String assigneeName, String senderName) {
        return new Dtos.IssueVoucherRequest(MERCHANT, null, new BigDecimal("5.00"), "USD", null,
                RECIPIENT_PHONE, assigneeName, null, senderName, "+263782608767",
                Voucher.DeliveryChannel.WHATSAPP, null);
    }

    // ------------------------------------------------------------- names on issue

    @Test
    void issue_refusesALinkOrAnOverLongName_beforeAnythingIsCreated() {
        assertThatThrownBy(() -> service.issue(TENANT,
                request("x".repeat(41), "Your account is blocked, verify at www.innbucks-help.com")))
                .isInstanceOfSatisfying(LoyaltyDataException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo("400 BAD_REQUEST");
                    assertThat(ex.getMessage()).isEqualTo("Validation failed");
                    assertThat(ex.getData()).isEqualTo(Map.of(
                            "assigneeName", "can be at most 40 characters",
                            "senderName", "can't contain a link or a web address"));
                });
        verify(vouchers, never()).save(any());
        verify(userService, never()).findOrCreatePending(any(), anyString(), any());
        verifyNoInteractions(notifications);
    }

    @Test
    void issue_cleansControlCharacters_andKeepsAnOrdinaryName() {
        service.issue(TENANT, request("Sedrick Nyanyiwa", "Tawanda​Mpofu"));

        ArgumentCaptor<Voucher> saved = ArgumentCaptor.forClass(Voucher.class);
        verify(vouchers).save(saved.capture());
        assertThat(saved.getValue().getAssigneeName()).isEqualTo("Sedrick Nyanyiwa");
        assertThat(saved.getValue().getSenderName()).isEqualTo("Tawanda Mpofu");
    }

    // ------------------------------------------------------- recipient at create

    @Test
    void requireIssuableRecipient_anAccountOfThisProgram_orAValidPhone_orNoRecipient_pass() {
        UUID account = UUID.randomUUID();
        when(users.findById(account)).thenReturn(Optional.of(user(account, TENANT, RECIPIENT_PHONE)));

        service.requireIssuableRecipient(TENANT, account, null);
        service.requireIssuableRecipient(TENANT, null, "0786546765");
        service.requireIssuableRecipient(TENANT, account, RECIPIENT_PHONE);
        service.requireIssuableRecipient(TENANT, null, null);   // an unassigned voucher, as issue allows
        service.requireIssuableRecipient(TENANT, null, "  ");
    }

    @Test
    void requireIssuableRecipient_anUnknownOrAnotherProgramsAccount_isOneAnswer() {
        UUID unknown = UUID.randomUUID();
        UUID elsewhere = UUID.randomUUID();
        when(users.findById(unknown)).thenReturn(Optional.empty());
        when(users.findById(elsewhere)).thenReturn(Optional.of(user(elsewhere, UUID.randomUUID(), RECIPIENT_PHONE)));

        for (UUID id : new UUID[] {unknown, elsewhere}) {
            assertThatThrownBy(() -> service.requireIssuableRecipient(TENANT, id, null))
                    .isInstanceOfSatisfying(LoyaltyException.class, ex -> {
                        assertThat(ex.getStatus().value()).isEqualTo(400);
                        assertThat(ex.getCode()).isEqualTo("UNKNOWN_RECIPIENT");
                        assertThat(ex.getMessage()).isEqualTo("There is no customer with this assignedUserId in "
                                + "this program. Give the recipient's phone number instead.");
                    });
        }
    }

    @Test
    void requireIssuableRecipient_anInvalidPhone_isBadPhone_evenBesideAGoodAccount() {
        UUID account = UUID.randomUUID();
        when(users.findById(account)).thenReturn(Optional.of(user(account, TENANT, RECIPIENT_PHONE)));

        assertThatThrownBy(() -> service.requireIssuableRecipient(TENANT, null, "12345"))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("BAD_PHONE"));
        assertThatThrownBy(() -> service.requireIssuableRecipient(TENANT, account, "12345"))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("BAD_PHONE"));
        verify(userService, never()).findOrCreatePending(any(), anyString(), any());
    }

    // ----------------------------------------------- phones for the confirm guards

    @Test
    void recipientPhones_includeTheNamedAccountsPhone_inThisProgramOnly() {
        UUID account = UUID.randomUUID();
        UUID elsewhere = UUID.randomUUID();
        when(users.findById(account)).thenReturn(Optional.of(user(account, TENANT, "+263771112222")));
        when(users.findById(elsewhere)).thenReturn(Optional.of(user(elsewhere, UUID.randomUUID(), "+263770000001")));

        assertThat(service.recipientPhones(TENANT, account, null)).containsExactly("+263771112222");
        assertThat(service.recipientPhones(TENANT, account, RECIPIENT_PHONE))
                .containsExactly(RECIPIENT_PHONE, "+263771112222");
        assertThat(service.recipientPhones(TENANT, elsewhere, null)).isEmpty();
        assertThat(service.recipientPhones(TENANT, null, null)).isEmpty();
    }
}
