package com.innbucks.loyaltyservice.security;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.VoucherPartnerProperties;
import com.innbucks.loyaltyservice.util.RequestPaths;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * FC-81: every filter that decides on the path decides on the DECODED path
 * Spring Security and Spring MVC match, never the raw {@code getRequestURI()}.
 * Before the fix {@code /loyalty/%70ublic/...} skipped the public-surface key
 * gate while Spring Security matched it as {@code /loyalty/public/...} and the
 * controller served it; {@code /loyalty/partner/vouchers/%67enerate} skipped the
 * partner filter (its 404 when switched off and its 16 KB bound).
 */
class DecodedPathFiltersTest {

    private static final String KEY = "test-public-api-key-value";

    private static MockHttpServletRequest request(String method, String rawUri) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, rawUri);
        request.setRequestURI(rawUri);
        return request;
    }

    @Test
    void theApplicationPath_isDecoded_withMatrixParametersAndDoubleSlashesRemoved() {
        assertThat(RequestPaths.applicationPath(request("GET", "/loyalty/%70ublic/x"))).isEqualTo("/loyalty/public/x");
        assertThat(RequestPaths.applicationPath(request("GET", "/loyalty/%70%75%62%6C%69%63")))
                .isEqualTo("/loyalty/public");
        assertThat(RequestPaths.applicationPath(request("GET", "/loyalty;x=1/public/x")))
                .isEqualTo("/loyalty/public/x");
        assertThat(RequestPaths.applicationPath(request("GET", "/loyalty//public/x"))).isEqualTo("/loyalty/public/x");
    }

    @Test
    void thePublicKeyGate_coversEveryEncodingOfThePrefix() throws Exception {
        PublicTestApiKeyFilter filter = new PublicTestApiKeyFilter(true, KEY,
                new LoyaltyMetrics(new SimpleMeterRegistry()));
        for (String uri : new String[] {
                "/loyalty/public/customers/0771234567/wallet",
                "/loyalty/%70ublic/customers/0771234567/wallet",
                "/loyalty/%70%75%62%6c%69%63/customers/0771234567/wallet",
                "/%6Coyalty/public/customers/0771234567/wallet",
                "/loyalty/public;v=1/customers/0771234567/wallet",
                "/loyalty//public/customers/0771234567/wallet"}) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();
            filter.doFilter(request("GET", uri), response, chain);
            assertThat(response.getStatus()).as(uri).isEqualTo(401);
            assertThat(chain.getRequest()).as(uri + " must not reach the handler").isNull();
        }
        // A sibling that only shares the letters is still not covered.
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request("GET", "/loyalty/%70ublicity"), new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).isNotNull();
    }

    @Test
    void thePublicSurfaceOff_is404_forAnEncodedPathToo() throws Exception {
        PublicTestApiKeyFilter filter = new PublicTestApiKeyFilter(false, "",
                new LoyaltyMetrics(new SimpleMeterRegistry()));
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request("POST", "/loyalty/%70ublic/customers/0771234567/points/send"), response, chain);
        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void thePartnerFilter_runsOnAnEncodedOperation() throws Exception {
        VoucherPartnerProperties off = new VoucherPartnerProperties(false, "aud", null, null, null, null, null,
                null, null, null, null, null, null, null, null);
        VoucherPartnerAuthFilter filter = new VoucherPartnerAuthFilter(off, mock(PartnerRequestVerifier.class),
                new LoyaltyMetrics(new SimpleMeterRegistry()));
        for (String uri : new String[] {
                "/loyalty/partner/vouchers/generate",
                "/loyalty/partner/vouchers/%67enerate",
                "/loyalty/%70artner/vouchers/redeem",
                "/loyalty/partner/vouchers/inquir%65"}) {
            MockHttpServletRequest request = request("POST", uri);
            request.setContentType("application/jose");
            request.setContent("x.y.z".getBytes(StandardCharsets.US_ASCII));
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();
            filter.doFilter(request, response, chain);
            assertThat(response.getStatus()).as(uri + ": switched off answers 404 in the filter").isEqualTo(404);
            assertThat(chain.getRequest()).as(uri).isNull();
        }
    }

    @Test
    void theMetricsScrape_andTheJwtSkips_readTheDecodedPath() throws Exception {
        MetricsScrapeAuthFilter scrape = new MetricsScrapeAuthFilter("scrape-token-value");
        MockHttpServletRequest encoded = request("GET", "/actuator/%70rometheus");
        encoded.addHeader("X-Metrics-Token", "scrape-token-value");
        MockFilterChain chain = new MockFilterChain();
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
        try {
            scrape.doFilter(encoded, new MockHttpServletResponse(), chain);
            assertThat(org.springframework.security.core.context.SecurityContextHolder.getContext()
                    .getAuthentication()).isNotNull();
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }
}
