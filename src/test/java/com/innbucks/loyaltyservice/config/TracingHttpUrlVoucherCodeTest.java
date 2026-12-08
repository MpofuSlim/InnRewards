package com.innbucks.loyaltyservice.config;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.http.server.observation.DefaultServerRequestObservationConvention;
import org.springframework.http.server.observation.ServerHttpObservationDocumentation;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The server span's {@code http.url} tag carries no voucher code (FC-79). Spring
 * tags every server observation with the raw request path, and the tracing
 * handler copies every tag onto the span it exports, so the voucher-viewed
 * receipt and the detail-by-code read put a spendable code into the trace
 * store. Driven through a real registry, Spring's own server convention and the
 * filter {@link TracingConfig} registers, in the order Boot wires them.
 */
class TracingHttpUrlVoucherCodeTest {

    private static final String CODE = "4829137605128368";

    @Test
    void theServerSpanTag_losesTheCode() {
        assertThat(httpUrlSeenBySpanHandler("POST", "/loyalty/vouchers/codes/" + CODE + "/viewed"))
                .isEqualTo("/loyalty/vouchers/codes/****/viewed");
        assertThat(httpUrlSeenBySpanHandler("GET", "/loyalty/reports/vouchers/detail/" + CODE))
                .isEqualTo("/loyalty/reports/vouchers/detail/****");
    }

    @Test
    void everyOtherPath_isTaggedAsBefore() {
        assertThat(httpUrlSeenBySpanHandler("POST", "/loyalty/vouchers/redeem"))
                .isEqualTo("/loyalty/vouchers/redeem");
    }

    @Test
    void aContextWithNoUrl_isLeftAlone() {
        Observation.Context context = new Observation.Context();
        assertThat(TracingConfig.withoutVoucherCodes(context)).isSameAs(context);
        assertThat(context.getHighCardinalityKeyValue("http.url")).isNull();
    }

    private static String httpUrlSeenBySpanHandler(String method, String uri) {
        ObservationRegistry registry = ObservationRegistry.create();
        registry.observationConfig().observationFilter(new TracingConfig().voucherCodeFreeHttpUrl());
        AtomicReference<KeyValue> tagged = new AtomicReference<>();
        registry.observationConfig().observationHandler(new ObservationHandler<>() {
            @Override
            public boolean supportsContext(Observation.Context context) {
                return true;
            }

            @Override
            public void onStop(Observation.Context context) {
                tagged.set(context.getHighCardinalityKeyValue("http.url"));
            }
        });
        ServerRequestObservationContext context = new ServerRequestObservationContext(
                new MockHttpServletRequest(method, uri), new MockHttpServletResponse());
        Observation observation = ServerHttpObservationDocumentation.HTTP_SERVLET_SERVER_REQUESTS.observation(
                null, new DefaultServerRequestObservationConvention(), () -> context, registry);
        observation.start();
        observation.stop();
        assertThat(tagged.get()).as("the span handler saw an http.url tag").isNotNull();
        return tagged.get().getValue();
    }
}
