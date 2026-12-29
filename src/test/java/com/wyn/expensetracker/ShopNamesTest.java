package com.wyn.expensetracker;

import javafx.collections.FXCollections;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Transactions at one shop are recognised as such, sorted together and shown under the user's name for it. */
class ShopNamesTest {
    @TempDir Path folder;
    private final ExpenseManager manager = new ExpenseManager();
    private SharedState state;
    private TransactionActions actions;

    @BeforeEach
    void open() {
        state = new SharedState(manager, new FileStorage(folder.toString()),
            FXCollections.observableArrayList("Food", "Gifts", "Uncategorized"), new HashMap<>(), null, null);
        actions = new TransactionActions(state);
    }

    private static Expense row(int day, String category, String description) {
        Expense e = new Expense(100, category, LocalDate.of(2026, 6, day), description);
        e.setImportId("imp");
        return e;
    }

    private static void same(String a, String b) { assertEquals(PayeeNames.key(a), PayeeNames.key(b)); assertNotEquals("", PayeeNames.key(a)); }

    private static void different(String a, String b) { assertNotEquals(PayeeNames.key(a), PayeeNames.key(b)); }

    @Test
    void bankTextIsShownAsAName() {
        Map<String, String> names = Map.of("Magtape Debit Gymco 0412345678 Ab123456", "Gymco", "POS Purchase Yoco *Blue Door", "Blue Door",
            "FNB App Payment To Thandi", "Thandi", "FNB App Transfer To Misc", "Transfer To Misc", "Magtape Debit 0012345678", "Magtape Debit 0012345678",
            "Card purchase", "Card purchase", "POS Purchase Route 66 Diner 8", "Route 66 Diner 8", "POS Purchase 10.00 Pixelcloud", "Pixelcloud");
        names.forEach((bank, name) -> assertEquals(name, MerchantNames.readable(bank)));
        assertNull(CategorizationRules.keywordFor("Magtape Debit 0012345678"), "a rule from this would match every debit order");
    }

    @Test
    void theSameShopHoweverTheBankWritesIt() {
        same("POS Purchase Blue Door", "Fuel Purchase Blue Door");
        same("Magtape Credit Gran", "Rtc Credit Gran 44Xy120090");
        same("POS Purchase Pixel Cloud K9Qpsx", "POS Purchase Pixel Cloud W2Rtzb");
        same("POS Purchase Dlo*Games.Eu/O/40404", "POS Purchase Dlo*Games.Eu/O/88171");
        same("POS Purchase Scribble.Org*Zn5T", "POS Purchase Scribble.Org*Qk8R");
        same("Payment To Rent Aug", "Payment To Rent Sep");
        same("POS Purchase Parcel 23/09", "POS Purchase Parcel 24/10");
    }

    @Test
    void differentPeopleAndBranchesStayApart() {
        different("FNB App Rtc Pmt To Gran", "FNB App Rtc Pmt To Piet");
        different("Payshap Account Off-Us Gran", "Payshap Account Off-Us Piet");
        different("POS Purchase Main Road 8", "POS Purchase Main Road 9");
        different("POS Purchase Bigtech *Music", "POS Purchase Bigtech *Storage");
        different("POS Purchase Quick Ride", "POS Purchase Quick Ride Meals");
        assertEquals("", PayeeNames.key("Card Purchase"));
        assertEquals("", PayeeNames.key(null));
    }

    @Test
    void categorisingOnePersonLeavesTheOthersAlone() {
        manager.loadExpenses(List.of(row(1, "Uncategorized", "FNB App Rtc Pmt To Gran"), row(2, "Uncategorized", "FNB App Rtc Pmt To Piet")));
        assertTrue(actions.setCategory(List.of(manager.getExpenses().get(0)), "Gifts").ok());
        assertEquals("Uncategorized", manager.getExpenses().stream().filter(e -> e.getDescription().endsWith("Piet")).findFirst().orElseThrow().getCategory());
    }

