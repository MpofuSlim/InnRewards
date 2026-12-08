package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.entity.Merchant;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link InvoicingService}'s billing-period math.
 *
 * <p>{@code previousPeriodStart/End} are pure — they never touch the injected
 * repositories/props — so the service is constructed with nulls and the methods
 * are exercised directly. Focus is the new DAILY cycle; MONTHLY is asserted as a
 * regression guard.
 */
class InvoicingServicePeriodTest {

    private final InvoicingService svc = new InvoicingService(null, null, null, null, null, null, null, null, null,
            new io.micrometer.core.instrument.simple.SimpleMeterRegistry());

    @Test
    void dailyPeriodIsTheSingleCompletedDay() {
        LocalDate today = LocalDate.of(2026, 7, 8);       // the day the job runs
        LocalDate yesterday = LocalDate.of(2026, 7, 7);
        assertEquals(yesterday, svc.previousPeriodStart(today, Merchant.BillingCycle.DAILY));
        assertEquals(yesterday, svc.previousPeriodEnd(today, Merchant.BillingCycle.DAILY));
    }

    @Test
    void dailyPeriodCrossesMonthBoundary() {
        LocalDate firstOfMonth = LocalDate.of(2026, 7, 1);
        LocalDate lastOfPrevMonth = LocalDate.of(2026, 6, 30);
        assertEquals(lastOfPrevMonth, svc.previousPeriodStart(firstOfMonth, Merchant.BillingCycle.DAILY));
        assertEquals(lastOfPrevMonth, svc.previousPeriodEnd(firstOfMonth, Merchant.BillingCycle.DAILY));
    }

    @Test
    void monthlyPeriodIsThePreviousCalendarMonth() {
        LocalDate today = LocalDate.of(2026, 7, 8);
        assertEquals(LocalDate.of(2026, 6, 1), svc.previousPeriodStart(today, Merchant.BillingCycle.MONTHLY));
        assertEquals(LocalDate.of(2026, 6, 30), svc.previousPeriodEnd(today, Merchant.BillingCycle.MONTHLY));
    }

    @Test
    void weeklyPeriodIsTheLastFullMondayToSundayWeek_onEveryDayOfTheWeek() {
        // FC-80: the old arithmetic gave an end BEFORE the start on six days of
        // seven (an empty window), so weekly merchants were billed only by the
        // Sunday run. 2026-12-07 is a Monday.
        for (int offset = 0; offset < 7; offset++) {
            LocalDate today = LocalDate.of(2026, 12, 7).plusDays(offset);
            LocalDate start = svc.previousPeriodStart(today, Merchant.BillingCycle.WEEKLY);
            LocalDate end = svc.previousPeriodEnd(today, Merchant.BillingCycle.WEEKLY);
            assertEquals(java.time.DayOfWeek.MONDAY, start.getDayOfWeek(), today.toString());
            assertEquals(java.time.DayOfWeek.SUNDAY, end.getDayOfWeek(), today.toString());
            assertEquals(start.plusDays(6), end, today.toString());
            org.junit.jupiter.api.Assertions.assertTrue(end.isBefore(today), today.toString());
            org.junit.jupiter.api.Assertions.assertTrue(!end.plusDays(7).isBefore(today), "the LAST full week");
        }
        // Monday 2026-12-07 bills the week that ended yesterday.
        assertEquals(LocalDate.of(2026, 11, 30), svc.previousPeriodStart(LocalDate.of(2026, 12, 7),
                Merchant.BillingCycle.WEEKLY));
        assertEquals(LocalDate.of(2026, 12, 6), svc.previousPeriodEnd(LocalDate.of(2026, 12, 7),
                Merchant.BillingCycle.WEEKLY));
    }

    @Test
    void onASunday_theWeeklyPeriodIsTheSameWeekTheOldArithmeticBilled() {
        // So no week the Sunday run already billed is billed again.
        LocalDate sunday = LocalDate.of(2026, 12, 13);
        assertEquals(LocalDate.of(2026, 11, 30), svc.previousPeriodStart(sunday, Merchant.BillingCycle.WEEKLY));
        assertEquals(LocalDate.of(2026, 12, 6), svc.previousPeriodEnd(sunday, Merchant.BillingCycle.WEEKLY));
    }
}
