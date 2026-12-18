package com.innbucks.loyaltyservice.controller;

import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.io.Writer;

/**
 * Streams a CSV export straight into the servlet response, and commits the
 * download headers only on the FIRST write.
 *
 * <p>The exports used to build the whole file as one String and return it, so a
 * busy period sat in memory twice (the String and the entities behind it) before
 * a byte left. Writing page by page keeps one page in memory instead.
 *
 * <p><b>Why the headers wait for the first write.</b> The report services raise
 * every refusal (bad range, unknown scope, a merchant or shop the caller does not
 * own) before they write anything. While nothing has been written, the response
 * is untouched, so {@code GlobalExceptionHandler} answers those refusals with its
 * usual JSON error and status. Setting {@code Content-Disposition} up front would
 * have made the browser save that error as {@code transactions.csv}. Once the
 * header row is out, the response is committed; a failure after that point
 * (normally the client going away) truncates the file, which is the only thing
 * a streamed download can do.
 */
final class CsvResponseWriter extends Writer
        implements com.innbucks.loyaltyservice.service.ReportingService.TruncationAware,
        com.innbucks.loyaltyservice.service.ReportingService.RowsWrittenAware {

    /** Set on a response whose export stopped at the row cap (2026-12-17). */
    static final String TRUNCATED_HEADER = "X-Export-Truncated";
    /** The row cap, sent with {@link #TRUNCATED_HEADER}. */
    static final String ROW_LIMIT_HEADER = "X-Export-Row-Limit";

    private final HttpServletResponse response;
    private final String filename;
    private Writer delegate;
    private long rows;

    CsvResponseWriter(HttpServletResponse response, String filename) {
        this.response = response;
        this.filename = filename;
    }

    /**
     * The export will stop at the row cap: say so in a header, which is only
     * possible before the first write (the export probes for it first). The
     * file itself stays a plain CSV, every line a row.
     */
    @Override
    public void truncatedAt(int maxRows) {
        if (delegate == null && !response.isCommitted()) {
            response.setHeader(TRUNCATED_HEADER, "true");
            response.setHeader(ROW_LIMIT_HEADER, Integer.toString(maxRows));
        }
    }

    /** The export says how many data rows it has handed over so far (V87's audit). */
    @Override
    public void rowsWritten(long rows) {
        this.rows = rows;
    }

    /** Data rows written and flushed so far: what reached the client if the export then fails. */
    long rowsWritten() {
        return rows;
    }

    /** True once the first byte was written: the response is committed. */
    boolean started() {
        return delegate != null;
    }

    private Writer delegate() throws IOException {
        if (delegate == null) {
            response.setContentType("text/csv;charset=UTF-8");
            response.setHeader("Content-Disposition", "attachment; filename=\"" + filename + "\"");
            delegate = response.getWriter();
        }
        return delegate;
    }

    @Override
    @SuppressWarnings("resource") // the servlet's own writer: the container closes it, see close()
    public void write(char[] cbuf, int off, int len) throws IOException {
        delegate().write(cbuf, off, len);
    }

    @Override
    @SuppressWarnings("resource") // the servlet's own writer: the container closes it, see close()
    public void write(String str, int off, int len) throws IOException {
        delegate().write(str, off, len);
    }

    @Override
    public void flush() throws IOException {
        if (delegate != null) delegate.flush();
    }

    /**
     * Flushes, and does nothing else. The controllers open this in a
     * try-with-resources, so it also runs when a refusal is thrown before the
     * first write: it must not commit or touch the response then, and it leaves
     * the servlet's own writer for the container to close.
     */
    @Override
    public void close() throws IOException {
        flush();
    }
}
