package com.wyn.expensetracker;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Finds every charge that keeps coming back: subscriptions, debit orders and memberships, including
 * ones that changed price, skipped a month, stopped long ago, or hide among other purchases at the
 * same merchant (a storage plan between app purchases).
 */
final class SubscriptionFinder {

    /** How often something can be charged, and how far a real charge strays from the exact day. */
    private enum Cadence {
        WEEKLY(RecurrenceType.WEEKLY, 7, 1, 6),
        BIWEEKLY(RecurrenceType.BIWEEKLY, 14, 2, 5),
        MONTHLY(RecurrenceType.MONTHLY, 30.44, 6, 2),
        QUARTERLY(RecurrenceType.QUARTERLY, 91.3, 12, 2),
        YEARLY(RecurrenceType.YEARLY, 365.25, 25, 2);

        final RecurrenceType type;
        final double days;
        final int slack;
        /** Charges needed. More for short gaps: the Friday coffee looks weekly after a month too. */
        final int minCharges;

        Cadence(RecurrenceType type, double days, int slack, int minCharges) {
            this.type = type;
            this.days = days;
            this.slack = slack;
            this.minCharges = minCharges;
        }
    }

    /** Amounts this close are the same price. */
    private static final double SAME_PRICE = 0.02;
    /** A bigger jump than this isn't a price change but a different purchase. */
    private static final double MAX_PRICE_JUMP = 3;
    /** Highest over lowest amount of a subscription priced in another currency. */
    private static final double MAX_DRIFT = 1.15;
    /** The same, from one amount to the next higher one. */
    private static final double MAX_DRIFT_STEP = 1.05;
    /** Online services that charge in dollars or euros, so the rand amount is never quite the same. */
    private static final Pattern ONLINE = Pattern.compile("\\b(subscr\\w*|gmbh|openai|chatgpt|anthropic|claude"
        + "|google|apple|icloud|microsoft|msft|adobe|amazon|aws|github|dropbox|notion|canva|figma|zoom|patreon|linkedin|openrouter|cloudflare"
        + "|digitalocean|jetbrains|cursor|midjourney|playstation|xbox|nintendo|twitch|discord|proton|x corp|vercel|supabase|hetzner|heroku|mongodb|elevenlabs|perplexity|grammarly|nordvpn)\\b",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern WEB_ADDRESS = Pattern.compile("\\.(com|ai|io|net|org|co|app|dev|tech|cloud|so)\\b|\\binc\\b", Pattern.CASE_INSENSITIVE);
    /** Shops and rides that have web addresses too. */
    private static final Set<String> EVERYDAY = Set.of("Groceries", "Fuel", "Eating Out", "Food", "Shopping", "Transport");
    /** A repeat within this many days is a double charge, not the next period. */
    private static final int DOUBLE_CHARGE_DAYS = 3;
    /** With mixed purchases at one merchant, two alike prove nothing. */
    private static final int MIN_AMONG_OTHERS = 3;

    private SubscriptionFinder() {}

    /** Every repeating charge in the ledger, the most expensive per year first. */
    static List<Subscription> find(Collection<? extends Expense> ledger, CurrencyManager cm) {
        return find(ledger, cm, LocalDate.now(), e -> null);
    }

    /**
     * @param accountOf the account a transaction was imported from, or null if unknown. A charge is only
     *                  missing once later statements of the same account are in.
     */
    static List<Subscription> find(Collection<? extends Expense> ledger, CurrencyManager cm, LocalDate today,
                                   Function<Expense, String> accountOf) {
        List<Expense> spend = new ArrayList<>();
        Map<String, LocalDate> newest = new HashMap<>(); // per account; null is the whole ledger
        for (Expense e : ledger) {
            if (e == null || e.getDate() == null || e.getDate().isAfter(today) || e.getRecurringId() != null
                || e instanceof RecurringExpense) continue;
            newest.merge(null, e.getDate(), SubscriptionFinder::later);
            String account = accountOf.apply(e);
            if (account != null) newest.merge(account, e.getDate(), SubscriptionFinder::later);
            // The bank's own fees repeat too, but there is nobody to cancel them with.
            if (!e.isExcluded() && !e.isIncome() && !e.isRefund() && toBase(e, cm) > 0
                && !TransactionClassifier.BANK_FEES.equals(e.getCategory())) spend.add(e);
        }
        Function<Expense, LocalDate> until = e -> newest.get(accountOf.apply(e));
        List<Subscription> found = new ArrayList<>();
        for (List<Expense> merchant : AnomalyDetector.groupByMerchant(spend)) {
            Subscription whole = series(merchant, until, cm, false);
            if (whole != null) {
                found.add(whole);
                continue;
            }
            // A contract's debit orders are a series of their own, whatever else was bought at that company.
            Map<Boolean, List<Expense>> byDebitOrder = merchant.stream()
                .collect(Collectors.partitioningBy(e -> MerchantNames.isDebitOrder(e.getDescription())));
            for (List<Expense> part : byDebitOrder.values()) {
                Subscription contract = part.size() == merchant.size() ? null : series(part, until, cm, false);
                List<Subscription> several = contract != null ? List.of(contract) : byDescription(part, until, cm);
                if (several.isEmpty()) contract = afterPartMonth(part, until, cm);
                if (several.isEmpty() && contract != null) several = List.of(contract);
                found.addAll(several);
            }
        }
        found.sort(Comparator.comparingDouble(Subscription::perYear).reversed());
        return found;
    }

    /**
     * A new contract's first debit order is smaller, for part of a month, and on another day than the
     * full ones. Those then have to be the same each month, or any two equal payments would count.
     */
    private static Subscription afterPartMonth(List<Expense> charges, Function<Expense, LocalDate> until, CurrencyManager cm) {
        if (charges.size() < 3 || !MerchantNames.isDebitOrder(charges.get(0).getDescription())) return null;
        Expense first = charges.get(0), second = charges.get(1);
        if (toBase(first, cm) >= toBase(second, cm) || days(first, second) > 62) return null;
        Subscription full = series(charges.subList(1, charges.size()), until, cm, false);
        return full == null || full.frequency() != RecurrenceType.MONTHLY || full.varies() || !samePrice(full.price(), full.firstPrice()) ? null : full;
    }

    /**
     * One company can sell several things ("GOOGLE YOUTUBEPREMI", "GOOGLE STORAGE"): what is always
     * described the same way is tried as a series of its own first, then the rest by amount.
     */
    private static List<Subscription> byDescription(List<Expense> merchant, Function<Expense, LocalDate> until, CurrencyManager cm) {
        Map<String, List<Expense>> named = merchant.stream()
            .collect(Collectors.groupingBy(e -> MerchantNames.normalizeDescription(e.getDescription()), LinkedHashMap::new, Collectors.toList()));
        List<Subscription> found = new ArrayList<>();
        List<Expense> rest = new ArrayList<>();
        for (List<Expense> same : named.values()) {
            Subscription s = named.size() > 1 && same.size() >= MIN_AMONG_OTHERS ? series(same, until, cm, false) : null;
            if (s != null) found.add(s); else rest.addAll(same);
        }
        found.addAll(amongOtherPurchases(rest, until, cm));
        return joined(found, until, cm);
    }

    /** Looks for series of one price, then joins those that are the same subscription before and after a price change. */
    private static List<Subscription> amongOtherPurchases(List<Expense> merchant, Function<Expense, LocalDate> until, CurrencyManager cm) {
        List<Expense> byAmount = new ArrayList<>(merchant);
        byAmount.sort(Comparator.comparingDouble(e -> toBase(e, cm)));
        List<Subscription> found = new ArrayList<>();
        int start = 0;
        for (int i = 1; i <= byAmount.size(); i++) {
            // To the cent: a subscription's price is fixed, while three lunches are only about the same.
            if (i < byAmount.size() && toBase(byAmount.get(i), cm) - toBase(byAmount.get(i - 1), cm) < 0.005) continue;
            if (i - start >= MIN_AMONG_OTHERS) {
                List<Expense> onePrice = new ArrayList<>(byAmount.subList(start, i));
                onePrice.sort(Comparator.comparing(Expense::getDate));
                Subscription s = series(onePrice, until, cm, true);
                if (s != null) found.add(s);
            }
            start = i;
        }
        found.addAll(driftingAmongOthers(byAmount, found, until, cm));
        return joined(found, until, cm);
    }

    /** One subscription again where it was cut in two by a price change, or by the company billing under a new name. */
    private static List<Subscription> joined(List<Subscription> parts, Function<Expense, LocalDate> until, CurrencyManager cm) {
        List<Subscription> found = new ArrayList<>(parts);
        found.sort(Comparator.comparing(Subscription::since));
        for (int i = 1; i < found.size(); i++) {
            for (int j = i - 1; j >= 0; j--) {
                Subscription before = found.get(j), after = found.get(i);
                if (before.frequency() != after.frequency() || !before.latest().getDate().isBefore(after.since())) continue;
                double low = Math.min(before.price(), after.firstPrice()), high = Math.max(before.price(), after.firstPrice());
                if (!before.merchant().equals(after.merchant()) && high > low * MAX_DRIFT) continue;
                List<Expense> both = new ArrayList<>(before.charges());
                both.addAll(after.charges());
                Subscription whole = series(both, until, cm, true);
                if (whole == null) continue;
                found.set(j, whole);
                found.remove(i--);
                break;
            }
        }
        return found;
    }

    /** A plan billed in dollars between other charges by the same company: never the same to the cent, but always on its day. */
    private static List<Subscription> driftingAmongOthers(List<Expense> byAmount, List<Subscription> already,
                                                          Function<Expense, LocalDate> until, CurrencyManager cm) {
        Set<Expense> used = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Subscription s : already) used.addAll(s.charges());
        List<Expense> left = byAmount.stream().filter(e -> !used.contains(e) && billedAbroad(e)).toList();
        List<Subscription> found = new ArrayList<>();
        int start = 0;
        for (int i = 1; i <= left.size(); i++) {
            if (i < left.size() && toBase(left.get(i), cm) <= toBase(left.get(i - 1), cm) * MAX_DRIFT_STEP) continue;
            List<Expense> alike = new ArrayList<>(left.subList(start, i));
            start = i;
            alike.sort(Comparator.comparing(Expense::getDate));
            if (alike.size() < MIN_AMONG_OTHERS || !onTheDay(alike, Cadence.MONTHLY)) continue;
            Subscription s = series(alike, until, cm, false);
            if (s != null) found.add(s);
        }
        return found;
    }

