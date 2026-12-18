package com.innbucks.loyaltyservice.config;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The access log never prints a voucher code (FC-79). The customer's app calls
 * {@code POST /loyalty/vouchers/codes/{code}/viewed} every time it shows a
 * voucher, and the report reads take a code in the path and in {@code ?q=}; the
 * log line went to stdout, the log store and Sentry's breadcrumbs whole.
 */
class HttpAccessLogVoucherCodeTest {

    private static final String CODE = "4829137605128368";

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
    void theViewedReceipt_isLoggedWithoutItsCode() throws Exception {
        List<String> lines = run("POST", "/loyalty/vouchers/codes/" + CODE + "/viewed", null);

        // One line per request since 2026-12-18 (the start line is DEBUG).
        assertThat(lines).hasSize(1);
        assertThat(lines).allSatisfy(line -> assertThat(line).doesNotContain(CODE));
        assertThat(lines.get(0)).startsWith("<< POST /loyalty/vouchers/codes/****/viewed status=");
    }

    @Test
    void theVoucherDetailByCode_andTheReportSearch_areLoggedWithoutTheCode() throws Exception {
        assertThat(run("GET", "/loyalty/reports/vouchers/detail/" + CODE, null))
                .allSatisfy(line -> assertThat(line).doesNotContain(CODE));
        List<String> search = run("GET", "/loyalty/reports/vouchers/tenant", "status=ISSUED&q=" + CODE);
        assertThat(search).allSatisfy(line -> assertThat(line).doesNotContain(CODE));
        assertThat(search.get(0)).startsWith("<< GET /loyalty/reports/vouchers/tenant?status=ISSUED&q=*** status=");
    }

    @Test
    void anOrdinaryCall_isLoggedAsBefore() throws Exception {
        assertThat(run("GET", "/loyalty/reports/vouchers/tenant", "status=ISSUED&page=0").get(0))
                .startsWith("<< GET /loyalty/reports/vouchers/tenant?status=ISSUED&page=0 status=");
        assertThat(run("GET", "/loyalty/reports/user/phone/%2B263771234567", "phone=0771234567").get(0))
                .startsWith("<< GET /loyalty/reports/user/phone/%2B263771234567?phone=*** status=");
    }

    private List<String> run(String method, String uri, String query) throws Exception {
        appender.list.clear();
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.setQueryString(query);
        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
        // INFO and above: what production logs.
        return appender.list.stream()
                .filter(e -> e.getLevel().isGreaterOrEqual(ch.qos.logback.classic.Level.INFO))
                .map(ILoggingEvent::getFormattedMessage).toList();
    }
}
