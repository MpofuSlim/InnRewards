package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.exception.LoyaltyDataException;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Reads and validates a voucher-list CSV (V73, FC-64). Pure: no database, no
 * Spring, so every refusal is pinned by a plain unit test.
 *
 * <p><b>All or nothing.</b> Every line is checked before anything is issued,
 * and a list with any bad line is refused whole with every problem listed by
 * line number and column ({@code 400 LIST_INVALID}), so the merchant fixes the
 * file once instead of discovering one problem per upload.
 *
 * <p>Line numbers are the PHYSICAL lines of the file, the header being line 1
 * (what a spreadsheet shows), counted even across blank lines and line breaks
 * inside quoted values. The shop-upload parser drops blank lines without
 * counting them, which would point a merchant at the wrong line.
 */
public final class VoucherListCsv {

    public static final String COL_PHONE = "phone";
    public static final String COL_AMOUNT = "amount";
    public static final String COL_NAME = "name";

    /** Longest name a line may carry: the rule every customer message's name follows (FC-82). */
    public static final int MAX_NAME = com.innbucks.loyaltyservice.util.PersonNames.MAX_LENGTH;
    /** Integer digits a voucher's {@code face_value NUMERIC(19,4)} can hold. */
    private static final int MAX_INTEGER_DIGITS = 15;

    /** The CSV the template endpoint returns: the header and one example line. */
    public static final String TEMPLATE = "phone,amount,name\r\n0771234567,25.00,Tendai Moyo\r\n";

    public static final String LIST_INVALID = "LIST_INVALID";

    private static final Pattern AMOUNT = Pattern.compile("\\d+(\\.\\d+)?");
    /** A phone a spreadsheet turned into a number and shortened: {@code 2.63772E+11}. */
    private static final Pattern SCIENTIFIC = Pattern.compile("\\d(\\.\\d+)?[eE]\\+?\\d+");

    private VoucherListCsv() {
    }

    /** One valid line: the canonical phone, the amount, and the name (null when none). */
    public record Line(int lineNumber, String phone, BigDecimal amount, String name) {
    }

    /** One problem: the line it is on, the column ({@code phone}, {@code amount}, {@code name} or {@code line}), and what to fix. */
    public record LineError(int line, String field, String message) {
    }

    /**
     * Parses and validates {@code bytes}. Throws a {@link LoyaltyException} for a
     * problem with the file as a whole, and a {@link LoyaltyDataException}
     * {@code 400 LIST_INVALID} carrying {@code {"lineCount", "errors"}} when any
     * line is bad. {@code phoneNormalizer} returns the canonical E.164 form, or
     * empty for a number that is not valid for the cell.
     */
    public static List<Line> parse(byte[] bytes, int maxRows, Function<String, Optional<String>> phoneNormalizer) {
        return parse(bytes, maxRows, phoneNormalizer, phone -> true);
    }

    /** What a line whose phone is not a local mobile is told (2026-12-16). */
    public static final String NOT_LOCAL_MOBILE = "Vouchers can only be sent to a local mobile number.";

