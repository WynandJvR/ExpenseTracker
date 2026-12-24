package com.wyn.expensetracker;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** Subscriptions and debit orders: price changes and double charges. */
class SubscriptionDetectionTest {

    private static Expense imported(double amount, String category, LocalDate date, String desc) {
        Expense e = new Expense(amount, category, date, desc);
        e.setImportId("imp-" + date);
        return e;
    }

    private static List<Anomaly> of(List<Anomaly> all, Anomaly.AnomalyType type) {
        return all.stream().filter(a -> a.getType() == type).collect(Collectors.toList());
    }

    /** Some everyday spending so the other detectors have a baseline. */
    private static void addGroceries(List<Expense> list, YearMonth from, int months) {
        for (int m = 0; m < months; m++) {
            YearMonth ym = from.plusMonths(m);
            for (int d = 3; d <= 27; d += 4) {
                list.add(new Expense(300 + d * 7, "Groceries", ym.atDay(d), "CHECKERS HYPER"));
            }
        }
    }

    @Test
    void subscriptionThatDoubledIsFlaggedAsPriceChange() {
        List<Expense> list = new ArrayList<>();
        addGroceries(list, YearMonth.of(2026, 5), 5);
        list.add(imported(2000, "Subscriptions", LocalDate.of(2026, 5, 12), "CLAUDE.AI SUBSCRIPTION 88213"));
        list.add(imported(2000, "Subscriptions", LocalDate.of(2026, 6, 12), "CLAUDE.AI SUBSCRIPTION 90114"));
        list.add(imported(2000, "Subscriptions", LocalDate.of(2026, 7, 12), "ANTHROPIC* CLAUDE"));
        list.add(imported(2000, "Subscriptions", LocalDate.of(2026, 8, 12), "CLAUDE.AI SUBSCRIPTION 91877"));
        Expense sep = imported(4000, "Subscriptions", LocalDate.of(2026, 9, 12), "CLAUDE.AI SUBSCRIPTION 93550");
        list.add(sep);

        List<Anomaly> anomalies = AnomalyDetector.detect(list, YearMonth.of(2026, 9), "R", new CurrencyManager());
        List<Anomaly> changes = of(anomalies, Anomaly.AnomalyType.PRICE_CHANGE);
        assertEquals(1, changes.size(), anomalies.toString());
        assertSame(sep, changes.get(0).getExpense());
        assertTrue(changes.get(0).getMessage().contains("+100%"), changes.get(0).getMessage());
        assertTrue(changes.get(0).getSeverity() > 0.6, "a doubled price should be prominent");
        // The price change explains the charge; no separate "large transaction" note for it.
        assertTrue(anomalies.stream().noneMatch(a -> a != changes.get(0) && a.getExpense() == sep), anomalies.toString());
        // The biggest issue comes first.
        assertEquals(Anomaly.AnomalyType.PRICE_CHANGE, anomalies.get(0).getType());
    }

    @Test
    void steadySubscriptionAndSmallChangesAreQuiet() {
        List<Expense> list = new ArrayList<>();
        for (int m = 5; m <= 9; m++) {
            list.add(imported(199, "Subscriptions", LocalDate.of(2026, m, 3), "NETFLIX.COM"));
        }
        list.add(imported(205, "Subscriptions", LocalDate.of(2026, 9, 20), "SPOTIFY AB")); // only once
        List<Anomaly> anomalies = AnomalyDetector.detect(list, YearMonth.of(2026, 9), "R", new CurrencyManager());
        assertTrue(of(anomalies, Anomaly.AnomalyType.PRICE_CHANGE).isEmpty(), anomalies.toString());

        // R199 -> R205 is 3%: not worth a note.
        list.add(imported(205, "Subscriptions", LocalDate.of(2026, 10, 3), "NETFLIX.COM"));
        anomalies = AnomalyDetector.detect(list, YearMonth.of(2026, 10), "R", new CurrencyManager());
        assertTrue(of(anomalies, Anomaly.AnomalyType.PRICE_CHANGE).isEmpty(), anomalies.toString());
    }