    /** The charges (oldest first) as one subscription, or null if they aren't regular enough. */
    private static Subscription series(List<Expense> charges, Function<Expense, LocalDate> until, CurrencyManager cm, boolean amongOthers) {
        List<Expense> billed = new ArrayList<>();
        for (Expense e : charges) {
            Expense last = billed.isEmpty() ? null : billed.get(billed.size() - 1);
            if (last != null && days(last, e) <= DOUBLE_CHARGE_DAYS && samePrice(toBase(last, cm), toBase(e, cm))) continue;
            billed.add(e);
        }
        int n = billed.size();
        if (n < 2) return null;
        Cadence cadence = cadence(billed);
        if (cadence == null || n < cadence.minCharges) return null;
        // Between other purchases, equal amounts months apart can be chance; it takes a longer run.
        if (amongOthers && (n < MIN_AMONG_OTHERS || cadence == Cadence.QUARTERLY && n < MIN_AMONG_OTHERS + 1)) return null;

        // A cloud service that bills for what was used can cost ten times as much a month later.
        boolean metered = n >= 4 && billedAbroad(billed.get(n - 1)) && onTheDay(billed, cadence);
        int changes = 0;
        double low = Double.MAX_VALUE, high = 0;
        for (int i = 0; i < n; i++) {
            double amount = toBase(billed.get(i), cm);
            low = Math.min(low, amount);
            high = Math.max(high, amount);
            if (i == 0) continue;
            double before = toBase(billed.get(i - 1), cm);
            if (samePrice(before, amount)) continue;
            if (!metered && Math.max(before, amount) > Math.min(before, amount) * MAX_PRICE_JUMP) return null;
            changes++;
        }
        boolean yearly = cadence == Cadence.YEARLY;
        // A yearly price usually goes up each time, so any change is allowed there; otherwise most
        // charges have to match the one before.
        boolean varies = !yearly && changes > (n - 1) / 3;
        // Billed in another currency, the amount drifts with the exchange rate.
        boolean drifts = varies && !amongOthers && high <= low * MAX_DRIFT && onTheDay(billed, cadence)
            && (n >= 4 || billedAbroad(billed.get(n - 1)));
        if (varies && !drifts && !metered && !regularBill(billed, cadence, high / low)) return null;
        // Two alike a month apart say something only when nothing else was ever bought there.
        if (n == 2 && !yearly && (changes > 0 && !drifts || amongOthers)) return null;
        if (n == 2 && yearly && high > low * 1.3) return null;

        Expense latest = billed.get(n - 1);
        // What it costs now: the last few months for metered services, which grow; half a year for bills with seasons.
        double price = varies ? billed.subList(n - Math.min(n, metered ? 3 : 6), n).stream().mapToDouble(e -> toBase(e, cm)).average().orElse(0)
            : toBase(latest, cm);
        boolean active = !until.apply(latest).isAfter(latest.getDate().plusDays(Math.round(cadence.days) + Math.max(7, cadence.slack * 2L)));
        return new Subscription(name(latest), latest.getCategory(), List.copyOf(charges), cadence.type,
            cents(price), varies && (drifts || !metered) ? cents(price) : cents(toBase(billed.get(0), cm)), varies, active);
    }

