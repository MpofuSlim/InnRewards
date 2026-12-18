package com.innbucks.loyaltyservice.config;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.innbucks.loyaltyservice.entity.VoucherPartner;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.CallerSummary;
import com.innbucks.loyaltyservice.security.PartnerRequest;
import com.innbucks.loyaltyservice.security.SupportPermissions;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The access log names the caller (2026-12-18, "See who did it" in CLAUDE.md):
 * one INFO line per request, with the caller's kind, a non-secret id, the
 * token's shop and merchant, nginx's X-Real-IP (never X-Forwarded-For), a
 * cleaned user agent and a refusal's code. Never a token, an email or a whole
 * phone.
 */
class HttpAccessLogCallerTest {

    private static final UUID USER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID SHOP = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID MERCHANT = UUID.fromString("33333333-3333-3333-3333-333333333333");

    private Logger logger;
    private ListAppender<ILoggingEvent> appender;
    private Filter filter;

    @BeforeEach
    void setUp() {
        logger = (Logger) LoggerFactory.getLogger(HttpAccessLogFilter.class);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        filter = new HttpAccessLogFilter().httpAccessLogFilterRegistration().getFilter();
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(appender);
    }

    @Test
    void oneInfoLinePerRequest_theStartLineIsDebug() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/loyalty/shops");
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> { });

        List<ILoggingEvent> info = appender.list.stream()
                .filter(e -> e.getLevel().isGreaterOrEqual(Level.INFO)).toList();
        assertThat(info).hasSize(1);
        assertThat(info.get(0).getFormattedMessage()).startsWith("<< GET /loyalty/shops status=200 duration=")
                .contains("caller=anonymous caller_id=- shop=- merchant=- ip=- ua=\"-\"");
        assertThat(appender.list).noneMatch(e -> e.getLevel() == Level.INFO
                && e.getFormattedMessage().startsWith(">>"));
    }

    @Test
    void aPosKey_isNamedByItsKeyId_withItsShopAndMerchant() throws Exception {
        String line = run(auth("pos-key:" + USER, USER, SHOP, MERCHANT, null, "ROLE_SHOP_USER"), null);
        assertThat(line).contains("caller=pos_key caller_id=" + USER + " shop=" + SHOP + " merchant=" + MERCHANT);
    }

    @Test
    void aCustomerWithNoUserId_isNamedByAMaskedPhone_neverTheWholeNumber() throws Exception {
        String line = run(auth("+263771234567", null, null, null, "+263771234567", "ROLE_CUSTOMER"), null);
        assertThat(line).contains("caller=customer caller_id=****4567").doesNotContain("771234567");
    }

    @Test
    void aStaffMemberWithNoUserId_isNamedByAHashOfTheSubject_neverTheEmail() throws Exception {
        String line = run(auth("admin@merchant.example", null, null, null, null, "ROLE_MERCHANT_ADMIN"), null);
        assertThat(line).containsPattern("caller=staff caller_id=sub#[0-9a-f]{12} ")
                .doesNotContain("admin@merchant.example");
    }

    @Test
    void aSupportAgent_isSupport_butSuperAdminHoldingTheSamePermissionIsStaff() throws Exception {
        assertThat(run(auth("agent@bank.example", USER, null, null, null, "ROLE_CALL_CENTER_AGENT",
                SupportPermissions.READ), null)).contains("caller=support caller_id=" + USER);
        assertThat(run(auth("owner@innbucks.example", USER, null, null, null, "ROLE_SUPER_ADMIN",
                SupportPermissions.READ), null)).contains("caller=staff caller_id=" + USER);
    }

    @Test
    void aPartnerRequest_isNamedByThePartnerId() throws Exception {
        VoucherPartner partner = new VoucherPartner();
        UUID partnerId = UUID.randomUUID();
        ReflectionTestUtils.setField(partner, "id", partnerId);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/loyalty/partner/vouchers/generate");
        request.setAttribute(PartnerRequest.ATTRIBUTE, new PartnerRequest(partner, "kid", "generate", "jti", null));
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> { });
        assertThat(lastLine()).contains("caller=partner caller_id=" + partnerId);
    }

    @Test
    void theAddressIsXRealIp_neverXForwardedFor_andNeverResolved() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/loyalty/shops");
        request.addHeader("X-Forwarded-For", "198.51.100.9");
        request.addHeader("X-Real-IP", "203.0.113.7");
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> { });
        assertThat(lastLine()).contains("ip=203.0.113.7").doesNotContain("198.51.100.9");

        MockHttpServletRequest named = new MockHttpServletRequest("GET", "/loyalty/shops");
        named.addHeader("X-Real-IP", "attacker.example");
        filter.doFilter(named, new MockHttpServletResponse(), (req, res) -> { });
        assertThat(lastLine()).contains("ip=-");

        MockHttpServletRequest v6 = new MockHttpServletRequest("GET", "/loyalty/shops");
        v6.addHeader("X-Real-IP", "2001:db8::1");
        filter.doFilter(v6, new MockHttpServletResponse(), (req, res) -> { });
        assertThat(lastLine()).contains("ip=2001:db8:0:0:0:0:0:1");
    }

    @Test
    void theUserAgent_cannotForgeOrBreakTheLine() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/loyalty/shops");
        request.addHeader("User-Agent", "bot\" caller=staff\r\n<< GET /x" + "a".repeat(300));
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> { });
        String line = lastLine();
        assertThat(line).doesNotContain("\n").doesNotContain("\r").contains("ua=\"bot? caller=staff??<< GET /x");
        String ua = line.substring(line.indexOf("ua=\"") + 4, line.length() - 1);
        assertThat(ua).hasSize(HttpAccessLogFilter.MAX_USER_AGENT).doesNotContain("\"");
    }

    @Test
    void aRefusal_putsItsCodeOnTheLine() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/loyalty/vouchers/x/revoke");
        FilterChain chain = (req, res) -> {
            req.setAttribute(HttpAccessLogFilter.REFUSAL_CODE_ATTRIBUTE, "REVOKE_LIMIT_EXCEEDED");
            ((MockHttpServletResponse) res).setStatus(429);
        };
        filter.doFilter(request, new MockHttpServletResponse(), chain);
        assertThat(lastLine()).contains("status=429").contains(" code=REVOKE_LIMIT_EXCEEDED ");
    }

    private String run(UsernamePasswordAuthenticationToken auth, String realIp) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/loyalty/shops");
        if (realIp != null) {
            request.addHeader("X-Real-IP", realIp);
        }
        // What JwtFilter does: the access log runs outside the security chain.
        filter.doFilter(request, new MockHttpServletResponse(),
                (req, res) -> req.setAttribute(CallerSummary.AUTHENTICATION_ATTRIBUTE, auth));
        return lastLine();
    }

    private String lastLine() {
        return appender.list.stream().filter(e -> e.getLevel().isGreaterOrEqual(Level.INFO))
                .reduce((a, b) -> b).orElseThrow().getFormattedMessage();
    }

    private static UsernamePasswordAuthenticationToken auth(String subject, UUID userId, UUID shopId,
                                                            UUID merchantId, String phone, String... authorities) {
        var auth = new UsernamePasswordAuthenticationToken(subject, null,
                Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList());
        auth.setDetails(new CallerDetails(merchantId, shopId, phone, userId, null, true));
        return auth;
    }
}
