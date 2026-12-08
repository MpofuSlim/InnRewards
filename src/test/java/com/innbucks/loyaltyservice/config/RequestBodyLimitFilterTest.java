package com.innbucks.loyaltyservice.config;

import com.innbucks.loyaltyservice.exception.RequestBodyTooLargeException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * FC-81: the service's own request-body bound. A declared length over it is
 * refused before a byte is read; a chunked body is counted while it is read; a
 * multipart upload keeps the servlet's multipart limits; and the limit can never
 * be configured above the api-gateway's 2 MiB.
 */
class RequestBodyLimitFilterTest {

    private static final long LIMIT = 1024;

    private final RequestBodyLimitFilter.Limit filter = new RequestBodyLimitFilter.Limit(LIMIT);

    @Test
    void aDeclaredLengthOverTheLimit_is413_andNothingIsRead() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/loyalty/session/refresh");
        request.setContentType("application/json");
        request.setContent(new byte[(int) LIMIT + 1]);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<Object> reached = new AtomicReference<>();
        filter.doFilter(request, response, (req, res) -> reached.set(req));

        assertThat(reached.get()).isNull();
        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(response.getHeader("Connection")).isEqualTo("close");
        assertThat(response.getContentAsString()).isEqualTo(
                "{\"code\":\"413 CONTENT_TOO_LARGE\",\"message\":\"The request body is too large. "
                        + "Send at most 1024 bytes.\",\"data\":null}");
    }

    @Test
    void aBodyAtTheLimit_passesUntouched() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/loyalty/transactions");
        request.setContentType("application/json");
        request.setContent(new byte[(int) LIMIT]);
        AtomicReference<Object> reached = new AtomicReference<>();
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> reached.set(req));
        assertThat(reached.get()).isSameAs(request);
    }

    @Test
    void multipart_isExempt() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/loyalty/vouchers/lists");
        request.setContentType("multipart/form-data; boundary=x");
        request.setContent(new byte[(int) LIMIT * 4]);
        AtomicReference<Object> reached = new AtomicReference<>();
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> reached.set(req));
        assertThat(reached.get()).isSameAs(request);
    }

    @Test
    void aChunkedBody_isCountedWhileRead_andRefusedPastTheLimit() throws Exception {
        MockHttpServletRequest request = chunked(new byte[(int) LIMIT + 50]);
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain readsAll = (req, res) -> ((HttpServletRequest) req).getInputStream().readAllBytes();
        filter.doFilter(request, response, readsAll);
        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(response.getContentAsString()).contains("413 CONTENT_TOO_LARGE");
    }

    @Test
    void aChunkedBodyWithinTheLimit_readsWhole() throws Exception {
        MockHttpServletRequest request = chunked(new byte[(int) LIMIT]);
        AtomicReference<byte[]> read = new AtomicReference<>();
        filter.doFilter(request, new MockHttpServletResponse(),
                (req, res) -> read.set(((HttpServletRequest) req).getInputStream().readAllBytes()));
        assertThat(read.get()).hasSize((int) LIMIT);
    }

    @Test
    void theCountingStream_throwsTheTypedException() {
        RequestBodyLimitFilter.CountingStream stream =
                new RequestBodyLimitFilter.CountingStream(stream(new byte[20]), 10);
        assertThatThrownBy(stream::readAllBytes).isInstanceOf(RequestBodyTooLargeException.class);
    }

    @Test
    void theLimit_staysAtOrBelowTheGatewaysCap() {
        assertThat(new RequestBodyLimitFilter(RequestBodyLimitFilter.DEFAULT_MAX_BYTES)).isNotNull();
        assertThat(new RequestBodyLimitFilter(2L * 1024 * 1024)).isNotNull();
        assertThatThrownBy(() -> new RequestBodyLimitFilter(2L * 1024 * 1024 + 1))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new RequestBodyLimitFilter(0)).isInstanceOf(IllegalStateException.class);
    }

    private static MockHttpServletRequest chunked(byte[] body) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/loyalty/transactions") {
            @Override
            public long getContentLengthLong() {
                return -1;
            }

            @Override
            public int getContentLength() {
                return -1;
            }

            @Override
            public ServletInputStream getInputStream() {
                return stream(body);
            }
        };
        request.setContentType("application/json");
        return request;
    }

    private static ServletInputStream stream(byte[] body) {
        ByteArrayInputStream in = new ByteArrayInputStream(body);
        return new ServletInputStream() {
            @Override
            public int read() {
                return in.read();
            }

            @Override
            public int read(byte[] b, int off, int len) {
                return in.read(b, off, len);
            }

            @Override
            public boolean isFinished() {
                return in.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener listener) {
            }
        };
    }
}
