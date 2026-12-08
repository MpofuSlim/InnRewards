package com.innbucks.loyaltyservice.config;

import com.innbucks.loyaltyservice.exception.RequestBodyTooLargeException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * The service's own bound on a request body (FC-81): at most
 * {@code loyalty.http.max-request-body-bytes} (1 MiB by default) for anything
 * that is not {@code multipart/*}, answered {@code 413} in the {@code ApiResult}
 * envelope.
 *
 * <p>Nothing else bounded a JSON body here: Jackson reads strings of up to 20
 * million characters, and Tomcat's {@code maxPostSize} covers form posts only, so
 * any caller (the session refresh and logout need no token) could make a request
 * thread read and parse tens of megabytes. The api-gateway caps JSON at 2 MiB
 * since FC-86; this is the service's own bound behind it, so it must stay at or
 * below that, and the configuration refuses a larger one.
 *
 * <ul>
 *   <li><b>A declared {@code Content-Length} over the limit</b> is refused
 *       before a byte is read (and the connection closed, so nobody reads the
 *       rest).</li>
 *   <li><b>A body with no declared length</b> (chunked) is counted while it is
 *       read: the stream throws {@link RequestBodyTooLargeException} at the byte
 *       past the limit, which the reader (Jackson, through Spring MVC) reports
 *       and {@code GlobalExceptionHandler} turns into the same 413. If nothing on
 *       the way handled it, this filter writes the 413 itself.</li>
 *   <li><b>{@code multipart/*} is exempt</b>: the voucher list and shop CSV
 *       uploads have the servlet's multipart limits, which answer their own 413.</li>
 * </ul>
 *
 * <p>Nothing a client legitimately sends comes near 1 MiB: the largest JSON body
 * is a bulk voucher issue (one request, a quantity, not a list), the partner
 * voucher API stops at 16 KB in its own filter, and the lists that can be long
 * (voucher lists, shop staff) are multipart files.
 */
@Configuration
@Slf4j
public class RequestBodyLimitFilter {

    /** The default, 1 MiB. */
    public static final long DEFAULT_MAX_BYTES = 1024L * 1024L;

    /** The api-gateway's JSON cap since FC-86: the service's bound never exceeds it. */
    public static final long GATEWAY_MAX_BYTES = 2L * 1024L * 1024L;

    public static final String CODE = "413 CONTENT_TOO_LARGE";

    private final long maxBytes;

    public RequestBodyLimitFilter(
            @Value("${loyalty.http.max-request-body-bytes:" + DEFAULT_MAX_BYTES + "}") long maxBytes) {
        if (maxBytes <= 0 || maxBytes > GATEWAY_MAX_BYTES) {
            throw new IllegalStateException("loyalty.http.max-request-body-bytes must be between 1 and "
                    + GATEWAY_MAX_BYTES + " (the api-gateway's own cap); it is " + maxBytes);
        }
        this.maxBytes = maxBytes;
    }

    /** The message of the 413, naming the limit. */
    public static String message(long limit) {
        return "The request body is too large. Send at most " + limit + " bytes.";
    }

    @Bean
    public FilterRegistrationBean<OncePerRequestFilter> requestBodyLimitFilterRegistration() {
        FilterRegistrationBean<OncePerRequestFilter> reg = new FilterRegistrationBean<>(new Limit(maxBytes));
        // After CorrelationIdFilter and HttpAccessLogFilter, so a 413 carries the
        // correlation id and is in the access log; well before Spring Security
        // (-100), so no filter in the chain reads an unbounded body.
        reg.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);
        reg.addUrlPatterns("/*");
        return reg;
    }

    /** The filter itself; package-visible for tests. */
    static final class Limit extends OncePerRequestFilter {

        private final long maxBytes;

        Limit(long maxBytes) {
            this.maxBytes = maxBytes;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                        FilterChain chain) throws ServletException, IOException {
            String contentType = request.getContentType();
            if (contentType != null && contentType.toLowerCase(Locale.ROOT).startsWith("multipart/")) {
                chain.doFilter(request, response);
                return;
            }
            long declared = request.getContentLengthLong();
            if (declared > maxBytes) {
                log.info("Request body refused: declared {} bytes, limit {}", declared, maxBytes);
                response.setHeader("Connection", "close");
                write(response, maxBytes);
                return;
            }
            if (declared >= 0) {
                // The container delivers no more than a declared length.
                chain.doFilter(request, response);
                return;
            }
            try {
                chain.doFilter(new Counted(request, maxBytes), response);
            } catch (IOException | ServletException | RuntimeException e) {
                if (RequestBodyTooLargeException.in(e) != null && !response.isCommitted()) {
                    log.info("Request body refused: more than {} bytes with no declared length", maxBytes);
                    response.resetBuffer();
                    response.setHeader("Connection", "close");
                    write(response, maxBytes);
                    return;
                }
                throw e;
            }
        }

        private static void write(HttpServletResponse response, long limit) throws IOException {
            response.setStatus(413);
            response.setContentType("application/json");
            response.setCharacterEncoding("UTF-8");
            response.getWriter().write("{\"code\":\"" + CODE + "\",\"message\":\"" + message(limit)
                    + "\",\"data\":null}");
        }
    }

    /** A request whose body stream throws past {@code maxBytes}. */
    static final class Counted extends HttpServletRequestWrapper {

        private final long maxBytes;
        private CountingStream stream;
        private BufferedReader reader;

        Counted(HttpServletRequest request, long maxBytes) {
            super(request);
            this.maxBytes = maxBytes;
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            if (stream == null) {
                stream = new CountingStream(super.getInputStream(), maxBytes);
            }
            return stream;
        }

        @Override
        public BufferedReader getReader() throws IOException {
            if (reader == null) {
                String encoding = getCharacterEncoding();
                Charset charset = encoding == null ? StandardCharsets.ISO_8859_1 : Charset.forName(encoding);
                reader = new BufferedReader(new InputStreamReader(getInputStream(), charset));
            }
            return reader;
        }
    }

    /** Counts bytes read and throws {@link RequestBodyTooLargeException} past the limit. */
    static final class CountingStream extends ServletInputStream {

        private final ServletInputStream in;
        private final long maxBytes;
        private long count;

        CountingStream(ServletInputStream in, long maxBytes) {
            this.in = in;
            this.maxBytes = maxBytes;
        }

        private void add(long n) throws RequestBodyTooLargeException {
            if (n > 0) {
                count += n;
                if (count > maxBytes) {
                    throw new RequestBodyTooLargeException(maxBytes);
                }
            }
        }

        @Override
        public int read() throws IOException {
            int b = in.read();
            if (b >= 0) {
                add(1);
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = in.read(b, off, len);
            add(n);
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            long skipped = in.skip(n);
            add(skipped);
            return skipped;
        }

        @Override
        public boolean isFinished() {
            return in.isFinished();
        }

        @Override
        public boolean isReady() {
            return in.isReady();
        }

        @Override
        public void setReadListener(ReadListener listener) {
            in.setReadListener(listener);
        }

        @Override
        public int available() throws IOException {
            return in.available();
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }
}
