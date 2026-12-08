package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.exception.LoyaltyDataException;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.util.MsisdnValidator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** Every refusal of a voucher-list CSV (V73, FC-64), and the lines it accepts. */
class VoucherListCsvTest {

    private static final Function<String, Optional<String>> ZW = raw -> MsisdnValidator.normalizeToE164(raw, "ZW");

    private static List<VoucherListCsv.Line> parse(String csv) {
        return parse(csv, 200);
    }

    private static List<VoucherListCsv.Line> parse(String csv, int maxRows) {
        return VoucherListCsv.parse(csv.getBytes(StandardCharsets.UTF_8), maxRows, ZW);
    }

    @SuppressWarnings("unchecked")
    private static List<VoucherListCsv.LineError> errors(String csv) {
        LoyaltyDataException e = catchThrowableOfType(LoyaltyDataException.class, () -> parse(csv));
        assertThat(e).as("expected LIST_INVALID").isNotNull();
        assertThat(e.getCode()).isEqualTo("LIST_INVALID");
        assertThat(e.getStatus().value()).isEqualTo(400);
        return (List<VoucherListCsv.LineError>) ((Map<String, Object>) e.getData()).get("errors");
    }

    private static void refusedWith(String csv, String code) {
        assertThatThrownBy(() -> parse(csv))
                .isInstanceOf(LoyaltyException.class)
                .isNotInstanceOf(LoyaltyDataException.class)
                .hasFieldOrPropertyWithValue("code", code);
    }

    @Test
    void aValidList_isReadWithCanonicalPhones_amountsAndNames_inFileOrder() {
        List<VoucherListCsv.Line> lines = parse("""
                phone,amount,name
                0771234567,25,Tendai Moyo
                +263772345678,20.5,
                """);
        assertThat(lines).containsExactly(
                new VoucherListCsv.Line(2, "+263771234567", new BigDecimal("25.00"), "Tendai Moyo"),
                new VoucherListCsv.Line(3, "+263772345678", new BigDecimal("20.50"), null));
    }

    @Test
    void columnsMayComeInAnyOrderAndCase_nameIsOptional_andABomIsIgnored() {
        List<VoucherListCsv.Line> lines = parse("﻿Amount, PHONE\r\n10.00,0771234567\r\n");
        assertThat(lines).containsExactly(
                new VoucherListCsv.Line(2, "+263771234567", new BigDecimal("10.00"), null));
    }