    /** The cadence nearly all the gaps fit, allowing the odd skipped one; null if there is none. */
    private static Cadence cadence(List<Expense> billed) {
        int gaps = billed.size() - 1;
        for (Cadence c : Cadence.values()) {
            int exact = 0, skipped = 0;
            for (int i = 1; i <= gaps; i++) {
                long days = days(billed.get(i - 1), billed.get(i));
                if (Math.abs(days - c.days) <= c.slack) exact++;
                else if (Math.abs(days - 2 * c.days) <= c.slack || Math.abs(days - 3 * c.days) <= c.slack) skipped++;
            }
            int neither = gaps - exact - skipped;
            if (neither <= gaps / 6 && exact >= Math.ceil(gaps * 0.65)) return c;
        }
        return null;
    }

    /** Bills with a different amount each time have to be very regular, or every monthly shop would count. */
    private static boolean regularBill(List<Expense> billed, Cadence cadence, double spread) {
        return billed.size() >= 4 && spread <= MAX_PRICE_JUMP && onTheDay(billed, cadence);
    }

    private static boolean billedAbroad(Expense e) {
        String d = e.getDescription();
        return e.getCurrency() != null || d != null && (ONLINE.matcher(d).find() || !EVERYDAY.contains(e.getCategory()) && WEB_ADDRESS.matcher(d).find());
    }

    private static boolean onTheDay(List<Expense> billed, Cadence cadence) {
        if (cadence.days < 28) return false;
        for (int i = 1; i < billed.size(); i++) {
            if (Math.abs(days(billed.get(i - 1), billed.get(i)) - cadence.days) > 4) return false;
        }
        return true;
    }

    private static LocalDate later(LocalDate a, LocalDate b) { return a.isAfter(b) ? a : b; }

    private static boolean samePrice(double a, double b) {
        return Math.abs(a - b) <= Math.max(1, Math.max(a, b) * SAME_PRICE);
    }

    private static long days(Expense from, Expense to) { return ChronoUnit.DAYS.between(from.getDate(), to.getDate()); }

    private static double toBase(Expense e, CurrencyManager cm) { return cm.toBase(e.getAmount(), e.getCurrency()); }

    private static double cents(double amount) { return Math.round(amount * 100) / 100.0; }

    private static String name(Expense e) {
        return e.getDescription() == null || e.getDescription().isBlank() ? e.getCategory() : e.getDescription().trim();
    }
}