    /**
     * {@link #parse(byte[], int, Function)}, and a valid phone that
     * {@code localMobile} refuses is a line error ({@link #NOT_LOCAL_MOBILE}): every
     * line of a list is texted its voucher's code (2026-12-16).
     */
    public static List<Line> parse(byte[] bytes, int maxRows, Function<String, Optional<String>> phoneNormalizer,
                                   java.util.function.Predicate<String> localMobile) {
        if (bytes == null || bytes.length == 0) {
            throw LoyaltyException.badRequest("LIST_FILE_REQUIRED",
                    "Attach the list as a CSV file in the `file` part.");
        }
        String text = decode(bytes);
        List<Record> records = records(text);
        if (records.isEmpty()) {
            throw LoyaltyException.badRequest("LIST_FILE_REQUIRED",
                    "The file is empty. Use GET /loyalty/vouchers/lists/template for the expected layout.");
        }

        Record header = records.get(0);
        Map<String, Integer> columns = columns(header);

        List<Record> data = records.subList(1, records.size()).stream()
                .filter(r -> !r.isBlank()).toList();
        if (data.isEmpty()) {
            throw LoyaltyException.badRequest("LIST_EMPTY",
                    "The list has a header but no people on it. Add one line per person.");
        }
        if (data.size() > maxRows) {
            throw LoyaltyException.badRequest("LIST_TOO_MANY_ROWS",
                    "A list can have at most " + maxRows + " people; this one has " + data.size()
                            + ". Split it into lists of " + maxRows + " or fewer, each with its own reference.");
        }

        int width = header.fields().size();
        java.util.Set<Integer> unnamedColumns = new java.util.HashSet<>();
        for (int i = 0; i < width; i++) {
            if (header.fields().get(i).isBlank()) {
                unnamedColumns.add(i);
            }
        }
        int phoneCol = columns.get(COL_PHONE);
        int amountCol = columns.get(COL_AMOUNT);
        Integer nameCol = columns.get(COL_NAME);

        List<LineError> errors = new ArrayList<>();
        List<Line> lines = new ArrayList<>(data.size());
        Map<String, List<Integer>> linesByPhone = new LinkedHashMap<>();
        for (Record r : data) {
            int line = r.line();
            boolean ok = true;
            for (int i = width; i < r.fields().size(); i++) {
                if (!r.fields().get(i).isBlank()) {
                    errors.add(new LineError(line, "line",
                            "This line has more values than the header has columns. "
                                    + "Check for an extra comma, or put the value in quotes."));
                    ok = false;
                    break;
                }
            }
            // A blank header cell is a spreadsheet's trailing empty column, and
            // ignored only while it IS empty: a value under it would otherwise
            // be dropped without a word (a name typed one column too far).
            for (Integer i : unnamedColumns) {
                if (!r.field(i).isBlank()) {
                    errors.add(new LineError(line, "line",
                            "This line has a value in a column with no header. Name the column "
                                    + "(phone, amount or name) or remove the value."));
                    ok = false;
                    break;
                }
            }

            String phone = null;
            String rawPhone = r.field(phoneCol).strip();
            if (rawPhone.isEmpty()) {
                errors.add(new LineError(line, COL_PHONE, "Phone is required."));
                ok = false;
            } else if (SCIENTIFIC.matcher(rawPhone).matches()) {
                errors.add(new LineError(line, COL_PHONE,
                        "This phone number was shortened by the spreadsheet (" + rawPhone + "). "
                                + "Format the phone column as Text and save the file again."));
                ok = false;
            } else {
                Optional<String> canonical = phoneNormalizer.apply(rawPhone);
                if (canonical.isEmpty()) {
                    errors.add(new LineError(line, COL_PHONE, "This is not a valid phone number."));
                    ok = false;
                } else if (!localMobile.test(canonical.get())) {
                    errors.add(new LineError(line, COL_PHONE, NOT_LOCAL_MOBILE));
                    ok = false;
                } else {
                    phone = canonical.get();
                    linesByPhone.computeIfAbsent(phone, p -> new ArrayList<>()).add(line);
                }
            }

            BigDecimal amount = null;
            String rawAmount = r.field(amountCol).strip();
            if (rawAmount.isEmpty()) {
                errors.add(new LineError(line, COL_AMOUNT, "Amount is required."));
                ok = false;
            } else if (!AMOUNT.matcher(rawAmount).matches()) {
                errors.add(new LineError(line, COL_AMOUNT,
                        "Amount must be a number like 25 or 25.50, with no currency sign or thousands separator."));
                ok = false;
            } else {
                BigDecimal parsed = new BigDecimal(rawAmount);
                BigDecimal stripped = parsed.stripTrailingZeros();
                if (parsed.signum() <= 0) {
                    errors.add(new LineError(line, COL_AMOUNT, "Amount must be more than 0."));
                    ok = false;
                } else if (stripped.scale() > 2) {
                    errors.add(new LineError(line, COL_AMOUNT, "Amount can have at most 2 decimal places."));
                    ok = false;
                } else if (stripped.precision() - stripped.scale() > MAX_INTEGER_DIGITS) {
                    errors.add(new LineError(line, COL_AMOUNT, "Amount is too large."));
                    ok = false;
                } else {
                    amount = parsed.setScale(2, java.math.RoundingMode.UNNECESSARY);
                }
            }

            String name = null;
            if (nameCol != null) {
                String rawName = r.field(nameCol).strip();
                if (!rawName.isEmpty()) {
                    if (rawName.length() > MAX_NAME) {
                        errors.add(new LineError(line, COL_NAME,
                                "Name can be at most " + MAX_NAME + " characters."));
                        ok = false;
                    } else if (rawName.codePoints().anyMatch(VoucherListCsv::unsendable)) {
                        errors.add(new LineError(line, COL_NAME,
                                "Name contains a line break or another character a message cannot carry."));
                        ok = false;
                    } else if (com.innbucks.loyaltyservice.util.PersonNames.containsLink(rawName)) {
                        // FC-82: the name goes out from InnBucks' own sender.
                        errors.add(new LineError(line, COL_NAME, "Name can't contain a link or a web address."));
                        ok = false;
                    } else {
                        name = rawName;
                    }
                }
            }
            if (ok) {
                lines.add(new Line(line, phone, amount, name));
            }
        }

        for (Map.Entry<String, List<Integer>> e : linesByPhone.entrySet()) {
            List<Integer> at = e.getValue();
            if (at.size() < 2) {
                continue;
            }
            for (Integer line : at) {
                List<String> others = at.stream().filter(l -> !l.equals(line)).map(String::valueOf).toList();
                errors.add(new LineError(line, COL_PHONE,
                        "The same phone number is also on line " + String.join(", ", others)
                                + ". Each person can be on a list once."));
            }
        }

        if (!errors.isEmpty()) {
            errors.sort(Comparator.comparingInt(LineError::line).thenComparing(LineError::field));
            long badLines = errors.stream().map(LineError::line).distinct().count();
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("lineCount", data.size());
            detail.put("errors", errors);
            throw new LoyaltyDataException(HttpStatus.BAD_REQUEST, LIST_INVALID,
                    "Nothing was issued: " + badLines + (badLines == 1 ? " line has" : " lines have")
                            + " a problem. Fix every line listed and upload the list again.",
                    detail);
        }
        return lines;
    }

