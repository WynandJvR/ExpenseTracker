package com.wyn.expensetracker;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Repeating payments (including forgotten ones), what the user decides about them, and unusual transactions. */
class CheckupTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 20);
    private final CurrencyManager cm = new CurrencyManager();
    private final List<Expense> ledger = new ArrayList<>();
    private java.util.function.Function<Expense, String> accountOf = e -> null;

    private Expense charge(double amount, LocalDate date, String description) {
        Expense e = new Expense(amount, "Subscriptions", date, description);
        e.setImportId("imp");
        ledger.add(e);
        return e;
    }

    /** One charge a month on {@code day}, for months counted back from December 2026. */
    private void monthly(double amount, int day, int fromMonthsAgo, int toMonthsAgo, String description) {
        for (int m = fromMonthsAgo; m >= toMonthsAgo; m--) {
            charge(amount, LocalDate.of(2026, 12, day).minusMonths(m), description);
        }
    }

    private List<Subscription> find() { return SubscriptionFinder.find(ledger, cm, TODAY, accountOf); }

    private Checkup checkup(Collection<RecurringExpense> tracked, Set<String> decisions) {
        return Checkup.of(ledger, tracked, decisions, "R", cm, SharedState.computeRecurringCoverage(ledger, cm), TODAY, accountOf);
    }

    // ------------------------------------------------------------ finding repeating payments

    @Test
    void findsAForgottenSubscriptionThatHasRunForYears() {
        monthly(59.99, 8, 30, 0, "SPOTIFY AB 88123");
        Subscription s = find().get(0);
        assertEquals(RecurrenceType.MONTHLY, s.frequency());
        assertEquals(31, s.charges().size());
        assertTrue(s.active());
        assertEquals(719.88, s.perYear(), 0.01);
        assertEquals(LocalDate.of(2027, 1, 8), s.next());
    }

    @Test
    void aNewContractIsFoundThoughItsFirstBillIsForPartOfAMonth() {
        charge(210.55, LocalDate.of(2026, 9, 14), "MAGTAPE DEBIT CELLCO 0411111111 AB123456");
        charge(399, LocalDate.of(2026, 11, 1), "MAGTAPE DEBIT CELLCO 0422222222 AB123456");
        charge(399, LocalDate.of(2026, 12, 1), "MAGTAPE DEBIT CELLCO 0433333333 AB123456");
        List<Subscription> found = find();
        assertEquals(1, found.size());
        assertEquals(RecurrenceType.MONTHLY, found.get(0).frequency());
        assertEquals(399, found.get(0).price());
        assertEquals(399, found.get(0).firstPrice(), "the part month isn't a lower price");
    }

    @Test
    void twoEqualDebitOrdersAfterABiggerOneAreNotAContract() {
        charge(5000, LocalDate.of(2026, 9, 1), "MAGTAPE DEBIT LENDCO 0411111111");
        charge(1200, LocalDate.of(2026, 11, 1), "MAGTAPE DEBIT LENDCO 0422222222");
        charge(1200, LocalDate.of(2026, 12, 1), "MAGTAPE DEBIT LENDCO 0433333333");
        assertTrue(find().isEmpty());
    }

    @Test
    void severalPriceRisesAreStillOneSubscription() {
        monthly(159, 5, 30, 20, "NETFLIX.COM");
        monthly(169, 5, 19, 9, "NETFLIX.COM");
        monthly(199, 5, 8, 0, "NETFLIX.COM");
        List<Subscription> found = find();
        assertEquals(1, found.size());
        assertEquals(199, found.get(0).price());
        assertEquals(159, found.get(0).firstPrice());
        assertEquals(0.25, found.get(0).increase(), 0.01);
    }

    @Test
    void aPriceThatDoubledIsKept() {
        monthly(2000, 12, 6, 2, "CLAUDE.AI SUBSCRIPTION");
        monthly(4000, 12, 1, 0, "CLAUDE.AI SUBSCRIPTION");
        List<Subscription> found = find();
        assertEquals(1, found.size());
        assertEquals(4000, found.get(0).price());
        assertEquals(7, found.get(0).charges().size());
    }

    @Test
    void aSkippedMonthDoesNotHideIt() {
        monthly(349, 6, 7, 4, "VIRGIN ACTIVE");
        monthly(349, 6, 2, 0, "VIRGIN ACTIVE");
        assertEquals(1, find().size());
    }

    @Test
    void findsASubscriptionAmongOtherPurchasesAtTheSameMerchant() {
        monthly(49.99, 14, 6, 0, "APPLE.COM/BILL");
        for (int i = 0; i < 9; i++) charge(20 + i * 37, TODAY.minusDays(11 + i * 17L), "APPLE.COM/BILL");
        List<Subscription> found = find();
        assertEquals(1, found.size(), found.toString());
        assertEquals(49.99, found.get(0).price());
        assertEquals(7, found.get(0).charges().size());
    }

    @Test
    void oneOddChargeDoesNotHideOrRepriceASubscription() {
        monthly(199, 3, 5, 1, "NETFLIX.COM");
        charge(50, LocalDate.of(2026, 11, 13), "NETFLIX.COM");
        assertEquals(1, find().size());
        assertEquals(199, find().get(0).price());
    }

    @Test
    void yearlyRenewalsAreFoundEvenAtANewPrice() {
        charge(1200, LocalDate.of(2024, 11, 3), "DOMAIN RENEWAL");
        charge(1350, LocalDate.of(2025, 11, 3), "DOMAIN RENEWAL");
        charge(1390, LocalDate.of(2026, 11, 3), "DOMAIN RENEWAL");
        Subscription s = find().get(0);
        assertEquals(RecurrenceType.YEARLY, s.frequency());
        assertEquals(1390, s.perYear(), 0.01);
    }

    @Test
    void aBillThatVariesIsFoundWithoutAPriceChange() {
        double[] amounts = {812, 950, 1104, 870, 990, 1210};
        for (int i = 0; i < amounts.length; i++) charge(amounts[i], LocalDate.of(2026, 7, 1).plusMonths(i), "MUNICIPALITY DEBIT ORDER");
        Subscription s = find().get(0);
        assertTrue(s.varies());
        assertEquals(0, s.increase());
    }

    @Test
    void shoppingAndHabitsAreNotSubscriptions() {
        Random r = new Random(3);
        for (int i = 0; i < 60; i++) charge(80 + r.nextInt(900), TODAY.minusDays(r.nextInt(300)), "CHECKERS SOMERVILLE");
        for (int i = 0; i < 4; i++) charge(45, TODAY.minusWeeks(i), "VIDA E CAFFE"); // four Fridays
        charge(150, TODAY.minusDays(3), "ENGEN");
        charge(420, TODAY.minusDays(33), "ENGEN"); // a month apart, but not the same price
        assertTrue(find().isEmpty(), find().toString());
    }

    @Test
    void twoChargesAMonthApartAreAlreadyWorthAsking() {
        charge(349, LocalDate.of(2026, 11, 6), "SHOWMAX");
        charge(349, LocalDate.of(2026, 12, 6), "SHOWMAX");
        assertEquals(1, find().size());
    }

    @Test
    void companiesBehindTheSameBankPrefixAreKeptApart() {
        monthly(199, 1, 5, 0, "MAGTAPE DEBIT NETFLIX 8841");
        monthly(199, 15, 5, 0, "MAGTAPE DEBIT PLANET FIT 1120");
        monthly(189, 9, 1, 0, "DEBIT ORDER MOBI CONTENT");
        assertEquals(3, find().size(), find().toString());

        RecurringExpense netflix = new RecurringExpense(199, "Subscriptions", TODAY, "Netflix", RecurrenceType.MONTHLY, null);
        assertEquals(2, checkup(List.of(netflix), Set.of()).with(Checkup.Status.REVIEW).size());
        assertTrue(checkup(List.of(), Set.of()).unusual().isEmpty());
    }

    @Test
    void aNewPayeeIsNotFamiliarBecauseOfTheBanksWording() {
        everydaySpending();
        monthly(8500, 1, 3, 1, "INTERNET PMT TO LANDLORD");
        Expense odd = charge(9000, TODAY.minusDays(4), "INTERNET PMT TO X UNKNOWN");
        assertTrue(reason(checkup(List.of(), Set.of()).unusual(), odd).endsWith("the first time you paid them"));
    }

    @Test
    void subscriptionsInAnotherCurrencyDriftWithTheRate() {
        charge(365, LocalDate.of(2026, 10, 4), "OPENAI CHATGPT");
        charge(379, LocalDate.of(2026, 11, 4), "OPENAI CHATGPT");
        assertEquals(1, find().size());
        charge(352, LocalDate.of(2026, 12, 4), "OPENAI CHATGPT");
        assertEquals(1, find().size());
        assertEquals(0, find().get(0).increase());
    }

    @Test
    void datesAheadAndOtherAccountsDontMakeItLookStopped() {
        monthly(199, 5, 6, 2, "NETFLIX.COM"); // last on 5 October, on the card
        Expense hotel = charge(900, LocalDate.of(2027, 3, 1), "HOLIDAY DEPOSIT");
        Expense today = charge(80, TODAY, "SHOP");
        accountOf = e -> e == today || e == hotel ? "Cheque" : "Card";
        assertEquals(1, checkup(List.of(), Set.of()).with(Checkup.Status.REVIEW).size());
        accountOf = e -> null;
        assertEquals(1, checkup(List.of(), Set.of()).with(Checkup.Status.STOPPED).size());
    }

    // ------------------------------------------------------------ decisions

    @Test
    void oldSubscriptionsAreMarkedAsStopped() {
        monthly(99, 10, 12, 6, "SHOWMAX");
        charge(10, TODAY, "SOMETHING ELSE");
        assertEquals(1, checkup(List.of(), Set.of()).with(Checkup.Status.STOPPED).size());
    }

    @Test
    void trackedPaymentsAreKnownEvenAfterAPriceChange() {
        monthly(4000, 12, 3, 0, "CLAUDE.AI SUBSCRIPTION");
        RecurringExpense tracked = new RecurringExpense(2000, "Subscriptions", TODAY, "Claude.ai subscription", RecurrenceType.MONTHLY, null);
        assertEquals(1, checkup(List.of(tracked), Set.of()).with(Checkup.Status.KNOWN).size());
        assertEquals(1, checkup(List.of(), Set.of()).with(Checkup.Status.REVIEW).size());
    }

    @Test
    void chargingAfterCancellingIsReported() {
        monthly(199, 5, 6, 1, "NETFLIX.COM");
        String decision = Checkup.cancelKey(find().get(0), LocalDate.of(2026, 11, 20));
        assertEquals(1, checkup(List.of(), Set.of(decision)).with(Checkup.Status.CANCELLING).size());

        charge(219, LocalDate.of(2026, 12, 5), "NETFLIX.COM"); // charged anyway, at a new price
        Checkup after = checkup(List.of(), Set.of(decision));
        assertEquals(1, after.with(Checkup.Status.STILL_CHARGING).size());
        assertEquals(1, after.waiting());
    }

    @Test
    void hidingOneServiceLeavesTheOtherFromTheSameCompany() {
        monthly(49.99, 14, 6, 0, "APPLE.COM/BILL");
        monthly(199.99, 22, 6, 1, "APPLE.COM/BILL");
        List<Subscription> both = find();
        assertEquals(2, both.size(), both.toString());
        Checkup c = checkup(List.of(), Set.of(Checkup.hideKey(both.get(0))));
        assertEquals(1, c.with(Checkup.Status.HIDDEN).size());
        assertEquals(1, c.with(Checkup.Status.REVIEW).size());
        assertEquals(1, Checkup.decisionsAbout(both.get(0), Set.of(Checkup.hideKey(both.get(0))), cm).size());
        assertEquals(0, Checkup.decisionsAbout(both.get(1), Set.of(Checkup.hideKey(both.get(0))), cm).size());
    }

    // ------------------------------------------------------------ unusual transactions

    private void everydaySpending() {
        Random r = new Random(5);
        for (int i = 0; i < 120; i++) charge(60 + r.nextInt(300), TODAY.minusDays(2 + r.nextInt(330)), "SHOP " + (char) ('A' + i % 8) + " STORE");
    }

    @Test
    void flagsDoubleChargesPenaltiesAndLargeFirstPayments() {
        everydaySpending();
        charge(899, TODAY.minusDays(40), "TAKEALOT 5521");
        Expense twice = charge(899, TODAY.minusDays(39), "TAKEALOT 5522");
        Expense penalty = charge(95, TODAY.minusDays(100), "UNPAID DEBIT ORDER FEE");
        Expense large = charge(7450, TODAY.minusDays(200), "ZXR HOLDINGS LTD");
        List<Anomaly> unusual = checkup(List.of(), Set.of()).unusual();
        assertTrue(reason(unusual, twice).startsWith("Possibly charged twice"));
        assertTrue(reason(unusual, penalty).startsWith("A penalty"));
        assertTrue(reason(unusual, large).endsWith("the first time you paid them"), reason(unusual, large));
    }

    @Test
    void aLargePaymentThatIsNormalThereIsLeftOut() {
        everydaySpending();
        monthly(9000, 1, 8, 0, "RENT SMITH PROPERTIES");
        List<Anomaly> unusual = checkup(List.of(), Set.of()).unusual();
        // Only the first ones, before there was a pattern, can stand out.
        assertTrue(unusual.stream().filter(a -> a.getExpense().getAmount() == 9000).count() <= 2, unusual.toString());
    }

    @Test
    void dismissedAndQueriedTransactionsLeaveTheList() {
        everydaySpending();
        Expense penalty = charge(95, TODAY.minusDays(100), "UNPAID DEBIT ORDER FEE");
        String key = checkup(List.of(), Set.of()).unusual().stream().filter(a -> a.getExpense() == penalty).findFirst().orElseThrow().getDismissKey();
        assertTrue(checkup(List.of(), Set.of(key)).unusual().stream().noneMatch(a -> a.getExpense() == penalty));
        penalty.setTags(Set.of(Checkup.QUERY_TAG));
        Checkup queried = checkup(List.of(), Set.of());
        assertTrue(queried.unusual().stream().noneMatch(a -> a.getExpense() == penalty));
        assertEquals(List.of(penalty), queried.toQuery());
    }

    private static String reason(List<Anomaly> unusual, Expense e) {
        return unusual.stream().filter(a -> a.getExpense() == e).map(Anomaly::getReason).findFirst().orElse("not flagged");
    }

    @Test
    void staysFastOnYearsOfHistory() {
        Random r = new Random(7);
        for (int i = 0; i < 6000; i++) charge(20 + r.nextInt(2000), TODAY.minusDays(r.nextInt(1095)),
            "MERCHANT " + (char) ('A' + r.nextInt(26)) + r.nextInt(2000) + " STORE");
        long t = System.nanoTime();
        checkup(List.of(), Set.of());
        long ms = (System.nanoTime() - t) / 1_000_000;
        System.out.println("checkup on 6000 transactions: " + ms + " ms");
        assertTrue(ms < 3000, ms + " ms");
    }

    // ------------------------------------------------------------ second audit

    private List<Anomaly> unusual() {
        return UnusualFinder.find(ledger, find(), TODAY.minusYears(1), "R", cm, SharedState.computeRecurringCoverage(ledger, cm));
    }

    private boolean flagged(Expense e, Anomaly.AnomalyType type) {
        return unusual().stream().anyMatch(a -> a.getExpense() == e && a.getType() == type);
    }

    @Test
    void aPaymentWhoseReferenceNamesTheMonthStillRepeats() {
        String[] months = {"Aug", "Sep", "Oct", "Nov", "Dec"};
        for (int m = 0; m < 5; m++) {
            charge(8500, LocalDate.of(2026, 8 + m, 1), "Internet Pmt To Smith Rent " + months[m]);
            charge(450, LocalDate.of(2026, 8 + m, 3), "Payshap Account Off-Us Tutor " + months[m]);
        }
        assertEquals(List.of(5, 5), find().stream().map(s -> s.charges().size()).toList());
    }

    @Test
    void twoVisitsAtAlikePricesAreNotASubscription() {
        charge(599, LocalDate.of(2026, 11, 10), "MR PRICE GEORGE").setCategory("Shopping");
        charge(655, LocalDate.of(2026, 12, 10), "MR PRICE GEORGE").setCategory("Shopping");
        charge(250, LocalDate.of(2026, 10, 7), "SALON BLONDE").setCategory("Personal");
        charge(280, LocalDate.of(2026, 11, 7), "SALON BLONDE").setCategory("Personal");
        charge(260, LocalDate.of(2026, 12, 7), "SALON BLONDE").setCategory("Personal");
        assertEquals(List.of(), find());
    }

    @Test
    void twoBigPurchasesAMonthApartAreBothFlagged() {
        for (int d = 0; d < 120; d++) charge(80 + d % 40, TODAY.minusDays(d), "SHOP " + (char) ('A' + d % 26) + "XYZ").setCategory("Shopping");
        Expense a = charge(8200, LocalDate.of(2026, 11, 9), "INCREDIBLE CONNECTION"), b = charge(9100, LocalDate.of(2026, 12, 9), "INCREDIBLE CONNECTION");
        a.setCategory("Shopping");
        b.setCategory("Shopping");
        List<Expense> odd = unusual().stream().map(Anomaly::getExpense).toList();
        assertTrue(odd.contains(a) && odd.contains(b), odd.toString());
    }

    @Test
    void aShopPurchaseIsNotThePriceOfTheDebitOrder() {
        monthly(499, 2, 5, 1, "Debit Order Vodacom");
        Expense handset = charge(1300, LocalDate.of(2026, 12, 9), "POS Purchase Vodacom");
        assertFalse(flagged(handset, Anomaly.AnomalyType.PRICE_CHANGE));
    }

    @Test
    void aDebitOrderPriceRiseShowsDespiteAShopPurchaseThere() {
        monthly(499, 2, 6, 1, "Debit Order Vodacom");
        charge(1300, LocalDate.of(2026, 8, 15), "POS Purchase Vodacom");
        Expense risen = charge(749, LocalDate.of(2026, 12, 2), "Debit Order Vodacom");
        assertTrue(flagged(risen, Anomaly.AnomalyType.PRICE_CHANGE), unusual().toString());
        assertEquals(749, find().get(0).price());
    }

    @Test
    void aMissedDebitOrderIsNotPaidByAShopPurchase() {
        RecurringExpense contract = new RecurringExpense(499, "Phone", LocalDate.of(2026, 9, 1), "Vodacom", RecurrenceType.MONTHLY, null);
        monthly(499, 1, 3, 1, "Debit Order Vodacom");
        Expense shop = charge(900, LocalDate.of(2026, 12, 3), "POS Purchase Vodacom");
        List<Expense> all = new ArrayList<>(ledger);
        for (int m = 0; m < 4; m++) {
            all.add(new Expense(499, "Phone", LocalDate.of(2026, 9 + m, 1), "Vodacom", "v|" + m, contract));
        }
        assertFalse(SharedState.computeRecurringCoverage(all, cm).repricedImports.containsKey(shop));
    }

    @Test
    void theBanksOwnWordsDoNotMakeTwoCompaniesOne() {
        for (String how : List.of("Chq Card Purchase", "Cheque Card Purchase", "External Debit Order", "Internal Debit Order", "Direct Debit",
            "Service Agreement", "Scheduled Payment", "Recurring Card Purchase", "Digital Payment")) {
            assertFalse(MerchantNames.sameMerchant(how + " Netflix", how + " Gymcompany"), how);
            assertTrue(MerchantNames.sameMerchant(how + " Netflix", "Netflix"), how);
        }
    }

    @Test
    void anAccountIsTheSameUnderItsNewProductName() {
        assertEquals(ImportRegistry.accountKey("FNB", "Easy Account 62001234"), ImportRegistry.accountKey("FNB", "Aspire Account 62001234"));
        assertNotEquals(ImportRegistry.accountKey("FNB", "Easy Account 62001234"), ImportRegistry.accountKey("FNB", "Easy Account 62009999"));
    }

    // ------------------------------------------------------------ trickier histories

    private Subscription only(String name) {
        List<Subscription> found = find().stream().filter(s -> s.name().contains(name)).toList();
        assertEquals(1, found.size(), name + ": " + found);
        return found.get(0);
    }

    @Test
    void aDollarPlanIsOneSubscriptionAmongOtherChargesAndAfterANewBillingName() {
        double[] old = {402.5, 398.1, 405.6}, now = {2210, 2198.4, 2225.3, 2204.9, 2189.6, 2215.2};
        for (int m = 0; m < 3; m++) charge(old[m], LocalDate.of(2026, 1 + m, 28), "POS Purchase Claude.Ai Subscript");
        charge(1205, LocalDate.of(2026, 5, 20), "POS Purchase Claude.Ai Subscript");
        for (int m = 0; m < 6; m++) {
            charge(now[m], LocalDate.of(2026, 7 + m, 13), m < 3 ? "POS Purchase Claude.Ai Subscript" : "POS Purchase Anthropic* Claude S");
        }
        charge(60, LocalDate.of(2026, 9, 21), "POS Purchase Anthropic");
        Subscription current = find().stream().filter(Subscription::active).findFirst().orElseThrow();
        assertEquals(6, current.charges().size());
        assertEquals(2215.2, current.price());
    }

    @Test
    void aMeteredServiceThatKeepsGrowingIsFound() {
        double[] bills = {20, 150, 210, 480, 690, 900};
        for (int m = 0; m < 6; m++) charge(bills[m], LocalDate.of(2026, 7 + m, 2), "POS Purchase Hostdb.Tech").setCategory("Software & AI");
        Subscription s = only("Hostdb");
        assertTrue(s.active() && s.varies() && s.increase() > 10, s.toString());
        assertEquals((480 + 690 + 900) / 3.0, s.price(), 0.01);
    }

    @Test
    void severalPlansFromOneCompanyAreKeptApart() {
        monthly(60, 11, 9, 5, "POS Purchase Google Youtubepremi");
        monthly(80, 11, 4, 0, "POS Purchase Google Youtubepremi");
        monthly(150, 3, 3, 0, "POS Purchase Google Otherplan");
        charge(9.99, LocalDate.of(2026, 10, 19), "POS Purchase Google Somegame");
        assertEquals(80, only("Youtube").price());
        assertEquals(10, only("Youtube").charges().size());
        assertEquals(150, only("Otherplan").price());
    }

    @Test
    void theCardMachineCompanyIsNotTheShop() {
        assertFalse(MerchantNames.sameMerchant("POS Purchase Yoco *Blue Door", "POS Purchase Yoco *Green Table"));
        assertFalse(MerchantNames.sameMerchant("POS Purchase Paypal *Proton", "POS Purchase Paypal *Cloudflare"));
        assertEquals("Blue Door", CategorizationRules.keywordFor("POS Purchase Yoco *Blue Door"));
    }

    @Test
    void bankFeesAreNotSubscriptions() {
        for (int m = 0; m < 12; m++) charge(7.5, LocalDate.of(2026, 1 + m, 7), "Bank charges").setCategory(TransactionClassifier.BANK_FEES);
        assertEquals(List.of(), find());
    }

    @Test
    void aFirstDebitOrderIsPointedOutUnlessItWasPreApproved() {
        for (int m = 1; m <= 12; m++) charge(300, LocalDate.of(2026, m, 5 + m), "Shop " + m).setCategory("Shopping");
        Expense fresh = charge(450, LocalDate.of(2026, 11, 3), "Magtape Debit Qxz Ri-1234567");
        Expense approved = charge(460, LocalDate.of(2026, 11, 4), "DebiCheck Bigbank 0012345");
        assertTrue(flagged(fresh, Anomaly.AnomalyType.NEW_DEBIT_ORDER));
        assertFalse(flagged(approved, Anomaly.AnomalyType.NEW_DEBIT_ORDER));
    }

    @Test
    void aBigChargeAfterTinyOnesIsPointedOut() {
        for (int d = 0; d < 3; d++) charge(10 + d, LocalDate.of(2026, 10, 10), "POS Purchase Trialsite.Org*A" + d);
        Expense leap = charge(980, LocalDate.of(2026, 10, 17), "POS Purchase Trialsite.Org*Pro");
        assertTrue(unusual().stream().anyMatch(a -> a.getExpense() == leap && a.getReason().contains("never paid them more")), unusual().toString());
    }
}
