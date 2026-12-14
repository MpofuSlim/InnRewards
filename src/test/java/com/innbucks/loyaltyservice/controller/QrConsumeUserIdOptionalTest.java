package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.exception.GlobalExceptionHandler;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.TenantContext;
import com.innbucks.loyaltyservice.service.EligibilityDeferral;
import com.innbucks.loyaltyservice.service.QrService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.Supplier;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 2026-12-14: {@code userId} on {@code POST /loyalty/qr/consume} is optional for a
 * customer session (the account is the one on its proven phone), and still
 * answered exactly as the required field was for every other caller: the
 * bean-validation 400 naming {@code userId}, before the tenant is resolved.
 */
class QrConsumeUserIdOptionalTest {

    private static final UUID TENANT = UUID.randomUUID();
    private final QrService qrService = mock(QrService.class);
    private final TenantContext tenants = mock(TenantContext.class);
    private MockMvc mvc;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        EligibilityDeferral deferral = mock(EligibilityDeferral.class);
        when(deferral.run(any())).thenAnswer(inv -> ((Supplier<Object>) inv.getArgument(0)).get());
        when(tenants.requireTenantId()).thenReturn(TENANT);
        when(qrService.consume(eq(TENANT), any())).thenReturn(new Dtos.TransactionResponse(UUID.randomUUID(),
                TransactionType.QR_PAY, new BigDecimal("10.00"), BigDecimal.TEN, null, null, null, null, null,
                null, null, Instant.now(), null, "USD", new BigDecimal("10.00")));
        mvc = MockMvcBuilders.standaloneSetup(new QrController(qrService, tenants, deferral))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static void as(String phone, String... roles) {
        var auth = new UsernamePasswordAuthenticationToken("caller", null,
                Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList());
        auth.setDetails(new CallerDetails(null, null, phone, UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private org.springframework.test.web.servlet.ResultActions consumeWithoutUserId() throws Exception {
        return mvc.perform(post("/loyalty/qr/consume").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"qr_2026_e8f7c4d2a1b3\",\"signature\":\"abc\"}"));
    }

    @Test
    void aCustomerSession_mayLeaveUserIdOut() throws Exception {
        as("+263771234567", "ROLE_CUSTOMER");

        consumeWithoutUserId().andExpect(status().isOk());
        verify(qrService).consume(eq(TENANT), argThat(r -> r.userId() == null));
    }

    @Test
    void aStaffSession_withoutUserId_getsTheValidationAnswer_beforeTheTenantIsResolved() throws Exception {
        as("+263771234567", "ROLE_SHOP_ADMIN");

        consumeWithoutUserId()
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("400 BAD_REQUEST"))
                .andExpect(jsonPath("$.message").value("Validation failed"))
                .andExpect(jsonPath("$.data.userId").value("must not be null"));
        verifyNoInteractions(tenants);
        verify(qrService, never()).consume(any(), any());
    }

    @Test
    void aMixedCustomerAndStaffToken_provesNoPhone_andMustStillSendUserId() throws Exception {
        as("+263771234567", "ROLE_CUSTOMER", "ROLE_MERCHANT_ADMIN");

        consumeWithoutUserId()
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.userId").value("must not be null"));
    }
}