    @Test
    void recurringBillChargedAtNewPriceIsCoveredOnceAndFlagged() {
        // Claude set up as a recurring bill at R2,000; the statement now charges R4,000.
        RecurringExpense claude = new RecurringExpense(2000, "Subscriptions", LocalDate.of(2026, 1, 12),
            "Claude", RecurrenceType.MONTHLY, null);
        LocalDate d = LocalDate.of(2026, 9, 12);
        Expense occurrence = new Expense(2000, "Subscriptions", d, "Claude", claude.getId() + "|" + d, claude);
        Expense charge = imported(4000, "Subscriptions", LocalDate.of(2026, 9, 13), "CLAUDE.AI SUBSCRIPTION");
        List<Expense> list = new ArrayList<>(List.of(occurrence, charge));

        SharedState.RecurringCoverage cov = SharedState.computeRecurringCoverage(list, new CurrencyManager());
        // Counted once (the R4,000 charge), not R6,000.
        assertTrue(cov.coveredRecurringIds.contains(occurrence.getRecurringId()));
        assertTrue(cov.coveringImports.contains(charge));
        assertSame(occurrence, cov.repricedImports.get(charge));

        List<Anomaly> changes = of(AnomalyDetector.detect(list, YearMonth.of(2026, 9), "R", new CurrencyManager()),
            Anomaly.AnomalyType.PRICE_CHANGE);
        assertEquals(1, changes.size());
        assertTrue(changes.get(0).getMessage().contains("recurring amount"), changes.get(0).getMessage());
    }