    @Test
    void lineNumbersAreThePhysicalLines_blankLinesAndQuotedBreaksIncluded() {
        List<VoucherListCsv.Line> lines = parse("""
                phone,amount,name

                0771234567,5,"Moyo, Tendai"
                0773456789,7,
                """);
        // header 1, blank 2, then 3 and 4
        assertThat(lines).extracting(VoucherListCsv.Line::lineNumber).containsExactly(3, 4);
        assertThat(lines.get(0).name()).isEqualTo("Moyo, Tendai");

        // A line break inside quotes moves every later line down: the record
        // starting on 3 spans 3-4 (and its name cannot be sent), the next is 5.
        List<VoucherListCsv.LineError> errors = errors("""
                phone,amount,name

                0772345678,6,"Two
                lines"
                0773456789,0,
                """);
        assertThat(errors).extracting(VoucherListCsv.LineError::line, VoucherListCsv.LineError::field)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(3, "name"),
                        org.assertj.core.groups.Tuple.tuple(5, "amount"));
    }

    @Test
    void theTemplateIsItselfAValidList() {
        assertThat(parse(VoucherListCsv.TEMPLATE)).hasSize(1);
    }

    @Test
    void anEmptyFile_isRefused() {
        assertThatThrownBy(() -> VoucherListCsv.parse(new byte[0], 200, ZW))
                .hasFieldOrPropertyWithValue("code", "LIST_FILE_REQUIRED");
        assertThatThrownBy(() -> VoucherListCsv.parse(null, 200, ZW))
                .hasFieldOrPropertyWithValue("code", "LIST_FILE_REQUIRED");
        refusedWith("\n\n", "LIST_FILE_REQUIRED");
    }

    @Test
    void aHeaderWithNoLines_isRefused() {
        refusedWith("phone,amount,name\n\n", "LIST_EMPTY");
    }

    @Test
    void theHeaderMustNamePhoneAndAmount_andNothingElse() {
        refusedWith("phone,name\n0771234567,Tendai\n", "LIST_HEADER_INVALID");
        refusedWith("0771234567,25\n", "LIST_HEADER_INVALID");
        refusedWith("phone,amount,nmae\n0771234567,25,Tendai\n", "LIST_HEADER_INVALID");
        refusedWith("phone,amount,phone\n0771234567,25,0771234567\n", "LIST_HEADER_INVALID");
    }

    @Test
    void aTrailingEmptyColumnFromASpreadsheet_isIgnored() {
        assertThat(parse("phone,amount,name,\n0771234567,25,Tendai,\n")).hasSize(1);
    }

    @Test
    void aValueUnderAColumnWithNoHeader_isALineError_neverDroppedSilently() {
        List<VoucherListCsv.LineError> errors = errors("phone,amount,,name\n0771234567,25,Tendai,\n");
        assertThat(errors).singleElement().satisfies(e -> {
            assertThat(e.line()).isEqualTo(2);
            assertThat(e.field()).isEqualTo("line");
            assertThat(e.message()).isEqualTo("This line has a value in a column with no header. "
                    + "Name the column (phone, amount or name) or remove the value.");
        });
    }

    @Test
    void aQuoteInsideAnUnquotedValue_isLiteral_andSwallowsNoLaterLine() {
        List<VoucherListCsv.Line> lines = parse("phone,amount,name\n"
                + "0771234567,5,Tendai 5\" pizza\n"
                + "0772345678,6,Rudo\n"
                + "0773456789,7,\"Moyo, \"\"T\"\"\"\n");
        assertThat(lines).extracting(VoucherListCsv.Line::lineNumber, VoucherListCsv.Line::name)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(2, "Tendai 5\" pizza"),
                        org.assertj.core.groups.Tuple.tuple(3, "Rudo"),
                        org.assertj.core.groups.Tuple.tuple(4, "Moyo, \"T\""));
    }

    @Test
    void aFileThatIsNotUtf8_isRefused() {
        byte[] latin1 = "phone,amount,name\n0771234567,25,René\n".getBytes(StandardCharsets.ISO_8859_1);
        assertThatThrownBy(() -> VoucherListCsv.parse(latin1, 200, ZW))
                .hasFieldOrPropertyWithValue("code", "LIST_FILE_UNREADABLE");
    }

    @Test
    void anUnclosedQuote_isRefused_namingWhereItOpened() {
        assertThatThrownBy(() -> parse("phone,amount,name\n0771234567,25,\"Tendai\n"))
                .hasFieldOrPropertyWithValue("code", "LIST_FILE_UNREADABLE")
                .hasMessageContaining("line 2");
    }

    @Test
    void theCapIsAllowed_andOneMoreIsRefused() {
        StringBuilder csv = new StringBuilder("phone,amount\n");
        for (int i = 0; i < 3; i++) {
            csv.append("077123456").append(i).append(",5\n");
        }
        assertThat(parse(csv.toString(), 3)).hasSize(3);
        assertThatThrownBy(() -> parse(csv.toString(), 2))
                .hasFieldOrPropertyWithValue("code", "LIST_TOO_MANY_ROWS")
                .hasMessageContaining("at most 2 people; this one has 3");
    }

    @Test
    void phoneRefusals() {
        List<VoucherListCsv.LineError> errors = errors("""
                phone,amount
                ,5
                12345,5
                2.63772E+11,5
                """);
        assertThat(errors).extracting(VoucherListCsv.LineError::line, VoucherListCsv.LineError::field)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(2, "phone"),
                        org.assertj.core.groups.Tuple.tuple(3, "phone"),
                        org.assertj.core.groups.Tuple.tuple(4, "phone"));
        assertThat(errors.get(0).message()).isEqualTo("Phone is required.");
        assertThat(errors.get(1).message()).isEqualTo("This is not a valid phone number.");
        assertThat(errors.get(2).message()).contains("shortened by the spreadsheet");
    }

    @Test
    void amountRefusals() {
        List<VoucherListCsv.LineError> errors = errors("""
                phone,amount
                0771234561,
                0771234562,abc
                0771234563,0
                0771234564,-5
                0771234565,5.123
                0771234566,"1,000"
                0771234567,$5
                0771234568,1234567890123456
                """);
        assertThat(errors).allMatch(e -> e.field().equals("amount"));
        assertThat(errors).extracting(VoucherListCsv.LineError::message).containsExactly(
                "Amount is required.",
                "Amount must be a number like 25 or 25.50, with no currency sign or thousands separator.",
                "Amount must be more than 0.",
                "Amount must be a number like 25 or 25.50, with no currency sign or thousands separator.",
                "Amount can have at most 2 decimal places.",
                "Amount must be a number like 25 or 25.50, with no currency sign or thousands separator.",
                "Amount must be a number like 25 or 25.50, with no currency sign or thousands separator.",
                "Amount is too large.");
    }

    @Test
    void trailingZerosBeyondTwoDecimals_areNotRefused() {
        assertThat(parse("phone,amount\n0771234567,25.5000\n").get(0).amount())
                .isEqualByComparingTo("25.50");
    }

    @Test
    void nameRefusals() {
        String longName = "x".repeat(VoucherListCsv.MAX_NAME + 1);
        List<VoucherListCsv.LineError> errors = errors("phone,amount,name\n"
                + "0771234561,5," + longName + "\n"
                + "0771234562,5,Tendai‮Moyo\n"
                + "0771234563,5,Verify at innbucks-help.com\n");
        // FC-82: the partner API's name rule (40 characters, no link): the name
        // is printed in a message from InnBucks' own sender.
        assertThat(errors).extracting(VoucherListCsv.LineError::message).containsExactly(
                "Name can be at most 40 characters.",
                "Name contains a line break or another character a message cannot carry.",
                "Name can't contain a link or a web address.");
        assertThat(errors).extracting(VoucherListCsv.LineError::field).containsOnly("name");
        assertThat(VoucherListCsv.MAX_NAME).isEqualTo(40);
        assertThat(parse("phone,amount,name\n0771234561,5," + "x".repeat(40) + "\n")).hasSize(1);
        assertThat(parse("phone,amount,name\n0771234561,5,T.Mpofu\n")).hasSize(1);
    }

    @Test
    void theSameNumberTwice_inAnySpelling_namesEveryLineItIsOn() {
        List<VoucherListCsv.LineError> errors = errors("""
                phone,amount
                0771234567,5
                0772345678,5
                +263771234567,5
                263771234567,5
                """);
        assertThat(errors).extracting(VoucherListCsv.LineError::line).containsExactly(2, 4, 5);
        assertThat(errors.get(0).message()).contains("also on line 4, 5");
        assertThat(errors.get(1).message()).contains("also on line 2, 5");
        assertThat(errors.get(2).message()).contains("also on line 2, 4");
    }

    @Test
    void moreValuesThanColumns_isALineError() {
        List<VoucherListCsv.LineError> errors = errors("phone,amount,name\n0771234567,5,Tendai,Moyo\n");
        assertThat(errors).singleElement().satisfies(e -> {
            assertThat(e.line()).isEqualTo(2);
            assertThat(e.field()).isEqualTo("line");
        });
    }

    @Test
    void everyBadLineIsListedAtOnce_andTheMessageCountsTheLines() {
        LoyaltyDataException e = catchThrowableOfType(LoyaltyDataException.class, () -> parse("""
                phone,amount
                0771234567,5
                abc,
                0772345678,1.234
                """));
        assertThat(e.getMessage())
                .isEqualTo("Nothing was issued: 2 lines have a problem. Fix every line listed and upload the list again.");
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) e.getData();
        assertThat(data.get("lineCount")).isEqualTo(3);
        @SuppressWarnings("unchecked")
        List<VoucherListCsv.LineError> errors = (List<VoucherListCsv.LineError>) data.get("errors");
        // line 3 has two problems, line 4 one: each listed, sorted by line then column
        assertThat(errors).extracting(VoucherListCsv.LineError::line, VoucherListCsv.LineError::field)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(3, "amount"),
                        org.assertj.core.groups.Tuple.tuple(3, "phone"),
                        org.assertj.core.groups.Tuple.tuple(4, "amount"));
    }
}
