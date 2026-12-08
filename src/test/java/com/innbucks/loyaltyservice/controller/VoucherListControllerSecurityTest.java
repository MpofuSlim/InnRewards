package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.dto.VoucherListDtos;
import com.innbucks.loyaltyservice.exception.LoyaltyDataException;
import com.innbucks.loyaltyservice.service.VoucherListCsv;
import com.innbucks.loyaltyservice.service.VoucherListService;
import com.innbucks.loyaltyservice.testsupport.ControllerSecurityTestBase;
import com.innbucks.loyaltyservice.testsupport.TestJwtFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The voucher-list endpoints (V73) through the real security chain: who may
 * call them (the /issue roles, never a cashier or a customer), how the
 * multipart form reaches the service, and how a refused list renders.
 */
class VoucherListControllerSecurityTest extends ControllerSecurityTestBase {

    @MockitoBean VoucherListService voucherListService;

    private UUID tenantId;
    private final UUID listId = UUID.randomUUID();
    private final UUID merchantId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        tenantId = newTenant("lists");
    }

    private VoucherListDtos.VoucherListResponse list(boolean replayed) {
        return new VoucherListDtos.VoucherListResponse(listId, "bonus-dec", merchantId, "USD", null, null, 1,
                new BigDecimal("25.00"), Instant.parse("2026-12-08T09:15:00Z"), replayed,
                new VoucherListDtos.Counts(1, 0, 0),
                List.of(new VoucherListDtos.Row(2, "+263771234567", "Tendai Moyo", new BigDecimal("25.00"),
                        UUID.randomUUID(), "QUEUED", null, 0, Instant.parse("2026-12-08T09:15:00Z"), null,
                        null, null, false)));
    }

    private static MockMultipartFile csv() {
        return new MockMultipartFile("file", "list.csv", "text/csv",
                "phone,amount,name\n0771234567,25,Tendai Moyo\n".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void anAdminUpload_reachesTheServiceWithEveryFormField_andAnswers201() throws Exception {
        when(voucherListService.create(eq(tenantId), any(), any()))
                .thenReturn(new VoucherListService.Created(list(false), false));

        mockMvc.perform(multipart("/loyalty/vouchers/lists").file(csv())
                        .param("reference", "bonus-dec")
                        .param("merchantId", merchantId.toString())
                        .param("currency", "USD")
                        .param("senderName", "Head Office")
                        .param("senderPhone", "0782608767")
                        .header("X-Tenant-Id", tenantId.toString())
                        .header("Authorization", bearer(TestJwtFactory.superAdmin(jwtSecret))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("201 CREATED"))
                .andExpect(jsonPath("$.data.replayed").value(false))
                .andExpect(jsonPath("$.data.rows[0].status").value("QUEUED"))
                .andExpect(jsonPath("$.data.rows[0].code").doesNotExist());

        ArgumentCaptor<VoucherListDtos.ListTermsRequest> terms =
                ArgumentCaptor.forClass(VoucherListDtos.ListTermsRequest.class);
        ArgumentCaptor<byte[]> file = ArgumentCaptor.forClass(byte[].class);
        verify(voucherListService).create(eq(tenantId), terms.capture(), file.capture());
        assertThat(terms.getValue()).isEqualTo(new VoucherListDtos.ListTermsRequest(
                merchantId, "bonus-dec", "USD", "Head Office", "0782608767"));
        assertThat(new String(file.getValue(), StandardCharsets.UTF_8)).startsWith("phone,amount,name");
    }

    @Test
    void aRepeatedReference_answers200() throws Exception {
        when(voucherListService.create(eq(tenantId), any(), any()))
                .thenReturn(new VoucherListService.Created(list(true), true));
        mockMvc.perform(multipart("/loyalty/vouchers/lists").file(csv())
                        .param("reference", "bonus-dec")
                        .param("merchantId", merchantId.toString())
                        .header("X-Tenant-Id", tenantId.toString())
                        .header("Authorization", bearer(TestJwtFactory.superAdmin(jwtSecret))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.replayed").value(true));
    }

    @Test
    void aRefusedList_rendersEveryLineError_inData() throws Exception {
        when(voucherListService.create(eq(tenantId), any(), any())).thenThrow(new LoyaltyDataException(
                HttpStatus.BAD_REQUEST, VoucherListCsv.LIST_INVALID, "Nothing was issued: 1 line has a problem.",
                Map.of("lineCount", 1, "errors",
                        List.of(new VoucherListCsv.LineError(2, "amount", "Amount must be more than 0.")))));
        mockMvc.perform(multipart("/loyalty/vouchers/lists").file(csv())
                        .param("reference", "bonus-dec")
                        .param("merchantId", merchantId.toString())
                        .header("X-Tenant-Id", tenantId.toString())
                        .header("Authorization", bearer(TestJwtFactory.superAdmin(jwtSecret))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("LIST_INVALID"))
                .andExpect(jsonPath("$.data.errors[0].line").value(2))
                .andExpect(jsonPath("$.data.errors[0].field").value("amount"))
                .andExpect(jsonPath("$.data.errors[0].message").value("Amount must be more than 0."));
    }

    @Test
    void noToken_is401() throws Exception {
        mockMvc.perform(multipart("/loyalty/vouchers/lists").file(csv()).param("reference", "x")
                        .header("X-Tenant-Id", tenantId.toString()))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/loyalty/vouchers/lists/template"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(voucherListService);
    }

    @Test
    void aCashierOrACustomer_cannotUseAnyOfIt() throws Exception {
        UUID shopId = UUID.randomUUID();
        for (String token : List.of(
                TestJwtFactory.shopUser("till@pizzainn.co.zw", merchantId, shopId, jwtSecret),
                TestJwtFactory.customer("someone@example.com", 1, jwtSecret))) {
            mockMvc.perform(multipart("/loyalty/vouchers/lists").file(csv()).param("reference", "x")
                            .header("X-Tenant-Id", tenantId.toString())
                            .header("Authorization", bearer(token)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/loyalty/vouchers/lists/" + listId)
                            .header("X-Tenant-Id", tenantId.toString())
                            .header("Authorization", bearer(token)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post("/loyalty/vouchers/lists/" + listId + "/resend")
                            .header("X-Tenant-Id", tenantId.toString())
                            .header("Authorization", bearer(token)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/loyalty/vouchers/lists/template")
                            .header("Authorization", bearer(token)))
                    .andExpect(status().isForbidden());
        }
        verifyNoInteractions(voucherListService);
    }

    @Test
    void theTemplate_isACsvDownload_withNoTenantHeader() throws Exception {
        mockMvc.perform(get("/loyalty/vouchers/lists/template")
                        .header("Authorization", bearer(TestJwtFactory.superAdmin(jwtSecret))))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition",
                        "attachment; filename=\"voucher-list-template.csv\""))
                .andExpect(content().string(VoucherListCsv.TEMPLATE));
    }

    @Test
    void getAndResend_reachTheService() throws Exception {
        when(voucherListService.get(tenantId, listId)).thenReturn(list(false));
        when(voucherListService.resend(tenantId, listId))
                .thenReturn(new VoucherListDtos.ResendResponse(0, list(false)));
        String admin = bearer(TestJwtFactory.superAdmin(jwtSecret));
        mockMvc.perform(get("/loyalty/vouchers/lists/" + listId)
                        .header("X-Tenant-Id", tenantId.toString()).header("Authorization", admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(listId.toString()));
        mockMvc.perform(post("/loyalty/vouchers/lists/" + listId + "/resend")
                        .header("X-Tenant-Id", tenantId.toString()).header("Authorization", admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("0 line(s) queued again"))
                .andExpect(jsonPath("$.data.requeued").value(0));
    }
}
