package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.service.VoucherListCsv;
import com.innbucks.loyaltyservice.testsupport.ControllerSecurityTestBase;
import com.innbucks.loyaltyservice.testsupport.TestJwtFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The voucher-list endpoints (V73) through the real security chain, real
 * services and the test Postgres: who may call them (the /issue roles, never a
 * cashier or a customer), how the multipart form reaches the service, and how a
 * refused list renders.
 *
 * <p><b>No {@code @MockitoBean} of its own, on purpose.</b> Every distinct mock
 * set is a separate cached application context with its own connection pool,
 * and one more pushed CI's Postgres past {@code max_connections}. With none,
 * this class shares the context of the other plain security tests
 * ({@code MeControllerSecurityTest}, {@code InternalMerchantLookupControllerSecurityTest}, …).
 */
class VoucherListControllerSecurityTest extends ControllerSecurityTestBase {

    @Autowired MerchantRepository merchantRepository;

    private UUID tenantId;
    private UUID merchantId;

    @BeforeEach
    void setUp() {
        tenantId = newTenant("lists");
        Merchant m = new Merchant();
        m.setTenantId(tenantId);
        m.setName("Pizza Inn");
        m.setCurrency("USD");
        merchantId = merchantRepository.save(m).getId();
    }

    private static MockMultipartFile csv(String text) {
        return new MockMultipartFile("file", "list.csv", "text/csv", text.getBytes(StandardCharsets.UTF_8));
    }

    private static MockMultipartFile csv() {
        return csv("phone,amount,name\n0771234567,25,Tendai Moyo\n");
    }

    private String admin() {
        return bearer(TestJwtFactory.superAdmin(jwtSecret));
    }

    @Test
    void anAdminUpload_issuesTheList_andItIsReadAndResentByItsId() throws Exception {
        String body = mockMvc.perform(multipart("/loyalty/vouchers/lists").file(csv())
                        .param("reference", "bonus-dec")
                        .param("merchantId", merchantId.toString())
                        .param("currency", "USD")
                        .param("senderName", "Head Office")
                        .param("senderPhone", "0782608767")
                        .header("X-Tenant-Id", tenantId.toString())
                        .header("Authorization", admin()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("201 CREATED"))
                .andExpect(jsonPath("$.message").value("Vouchers issued. Their messages are queued."))
                .andExpect(jsonPath("$.data.replayed").value(false))
                .andExpect(jsonPath("$.data.reference").value("bonus-dec"))
                .andExpect(jsonPath("$.data.senderName").value("Head Office"))
                .andExpect(jsonPath("$.data.senderPhone").value("+263782608767"))
                .andExpect(jsonPath("$.data.rows[0].phone").value("+263771234567"))
                .andExpect(jsonPath("$.data.rows[0].name").value("Tendai Moyo"))
                .andExpect(jsonPath("$.data.rows[0].status").value("QUEUED"))
                .andExpect(jsonPath("$.data.rows[0].code").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        String listId = com.jayway.jsonpath.JsonPath.read(body, "$.data.id");

        mockMvc.perform(get("/loyalty/vouchers/lists/" + listId)
                        .header("X-Tenant-Id", tenantId.toString()).header("Authorization", admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(listId))
                .andExpect(jsonPath("$.data.counts.queued").value(1));
        mockMvc.perform(post("/loyalty/vouchers/lists/" + listId + "/resend")
                        .header("X-Tenant-Id", tenantId.toString()).header("Authorization", admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("0 line(s) queued again"))
                .andExpect(jsonPath("$.data.requeued").value(0));

        // The same reference again: the first list, 200, nothing new.
        mockMvc.perform(multipart("/loyalty/vouchers/lists")
                        .file(csv("phone,amount\n0779999999,999\n"))
                        .param("reference", "bonus-dec")
                        .param("merchantId", merchantId.toString())
                        .header("X-Tenant-Id", tenantId.toString())
                        .header("Authorization", admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(listId))
                .andExpect(jsonPath("$.data.replayed").value(true))
                .andExpect(jsonPath("$.data.rowCount").value(1));
    }

    @Test
    void aRefusedList_rendersEveryLineError_inData() throws Exception {
        mockMvc.perform(multipart("/loyalty/vouchers/lists").file(csv("phone,amount\n0771234567,0\n"))
                        .param("reference", "bad")
                        .param("merchantId", merchantId.toString())
                        .header("X-Tenant-Id", tenantId.toString())
                        .header("Authorization", admin()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("LIST_INVALID"))
                .andExpect(jsonPath("$.data.lineCount").value(1))
                .andExpect(jsonPath("$.data.errors[0].line").value(2))
                .andExpect(jsonPath("$.data.errors[0].field").value("amount"))
                .andExpect(jsonPath("$.data.errors[0].message").value("Amount must be more than 0."));
    }

    @Test
    void aSenderPhoneThatCannotBeStored_isA400_notA409() throws Exception {
        mockMvc.perform(multipart("/loyalty/vouchers/lists").file(csv())
                        .param("reference", "long-sender")
                        .param("merchantId", merchantId.toString())
                        .param("senderPhone", "0".repeat(33))
                        .header("X-Tenant-Id", tenantId.toString())
                        .header("Authorization", admin()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("LIST_SENDER_PHONE_INVALID"));
    }

    @Test
    void noToken_is401() throws Exception {
        mockMvc.perform(multipart("/loyalty/vouchers/lists").file(csv()).param("reference", "x")
                        .header("X-Tenant-Id", tenantId.toString()))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/loyalty/vouchers/lists/template"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void aCashierOrACustomer_cannotUseAnyOfIt() throws Exception {
        UUID shopId = UUID.randomUUID();
        UUID listId = UUID.randomUUID();
        for (String token : List.of(
                TestJwtFactory.shopUser("till@pizzainn.co.zw", merchantId, shopId, jwtSecret),
                TestJwtFactory.customer("someone@example.com", 1, jwtSecret))) {
            mockMvc.perform(multipart("/loyalty/vouchers/lists").file(csv()).param("reference", "x")
                            .param("merchantId", merchantId.toString())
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
        assertThat(jdbc.queryForObject("SELECT count(*) FROM voucher_lists WHERE tenant_id = ?",
                Integer.class, tenantId)).isZero();
    }

    @Test
    void theTemplate_isACsvDownload_withNoTenantHeader() throws Exception {
        mockMvc.perform(get("/loyalty/vouchers/lists/template").header("Authorization", admin()))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition",
                        "attachment; filename=\"voucher-list-template.csv\""))
                .andExpect(content().string(VoucherListCsv.TEMPLATE));
    }

    @Test
    void anotherTenantsList_isNotFound() throws Exception {
        mockMvc.perform(get("/loyalty/vouchers/lists/" + UUID.randomUUID())
                        .header("X-Tenant-Id", tenantId.toString()).header("Authorization", admin()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("voucher list not found"));
    }

    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
}
