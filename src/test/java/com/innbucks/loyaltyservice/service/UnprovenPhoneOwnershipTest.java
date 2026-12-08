package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.client.UserServiceClient;
import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.LoyaltyTransactionRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.PhoneRegistrationRepository;
import com.innbucks.loyaltyservice.repository.WalletRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * FC-77: the phone on a fleet token is not proof the caller holds it.
 * user-service puts a phone on staff and business accounts nobody proved: a
 * SHOP_ADMIN or MERCHANT_ADMIN types it when creating shop staff, and
 * {@code /auth/register} takes it as typed. A ticketing gate session carries one
 * too, and may only scan. So a supervisor who made a SHOP_USER on a customer's
 * number, or a merchant admin who made a SHOP_ADMIN on it, used to pass every
 * "is this your own?" check on that customer's wallet.
 *
 * <p>The REAL {@link UserService} rules over mocked repositories, and the real
 * {@link TransferService} on top, so what is pinned is the rule itself, not a
 * stub of it.
 */
class UnprovenPhoneOwnershipTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID SENDER_ID = UUID.randomUUID();
    private static final UUID RECIPIENT_ID = UUID.randomUUID();
    private static final String CUSTOMER_PHONE = "+263771230001";
    private static final String RECIPIENT_PHONE = "+263771230009";

    /** Every token shape that carries a phone it does not prove. */
    private static final String[][] UNPROVEN = {
            {"ROLE_SHOP_USER"}, {"ROLE_SHOP_ADMIN"}, {"ROLE_MERCHANT_ADMIN"}, {"ROLE_GATE_SCANNER"},
            {"ROLE_SALES_AGENT"}, {"ROLE_CUSTOMER", "ROLE_SHOP_ADMIN"}, {"ROLE_CUSTOMER", "ROLE_GATE_SCANNER"}};

    private final LoyaltyUserRepository loyaltyUsers = mock(LoyaltyUserRepository.class);
    private final UserService users = new UserService(loyaltyUsers, mock(WalletRepository.class),
            mock(UserServiceClient.class), mock(LoyaltyMetrics.class), mock(PhoneRegistrationRepository.class),
            mock(OnDemandEligibilityCheck.class));

    private final WalletService walletService = mock(WalletService.class);
    private final LoyaltyTransactionRepository transactions = mock(LoyaltyTransactionRepository.class);
    private final TransferService transfers = new TransferService(users, walletService, transactions,
            mock(MerchantRepository.class), mock(com.innbucks.loyaltyservice.integration.MemberActivityNotifier.class));

    private LoyaltyUser customer;

    @BeforeEach
    void seed() {
        customer = new LoyaltyUser();
        customer.setId(SENDER_ID);
        customer.setTenantId(TENANT);
        customer.setPhoneNumber(CUSTOMER_PHONE);
        customer.setStatus(LoyaltyUser.Status.ACTIVE);
        customer.setMerchantId(UUID.randomUUID());
        when(loyaltyUsers.findById(SENDER_ID)).thenReturn(Optional.of(customer));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    // ---- requireCallerOwns: transfer, transfer-QR issue, QR consume ------

    @Test
    void theStrictOwnerCheck_refusesEveryTokenThatDoesNotProveThePhone() {
        for (String[] roles : UNPROVEN) {
            as(CUSTOMER_PHONE, roles);
            assertThatThrownBy(() -> users.requireCallerOwns(customer))
                    .as(String.join("+", roles))
                    .isInstanceOfSatisfying(LoyaltyException.class,
                            e -> assertThat(e.getCode()).isEqualTo("NOT_WALLET_OWNER"));
        }
    }

    @Test
    void theStrictOwnerCheck_admitsTheCustomer_onAnyCustomerSession() {
        as(CUSTOMER_PHONE, "ROLE_CUSTOMER");
        assertThatCode(() -> users.requireCallerOwns(customer)).doesNotThrowAnyException();
        // The loyalty-otp / loyalty-session token, as JwtFilter shapes it.
        as(CUSTOMER_PHONE, "ROLE_CUSTOMER", "SERVICE_LOYALTY-OTP", "TIER_1", "VERIFIED");
        assertThatCode(() -> users.requireCallerOwns(customer)).doesNotThrowAnyException();
    }

    @Test
    void aPointsTransfer_byAShopAdminMadeOnTheCustomersNumber_movesNothing() {
        // The review finding: a merchant admin creates a SHOP_ADMIN with the
        // customer's number and its own email, signs in, and transfers.
        as(CUSTOMER_PHONE, "ROLE_SHOP_ADMIN");

        assertThatThrownBy(() -> transfers.transfer(TENANT,
                new Dtos.TransferRequest(SENDER_ID, RECIPIENT_ID, null, new BigDecimal("50"), "x")))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        e -> assertThat(e.getCode()).isEqualTo("NOT_WALLET_OWNER"));

        verifyNoInteractions(walletService);
        verify(transactions, never()).save(any());
        verify(loyaltyUsers, never()).findById(RECIPIENT_ID);
    }

    @Test
    void aPointsTransfer_byTheCustomer_isStillAllowedPastTheOwnerCheck() {
        as(CUSTOMER_PHONE, "ROLE_CUSTOMER");
        LoyaltyUser recipient = new LoyaltyUser();
        recipient.setId(RECIPIENT_ID);
        recipient.setTenantId(TENANT);
        recipient.setPhoneNumber(RECIPIENT_PHONE);
        when(loyaltyUsers.findById(RECIPIENT_ID)).thenReturn(Optional.of(recipient));
        com.innbucks.loyaltyservice.entity.Wallet from = new com.innbucks.loyaltyservice.entity.Wallet();
        from.setId(UUID.randomUUID());
        from.setPhoneNumber(CUSTOMER_PHONE);
        com.innbucks.loyaltyservice.entity.Wallet to = new com.innbucks.loyaltyservice.entity.Wallet();
        to.setId(UUID.randomUUID());
        to.setPhoneNumber(RECIPIENT_PHONE);
        when(walletService.mainWallet(CUSTOMER_PHONE)).thenReturn(from);
        when(walletService.mainWallet(RECIPIENT_PHONE)).thenReturn(to);
        when(walletService.apply(any(), any(), any(), any(), any())).thenReturn(new BigDecimal("50"));
        when(walletService.totalBalance(any())).thenReturn(new BigDecimal("50"));

        transfers.transfer(TENANT, new Dtos.TransferRequest(SENDER_ID, RECIPIENT_ID, null, new BigDecimal("50"), "x"));

        verify(walletService, org.mockito.Mockito.times(2)).apply(any(), any(), any(), any(), any());
    }

    // ---- requireCallerOwnsOrIsAdmin: GET /users/{id}/transactions -------

    @Test
    void theOwnerOrAdminCheck_refusesACashierOrGateSession_carryingTheCustomersNumber() {
        for (String[] roles : new String[][] {{"ROLE_SHOP_USER"}, {"ROLE_GATE_SCANNER"}, {"ROLE_SALES_AGENT"}}) {
            as(CUSTOMER_PHONE, roles);
            assertThatThrownBy(() -> users.requireCallerOwnsOrIsAdmin(customer))
                    .as(String.join("+", roles))
                    .isInstanceOfSatisfying(LoyaltyException.class,
                            e -> assertThat(e.getCode()).isEqualTo("NOT_WALLET_OWNER"));
        }
    }

    @Test
    void theOwnerOrAdminCheck_keepsItsAdminBypass_andItsOwner() {
        for (String role : new String[] {"ROLE_SUPER_ADMIN", "ROLE_MERCHANT_ADMIN", "ROLE_SHOP_ADMIN"}) {
            as(null, role);
            assertThatCode(() -> users.requireCallerOwnsOrIsAdmin(customer)).as(role).doesNotThrowAnyException();
        }
        as(CUSTOMER_PHONE, "ROLE_CUSTOMER");
        assertThatCode(() -> users.requireCallerOwnsOrIsAdmin(customer)).doesNotThrowAnyException();
    }

    // ---- requireCallerMayRedeemForPhone: POST /loyalty/redeem -------------

    @Test
    void theBurnCheck_refusesAGateSession_carryingTheCustomersNumber() {
        // A gate session holds no burn role; with the raw phone it passed as the
        // wallet's owner.
        as(CUSTOMER_PHONE, "ROLE_GATE_SCANNER");
        assertThatThrownBy(() -> users.requireCallerMayRedeemForPhone(CUSTOMER_PHONE))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        e -> assertThat(e.getCode()).isEqualTo("NOT_WALLET_OWNER"));
        assertThatThrownBy(() -> users.requireCallerMayRedeemFor(customer))
                .isInstanceOf(LoyaltyException.class);
    }

    @Test
    void theBurnCheck_isUnchangedForTheTill_andTheCustomer() {
        // Staff pass on their role, phone or no phone: a till (a POS key's token
        // carries no phone at all) is untouched by FC-77.
        for (String role : new String[] {"ROLE_SHOP_USER", "ROLE_SHOP_ADMIN", "ROLE_MERCHANT_ADMIN",
                "ROLE_SUPER_ADMIN"}) {
            as(null, role);
            assertThatCode(() -> users.requireCallerMayRedeemForPhone(CUSTOMER_PHONE)).as(role)
                    .doesNotThrowAnyException();
            as("+263779990001", role);
            assertThatCode(() -> users.requireCallerMayRedeemForPhone(CUSTOMER_PHONE)).as(role)
                    .doesNotThrowAnyException();
        }
        as(CUSTOMER_PHONE, "ROLE_CUSTOMER");
        assertThatCode(() -> users.requireCallerMayRedeemForPhone(CUSTOMER_PHONE)).doesNotThrowAnyException();
        as(CUSTOMER_PHONE, "ROLE_CUSTOMER");
        assertThatThrownBy(() -> users.requireCallerMayRedeemForPhone(RECIPIENT_PHONE))
                .isInstanceOf(LoyaltyException.class);
    }

    private static void as(String phone, String... authorities) {
        var auth = new UsernamePasswordAuthenticationToken("caller@test.local", null,
                Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList());
        auth.setDetails(new CallerDetails(UUID.randomUUID(), UUID.randomUUID(), phone, UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }
}