    /** A control, line or paragraph separator, or an invisible format character (bidi overrides, zero-width). */
    private static boolean unsendable(int cp) {
        int type = Character.getType(cp);
        return Character.isISOControl(cp)
                || type == Character.FORMAT
                || type == Character.LINE_SEPARATOR
                || type == Character.PARAGRAPH_SEPARATOR;
    }

    private static String decode(byte[] bytes) {
        try {
            String text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
            // Excel's "CSV UTF-8" starts with a byte-order mark.
            return text.startsWith("﻿") ? text.substring(1) : text;
        } catch (CharacterCodingException e) {
            throw LoyaltyException.badRequest("LIST_FILE_UNREADABLE",
                    "The file is not UTF-8 text. Save it as \"CSV UTF-8\" and upload it again.");
        }
    }

    private static Map<String, Integer> columns(Record header) {
        Map<String, Integer> columns = new TreeMap<>();
        for (int i = 0; i < header.fields().size(); i++) {
            String name = header.fields().get(i).strip().toLowerCase(Locale.ROOT);
            if (name.isEmpty()) {
                continue;     // a spreadsheet's trailing empty column
            }
            if (!name.equals(COL_PHONE) && !name.equals(COL_AMOUNT) && !name.equals(COL_NAME)) {
                throw LoyaltyException.badRequest("LIST_HEADER_INVALID",
                        "Unknown column \"" + truncate(name) + "\". The columns are phone, amount and "
                                + "(optional) name.");
            }
            if (columns.put(name, i) != null) {
                throw LoyaltyException.badRequest("LIST_HEADER_INVALID",
                        "The column \"" + name + "\" appears twice in the header.");
            }
        }
        if (!columns.containsKey(COL_PHONE) || !columns.containsKey(COL_AMOUNT)) {
            throw LoyaltyException.badRequest("LIST_HEADER_INVALID",
                    "The first line must be the header, with the columns phone and amount, and optionally name.");
        }
        return columns;
    }

    private static String truncate(String s) {
        return s.length() <= 40 ? s : s.substring(0, 40) + "…";
    }

    /** A record of the file and the physical line it starts on. */
    record Record(int line, List<String> fields) {
        String field(int i) {
            return i < fields.size() ? fields.get(i) : "";
        }

        boolean isBlank() {
            return fields.stream().allMatch(String::isBlank);
        }
    }

    /**
     * RFC 4180: commas, double quotes, {@code ""} for a quote inside quotes,
     * line breaks inside quotes, {@code \r\n} or {@code \n} between records.
     * A quote opens a quoted value only at the START of a field; anywhere else
     * it is a literal character, so {@code 5" pizza} is a value and cannot
     * swallow the lines after it.
     * Every record keeps the physical line it starts on; fully blank lines are
     * kept here and skipped by the caller, so they still count.
     */
    static List<Record> records(String text) {
        List<Record> out = new ArrayList<>();
        List<String> fields = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean inQuotes = false;
        boolean atFieldStart = true;
        int line = 1;
        int recordStart = 1;
        int quoteOpenedOn = 0;
        int n = text.length();
        for (int i = 0; i < n; i++) {
            char ch = text.charAt(i);
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < n && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    if (ch == '\n') {
                        line++;
                    }
                    field.append(ch);
                }
            } else if (ch == '"' && atFieldStart) {
                inQuotes = true;
                atFieldStart = false;
                quoteOpenedOn = line;
            } else if (ch == ',') {
                fields.add(field.toString());
                field.setLength(0);
                atFieldStart = true;
            } else if (ch == '\r' || ch == '\n') {
                if (ch == '\r' && i + 1 < n && text.charAt(i + 1) == '\n') {
                    i++;
                }
                fields.add(field.toString());
                field.setLength(0);
                out.add(new Record(recordStart, List.copyOf(fields)));
                fields.clear();
                line++;
                recordStart = line;
                atFieldStart = true;
            } else {
                field.append(ch);
                atFieldStart = false;
            }
        }
        if (inQuotes) {
            throw LoyaltyException.badRequest("LIST_FILE_UNREADABLE",
                    "A quoted value opened on line " + quoteOpenedOn + " is never closed.");
        }
        if (!field.isEmpty() || !fields.isEmpty()) {
            fields.add(field.toString());
            out.add(new Record(recordStart, List.copyOf(fields)));
        }
        // A header-less blank first line is still the header line: drop leading blank records so
        // "the first line must be the header" stays true only of a file whose first line has content.
        while (!out.isEmpty() && out.get(0).isBlank()) {
            out.remove(0);
        }
        return out;
    }
}