    @Test
    void aRuleLearnedFromAChangingCodeMatchesTheNextOne() {
        manager.loadExpenses(List.of(row(1, "Uncategorized", "POS Purchase Pixel Cloud K9Qpsx")));
        actions.setCategory(manager.getExpenses(), "Food");
        assertEquals("Food", state.getCategorizationRules().categorize("POS Purchase Pixel Cloud W2Rtzb"));
    }

    @Test
    void groupsByShopMostFrequentFirst() {
        Expense in = row(9, "Uncategorized", "Payment To Gran");
        in.setIncome(true);
        List<Shop> shops = Shop.group(List.of(row(1, "Uncategorized", "Card Purchase"), row(2, "Uncategorized", "Card Purchase"),
            row(3, "Food", "POS Purchase Blue Door"), row(5, "Uncategorized", "Fuel Purchase Blue Door"), row(4, "Uncategorized", "Payment To Gran"), in,
            row(1, "Food", "Bank charges"), row(2, "Food", "Bank charges"), row(3, "Food", "Bank charges")));
        assertEquals("Bank charges", shops.remove(0).latest().getDescription());
        assertEquals(List.of(2, 1, 1, 1, 1), shops.stream().map(s -> s.rows().size()).toList());
        assertEquals("blue door", shops.get(0).key());
        assertEquals(LocalDate.of(2026, 6, 5), shops.get(0).latest().getDate());
        assertNull(shops.get(0).category());
        assertEquals("Uncategorized", shops.get(1).category());
    }

    @Test
    void aNameShowsEverywhereAndLeavesTheBanksTextAlone() {
        manager.loadExpenses(List.of(row(1, "Food", "POS Purchase Blue Door"), row(2, "Food", "POS Purchase Blue Door"), row(3, "Food", "POS Purchase Other")));
        List<Expense> rows = manager.getExpenses();
        assertTrue(actions.rename(rows.get(0), " Piet's, \"café\" ").ok());
        assertEquals(2, rows.stream().filter(e -> state.shownName(e).equals("Piet's, \"café\"")).count());
        assertEquals("Piet's, \"café\"", state.shownName(row(28, "Food", "Fuel Purchase Blue Door")));
        assertTrue(rows.stream().noneMatch(e -> e.getDescription().contains("Piet")));

        state.loadProfileData(); // as after a restart
        assertEquals("Piet's, \"café\"", state.title(rows.get(0)));
        assertFalse(actions.rename(rows.get(0), "Piet's, \"café\"").changed());
        assertTrue(actions.rename(rows.get(0), "  ").ok());
        assertEquals("Blue Door", state.shownName(rows.get(0)));
        manager.undo();
        assertEquals("Piet's, \"café\"", state.shownName(rows.get(0)));
        state.loadProfileData();
        assertEquals("Piet's, \"café\"", state.shownName(rows.get(0)));
    }

    @Test
    void namesThatCantWorkAreRefused() {
        assertFalse(actions.rename(row(1, "Food", "Card Purchase"), "Lunch").ok());
        assertFalse(actions.rename(row(1, "Food", "POS Purchase Blue Door"), "x".repeat(61)).ok());
        assertTrue(state.getPayeeNames().all().isEmpty());
    }

    @Test
    void bankCapitalsAreShownAsNormalText() {
        assertEquals("Greenleaf Market on Long", MerchantNames.withoutCapitals("GREENLEAF MARKET ON LONG"));
        assertEquals("KFC N1 City", MerchantNames.withoutCapitals("KFC N1 CITY"));
        assertEquals("Dr A Naidoo", MerchantNames.withoutCapitals("DR A NAIDOO"));
        assertEquals("Streamly.com", MerchantNames.withoutCapitals("STREAMLY.COM"));
        assertEquals("ATM Cash & Carry", MerchantNames.withoutCapitals("ATM CASH & CARRY"));
        assertEquals("Blue Door", MerchantNames.withoutCapitals("Blue Door"), "already readable");
    }
}