    @Test
    void aBillIsRecognisedWhenTheBankDropsOrChangesItsReference() {
        RecurringExpense rent = new RecurringExpense(5000, "Rent", LocalDate.of(2026, 6, 26),
            "FNB App Payment To Cottage Abc0101", RecurrenceType.MONTHLY, null);
        String[] bankText = {"FNB App Payment To Cottage Abc0101", "FNB App Payment To Cottage", "FNB App Payment To Cottage Abc0202", "FNB App Payment To Cottage"};
        double[] paid = {5000, 5000, 5000, 6500};
        List<Expense> list = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            LocalDate d = LocalDate.of(2026, 6 + i, 26);
            list.add(new Expense(5000, "Rent", d, rent.getDescription(), rent.getId() + "|" + d, rent));
            list.add(imported(paid[i], "Rent", d, bankText[i]));
        }
        Expense someoneElse = imported(5000, "Payments", LocalDate.of(2026, 9, 25), "FNB App Payment To Thandi");
        list.add(someoneElse);
        SharedState.RecurringCoverage cov = SharedState.computeRecurringCoverage(list, new CurrencyManager());
        assertEquals(4, cov.coveredRecurringIds.size(), "each month counts once");
        assertEquals(1, cov.repricedImports.size(), "the increase is a price change, not a second payment");
        assertFalse(cov.coveringImports.contains(someoneElse));
    }

    /** Whether a R5,000 bill on 1 September counts as paid by this. */
    private static boolean paidBy(String bill, String bankText, Expense... others) {
        LocalDate d = LocalDate.of(2026, 9, 1);
        RecurringExpense r = new RecurringExpense(5000, "Bills", d, bill, RecurrenceType.MONTHLY, null);
        List<Expense> all = new ArrayList<>(List.of(new Expense(5000, "Bills", d, bill, r.getId() + "|" + d, r), imported(4800, "Bills", d, bankText)));
        all.addAll(List.of(others));
        return !SharedState.computeRecurringCoverage(all, new CurrencyManager()).coveredRecurringIds.isEmpty();
    }

    @Test
    void aBillIsOnlyPaidByItsOwnPayee() {
        assertTrue(paidBy("Magtape Debit Propco 0012345678 Aug", "Magtape Debit Propco 0012399999 Sep"));
        assertTrue(paidBy("POS Purchase Pixel Cloud K9Qpsx", "POS Purchase Pixel Cloud W2Rtzb"));
        assertTrue(paidBy("Rent", "RENT SEP"));
        assertFalse(paidBy("Rent", "FNB App Payment To Brent"));
        assertFalse(paidBy("Payment To Jan", "FNB App Payment To Janine"));
        assertFalse(paidBy("FNB App Payment To 62001234567", "FNB App Payment To 62009999999"));
        assertFalse(paidBy("Magtape Debit 0012345678", "Magtape Debit 0099999999"));
        assertFalse(paidBy("Magtape Debit Coverco Pol123456", "Magtape Debit Coverco Pol999999",
            imported(5000, "Bills", LocalDate.of(2026, 8, 1), "Magtape Debit Coverco Pol123456"),
            imported(4800, "Bills", LocalDate.of(2026, 8, 1), "Magtape Debit Coverco Pol999999")), "two policies that ran side by side");
    }

    @Test
    void coverageStillPrefersTheCloseAmount() {
        // Two same-name imports near the occurrence: the one at the recurring price is the payment.
        RecurringExpense gym = new RecurringExpense(500, "Health", LocalDate.of(2026, 1, 1),
            "Virgin Active", RecurrenceType.MONTHLY, null);
        LocalDate d = LocalDate.of(2026, 9, 1);
        Expense occurrence = new Expense(500, "Health", d, "Virgin Active", gym.getId() + "|" + d, gym);
        Expense shake = imported(1200, "Health", LocalDate.of(2026, 9, 1), "VIRGIN ACTIVE SHOP");
        Expense fee = imported(500, "Health", LocalDate.of(2026, 9, 2), "VIRGIN ACTIVE DEBIT");
        SharedState.RecurringCoverage cov = SharedState.computeRecurringCoverage(
            List.of(occurrence, shake, fee), new CurrencyManager());
        assertTrue(cov.coveringImports.contains(fee));
        assertFalse(cov.coveringImports.contains(shake));
        assertTrue(cov.repricedImports.isEmpty());
    }

    @Test
    void sameAmountTwiceInAFewDaysIsAPossibleDoubleCharge() {
        List<Expense> list = new ArrayList<>();
        list.add(imported(899, "Shopping", LocalDate.of(2026, 9, 14), "TAKEALOT 5521"));
        Expense second = imported(899, "Shopping", LocalDate.of(2026, 9, 14), "TAKEALOT 5522");
        list.add(second);
        list.add(imported(30, "Eating Out", LocalDate.of(2026, 9, 15), "SEATTLE COFFEE"));
        list.add(imported(30, "Eating Out", LocalDate.of(2026, 9, 15), "SEATTLE COFFEE")); // too small to matter
        list.add(imported(899, "Shopping", LocalDate.of(2026, 9, 25), "TAKEALOT 7310"));   // 11 days later: fine

        List<Anomaly> dup = of(AnomalyDetector.detect(list, YearMonth.of(2026, 9), "R", new CurrencyManager()),
            Anomaly.AnomalyType.DUPLICATE_CHARGE);
        assertEquals(1, dup.size(), dup.toString());
        assertSame(second, dup.get(0).getExpense());
    }

    @Test
    void otherPurchaseAtSameCompanyIsNotTreatedAsTheBillAtANewPrice() {
        // Reviewer case: Vodacom contract R500 on the 20th, paid by debit order in earlier months;
        // in September only an airtime purchase shows up near the date.
        RecurringExpense contract = new RecurringExpense(500, "Phone", LocalDate.of(2026, 6, 20),
            "Vodacom", RecurrenceType.MONTHLY, null);
        List<Expense> list = new ArrayList<>();
        for (int m = 6; m <= 9; m++) {
            LocalDate d = LocalDate.of(2026, m, 20);
            list.add(new Expense(500, "Phone", d, "Vodacom", contract.getId() + "|" + d, contract));
            if (m < 9) list.add(imported(500, "Phone", d, "VODACOM DEBIT ORDER"));
        }
        Expense airtime = imported(300, "Phone", LocalDate.of(2026, 9, 21), "VODACOM AIRTIME PREPAID");
        list.add(airtime);

        SharedState.RecurringCoverage cov = SharedState.computeRecurringCoverage(list, new CurrencyManager());
        assertFalse(cov.coveringImports.contains(airtime), "airtime must not stand in for the contract");
        assertTrue(cov.repricedImports.isEmpty());
        assertFalse(cov.coveredRecurringIds.contains(contract.getId() + "|" + LocalDate.of(2026, 9, 20)));
    }

    @Test
    void otherPurchaseAtSameCompanyRaisesNoPriceChangeAlert() {
        // Same data as above, through the whole detector (the merchant-history path too).
        RecurringExpense contract = new RecurringExpense(500, "Phone", LocalDate.of(2026, 6, 20),
            "Vodacom", RecurrenceType.MONTHLY, null);
        List<Expense> list = new ArrayList<>();
        for (int m = 6; m <= 9; m++) {
            LocalDate d = LocalDate.of(2026, m, 20);
            list.add(new Expense(500, "Phone", d, "Vodacom", contract.getId() + "|" + d, contract));
            if (m < 9) list.add(imported(500, "Phone", d, "VODACOM DEBIT ORDER"));
        }
        list.add(imported(200, "Phone", LocalDate.of(2026, 9, 21), "VODACOM AIRTIME PREPAID"));
        List<Anomaly> changes = of(AnomalyDetector.detect(list, YearMonth.of(2026, 9), "R", new CurrencyManager()),
            Anomaly.AnomalyType.PRICE_CHANGE);
        assertTrue(changes.isEmpty(), changes.toString());
    }

    @Test
    void twoCandidatesNearTheBillAreAmbiguousSoNeitherIsRepriced() {
        RecurringExpense gym = new RecurringExpense(500, "Health", LocalDate.of(2026, 1, 1),
            "Virgin Active", RecurrenceType.MONTHLY, null);
        LocalDate d = LocalDate.of(2026, 9, 1);
        Expense occurrence = new Expense(500, "Health", d, "Virgin Active", gym.getId() + "|" + d, gym);
        Expense a = imported(800, "Health", LocalDate.of(2026, 9, 1), "VIRGIN ACTIVE");
        Expense b = imported(900, "Health", LocalDate.of(2026, 9, 2), "VIRGIN ACTIVE");
        SharedState.RecurringCoverage cov = SharedState.computeRecurringCoverage(
            List.of(occurrence, a, b), new CurrencyManager());
        assertTrue(cov.repricedImports.isEmpty());
    }

    @Test
    void merchantMatchingIsWholeWordAndNotAcrossPeople() {
        assertFalse(MerchantNames.sameMerchant("FEE", "COFFEE BEAN"));
        // "ms" (Microsoft) must not match inside "TOMS".
        assertFalse(MerchantNames.sameMerchant("POS Purchase Dlocal *Microsoft M", "POS Purchase Toms Megastore Conve"));
        assertTrue(MerchantNames.sameMerchant("MS AZURE", "Dlocal *Microsoft"));
        assertFalse(MerchantNames.sameMerchant("FNB APP PAYMENT TO JOHN", "FNB APP PAYMENT TO MOM"));
        assertTrue(MerchantNames.sameMerchant("NETFLIX.COM", "NETFLIX"));
        assertTrue(MerchantNames.sameMerchant("CLAUDE.AI SUBSCRIPTION", "ANTHROPIC* CLAUDE"));
    }

    @Test
    void reversedOrHabitualDoubleChargesAreQuiet() {
        List<Expense> list = new ArrayList<>();
        list.add(imported(899, "Shopping", LocalDate.of(2026, 9, 14), "TAKEALOT"));
        list.add(imported(899, "Shopping", LocalDate.of(2026, 9, 14), "TAKEALOT"));
        Expense reversal = imported(899, "Shopping", LocalDate.of(2026, 9, 16), "TAKEALOT REVERSAL");
        reversal.setRefund(true);
        list.add(reversal);
        // Prepaid electricity: R500 is simply what gets bought, often.
        for (int d = 1; d <= 25; d += 8) list.add(imported(500, "Utilities", LocalDate.of(2026, 8, d), "PREPAID ELECTRICITY"));
        list.add(imported(500, "Utilities", LocalDate.of(2026, 9, 10), "PREPAID ELECTRICITY"));
        list.add(imported(500, "Utilities", LocalDate.of(2026, 9, 11), "PREPAID ELECTRICITY"));

        List<Anomaly> dup = of(AnomalyDetector.detect(list, YearMonth.of(2026, 9), "R", new CurrencyManager()),
            Anomaly.AnomalyType.DUPLICATE_CHARGE);
        assertTrue(dup.isEmpty(), dup.toString());
    }

    @Test
    void groupingStaysFastOnYearsOfHistory() {
        List<Expense> list = new ArrayList<>();
        Random rnd = new Random(7);
        LocalDate start = LocalDate.of(2023, 9, 1);
        for (int i = 0; i < 6000; i++) {
            list.add(imported(20 + rnd.nextInt(2000), "Shopping", start.plusDays(rnd.nextInt(1095)),
                "MERCHANT " + (char) ('A' + rnd.nextInt(26)) + rnd.nextInt(2000) + " STORE"));
        }
        long t = System.nanoTime();
        AnomalyDetector.detect(list, YearMonth.of(2026, 8), "R", new CurrencyManager());
        long ms = (System.nanoTime() - t) / 1_000_000;
        assertTrue(ms < 3000, "detect took " + ms + " ms"); // was ~34 s before bucketing
    }
}
