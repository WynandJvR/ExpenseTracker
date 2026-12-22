package com.wyn.expensetracker;

import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Measures the Check-up on many made-up bank histories where the right answers are known:
 * how many repeating payments it misses, and how much ordinary spending it wrongly flags.
 */
class DetectionAccuracyTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 20);
    private static final LocalDate START = LocalDate.of(2025, 6, 1);

    private record Merchant(String text, String category, double low, double high) {}

    private static final List<Merchant> SHOPS = List.of(
        new Merchant("POS Purchase Checkers Somerville %d", "Groceries", 60, 1400),
        new Merchant("POS Purchase Spar Northtown %d", "Groceries", 40, 700),
        new Merchant("POS Purchase Woolworths Bayside %d", "Groceries", 80, 900),
        new Merchant("Fuel Purchase Engen Ring Road %d", "Fuel", 300, 1100),
        new Merchant("Fuel Purchase Shell Swellendam %d", "Fuel", 300, 1100),
        new Merchant("POS Purchase Vida E Caffe %d", "Eating Out", 38, 95),
        new Merchant("POS Purchase Steers %d", "Eating Out", 70, 260),
        new Merchant("Uber Trip Help.uber.com %d", "Transport", 35, 210),
        new Merchant("Takealot Online %d", "Shopping", 90, 1600),
        new Merchant("POS Purchase Dis-Chem %d", "Health", 60, 650),
        new Merchant("Prepaid Electricity %d", "Electricity", 100, 600),
        new Merchant("FNB App Payment To John", "Payments", 100, 900),
        new Merchant("FNB App Payment To Mom", "Payments", 200, 1500),
        new Merchant("FNB App Prepaid Airtime", "Airtime", 29, 120),
        new Merchant("Internet Pmt To Garden Service", "Home", 350, 700));

    private static final class History {
        final Random random;
        final List<Expense> ledger = new ArrayList<>();
        /** Payments that repeat, by the words that identify them, and whether they still run. */
        final Map<String, Boolean> truth = new LinkedHashMap<>();
        final Set<Expense> odd = Collections.newSetFromMap(new IdentityHashMap<>());

        History(long seed) {
            random = new Random(seed);
            LocalDate long1 = START, late = START.plusMonths(9 + random.nextInt(5));
            repeat("Magtape Debit Planet Fitness %d", "Health", 299 + random.nextInt(150), long1, null, 0, 0);
            repeat("Debit Order Outsurance %d", "Insurance", 900 + random.nextInt(800), long1, null, 0, 0.08);
            repeat("Netflix.com", "Subscriptions", 199, long1, null, 0, 0.15);
            repeat("Openai Chatgpt Subscr", "Software", 370, late, null, 0.035, 0);
            repeat("Magtape Debit Mobi Content %d", "Uncategorized", 49 + random.nextInt(90), late, null, 0, 0);
            repeat("Showmax", "Subscriptions", 99, long1, long1.plusMonths(8), 0, 0);
            repeat("DebiCheck Vodacom %d", "Airtime", 349 + random.nextInt(300), long1, null, 0, 0.06);
            repeat("Municipality Hessequa %d", "Utilities", 1300, long1, null, 0.22, 0);
            Expense yearly = null;
            for (int y = 0; y < 2; y++) yearly = add(1150 + 80 * y, "Insurance", LocalDate.of(2025 + y, 9, 14 + random.nextInt(3)), "AA Membership");
            truth.put("AA Membership", true);

            for (LocalDate d = START; !d.isAfter(TODAY); d = d.plusDays(1)) {
                for (int i = random.nextInt(4); i > 0; i--) {
                    Merchant m = SHOPS.get(random.nextInt(SHOPS.size()));
                    // Small amounts cluster at round prices, as they do in real life.
                    double amount = m.low + Math.pow(random.nextDouble(), 2) * (m.high - m.low);
                    amount = m.text.contains("Airtime") || m.text.contains("Electricity") || m.text.contains("Payment")
                        ? Math.round(amount / 50) * 50 + 50 : Math.round(amount * 100) / 100.0;
                    add(amount, m.category, d, m.text);
                }
            }
            odd.add(add(85, "Bank Fees", TODAY.minusDays(30 + random.nextInt(200)), "Unpaid Debit Order Fee"));
            odd.add(add(9800 + random.nextInt(5000), "Shopping", TODAY.minusDays(20 + random.nextInt(200)), "Zxr Holdings Trading"));
            LocalDate twice = TODAY.minusDays(20 + random.nextInt(200));
            add(1249, "Shopping", twice, "Incredible Connection 771");
            odd.add(add(1249, "Shopping", twice.plusDays(1), "Incredible Connection 772"));
        }

        /** Monthly, moved to Monday when it falls on a weekend; {@code wobble} varies each amount, {@code rise} once. */
        void repeat(String text, String category, double amount, LocalDate from, LocalDate until, double wobble, double rise) {
            int day = random.nextInt(27);
            int riseAt = 4 + random.nextInt(8);
            for (int m = 0; ; m++) {
                LocalDate date = from.plusMonths(m).plusDays(day);
                if (date.getDayOfWeek() == DayOfWeek.SATURDAY) date = date.plusDays(2);
                if (date.getDayOfWeek() == DayOfWeek.SUNDAY) date = date.plusDays(1);
                if (date.isAfter(TODAY) || until != null && date.isAfter(until)) break;
                double a = amount * (m >= riseAt ? 1 + rise : 1) * (1 + wobble * (2 * random.nextDouble() - 1));
                add(Math.round(a * 100) / 100.0, category, date, text);
            }
            truth.put(text.replace(" %d", "").replaceAll("^(Magtape Debit|Debit Order|DebiCheck) ", ""), until == null);
        }

        Expense add(double amount, String category, LocalDate date, String text) {
            Expense e = new Expense(amount, category, date, text.contains("%d") ? String.format(text, 1000 + random.nextInt(9000)) : text);
            e.setImportId("imp");
            ledger.add(e);
            return e;
        }
    }

    @Test
    void findsNearlyEverythingAndRarelyCriesWolf() {
        int histories = 40, expected = 0, found = 0, wrongStatus = 0, invented = 0, oddExpected = 0, oddFound = 0, oddInvented = 0;
        Map<String, Integer> missed = new TreeMap<>(), extra = new TreeMap<>(), oddExtra = new TreeMap<>(), oddMissed = new TreeMap<>();
        CurrencyManager cm = new CurrencyManager();
        for (int seed = 200; seed < 200 + histories; seed++) {
            History h = new History(seed);
            Checkup c = Checkup.of(h.ledger, List.of(), Set.of(), "R", cm, SharedState.computeRecurringCoverage(h.ledger, cm), TODAY, e -> null);
            Set<String> seen = new HashSet<>();
            for (Checkup.Item i : c.repeating()) {
                String name = i.payment().name();
                String match = h.truth.keySet().stream().filter(name::contains).findFirst().orElse(null);
                if (match == null || !seen.add(match)) {
                    invented++;
                    extra.merge((match == null ? "" : "twice: ") + name.replaceAll(" \\d+$", ""), 1, Integer::sum);
                } else if (h.truth.get(match) != i.payment().active()) {
                    wrongStatus++;
                    extra.merge("wrong status: " + match, 1, Integer::sum);
                }
            }
            for (String t : h.truth.keySet()) if (!seen.contains(t)) missed.merge(t, 1, Integer::sum);
            expected += h.truth.size();
            found += seen.size();
            for (Expense e : h.odd) {
                oddExpected++;
                if (c.unusual().stream().anyMatch(a -> a.getExpense() == e)) oddFound++;
                else oddMissed.merge(e.getDescription(), 1, Integer::sum);
            }
            for (Anomaly a : c.unusual()) {
                if (h.odd.contains(a.getExpense())) continue;
                oddInvented++;
                oddExtra.merge(a.getType() + " " + a.getExpense().getDescription().replaceAll(" \\d+$", ""), 1, Integer::sum);
            }
        }
        String report = String.format("repeating: found %d of %d, wrong status %d, invented %d (%.2f per history)%n  missed %s%n  extra %s%n"
                + "unusual: found %d of %d, %.1f others per history%n  missed %s%n  others %s", found, expected, wrongStatus, invented,
            invented / (double) histories, missed, extra, oddFound, oddExpected, oddInvented / (double) histories, oddMissed, oddExtra);
        System.out.println(report);
        assertTrue(found >= expected * 0.99, report);
        assertTrue(wrongStatus <= expected * 0.01, report);
        assertTrue(invented <= histories * 0.15, report);
        assertTrue(oddFound >= oddExpected * 0.97, report);
        assertTrue(oddInvented <= histories * 2, report);
    }
}
