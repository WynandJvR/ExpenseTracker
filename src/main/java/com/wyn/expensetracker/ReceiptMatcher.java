package com.wyn.expensetracker;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the emailed receipt for a payment. Both the shop and the amount have to agree. When the bank
 * doesn't name the shop, the exact amount, the date and an email that is clearly a receipt must.
 */
final class ReceiptMatcher {
    /**
     * A receipt and the payment it belongs to. {@code file} is the PDF, or the email's words when there is none.
     * {@code id} tells this email from any other, in every export it's in. {@code sure} when the whole name of
     * the shop and the total both agree, so there's nothing for the user to decide.
     */
    record Match(Expense payment, String id, String shop, String subject, LocalDate emailed, byte[] file, String extension, boolean sure) {}

    /**
     * An email that might be a receipt, with the amounts in it read once. {@code totals} are those it says were paid;
     * {@code fullNames} what the shop is called, each run together as one word.
     */
    record Candidate(MailReader.Email email, String id, String shop, Set<String> names, Set<String> fullNames, Set<Long> amounts, Set<Long> totals,
                     Map<String, Set<Double>> foreignTotals, byte[] pdf) {}

    /** Banks date a payment on the day or a few days later. */
    private static final int DAYS_BEFORE = 2, DAYS_AFTER = 6;
    /** How far the bank's exchange rate may be from the usual one. */
    private static final double RATE_MARGIN = 0.12;
    /** Shops needed to work out an exchange rate the user hasn't set. */
    private static final int RATE_EVIDENCE = 3;

    private static final Pattern RECEIPT = Pattern.compile("(?i)\\b(receipt|invoice|order|payment|paid|purchase|kwitansie|faktuur|bestelling)\\b");
    private static final Pattern NOT_PROOF = Pattern.compile("(?i)\\b(quote|quotation|statement|unpaid|overdue|failed|declined|reminder|refund(ed)?|cancell?ed|cancellation|unsuccessful|due|not|cannot|\\w+n['’]t|unable|pending|awaiting|expired|abandoned|credit note|complete your|order (your|now|today|online)|sale|% off|jobs?)\\b");
    /** About the parcel rather than the payment. */
    private static final Pattern DELIVERY = Pattern.compile("(?i)\\b(on (its|the) way|out for delivery|delivered|delivery|shipped|dispatched|courier|collected|collection)\\b");
    private static final String NUMBER = "(\\d{1,3}(?:[ ,\\u00a0\\u202f]\\d{3}){1,4}(?:[.,]\\d{2})?(?![.,]?\\d)|\\d{1,3}(?:\\.\\d{3}){1,4}(?:,\\d{2})?(?![.,]?\\d)|\\d+(?:[.,]\\d{2})?(?![.,]?\\d))";
    private static final Map<String, String> FOREIGN = Map.of("USD", "$", "EUR", "€", "GBP", "£");
    private static final Pattern FROM_SHOP = Pattern.compile(
        "(?i)\\b(?:receipt|invoice|order|purchase|payment)\\b[^\\n]{0,20}?\\b(?:from|to)\\s+(.{2,60}?)(?=\\s+(?:for|of|on|is|has|was)\\b|\\s*[#\\[(:|]|\\s+-|[.!]?$)");
    private static final Pattern COMPANY = Pattern.compile("(?i)[,\\s]+(inc|llc|ltd|limited|pbc|gmbh|\\(?pty\\)?(\\s+ltd)?|cc)\\.?$");
    /** The part of a shop that sent the email: "Blue Door - Support Dept". */
    private static final Pattern DEPARTMENT = Pattern.compile("(?i)[\\s|–-]+(support( dept\\.?| team)?|orders|receipts|billing|payments|customer (care|service)|no-?reply)$");
    /** "Your order from 30 Oct 2026" says when, not where. */
    private static final Pattern A_DATE = Pattern.compile("(?i)\\b(\\d{1,2}(st|nd|rd|th)?\\s+(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)\\p{L}*|(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)\\p{L}*\\s+\\d{1,2})\\b|\\d{1,4}[/-]\\d{1,2}[/-]\\d{1,4}");
    /** Words that say nothing about which shop it is. */
    private static final Set<String> COMMON = Set.of("receipt", "receipts", "payment", "payments", "invoice", "order", "orders", "online", "store",
        "shop", "team", "billing", "support", "info", "noreply", "reply", "mail", "email", "the", "and", "from", "your", "purchase", "card", "south",
        "africa", "corp", "com", "co", "za", "inc", "llc", "ltd", "pty", "limited", "to", "org", "net", "www", "app", "fnb", "pos", "for", "service", "services", "messaging", "notifications", "accounts",
        "yoco", "paypal", "payfast", "paystack", "stripe", "ozow", "snapscan", "zapper", "gmail", "outlook", "hotmail");

    private final CurrencyManager currencies;
    private final Pattern baseAmount;

    ReceiptMatcher(CurrencyManager currencies) {
        this.currencies = currencies;
        this.baseAmount = amount(CurrencyManager.getSymbol(currencies.getBaseCurrency()), currencies.getBaseCurrency());
    }

    private static Pattern amount(String symbol, String code) {
        String sign = Pattern.quote(symbol), before = code.equals("USD") ? "(?:US)?" + sign : sign;
        // "€49,90" and "49,90 €"; a letter like R only ever comes first.
        String after = symbol.matches("[$€£]") ? "(?:" + code + "\\b|" + sign + "(?!\\s?\\d))" : code + "\\b";
        return Pattern.compile("(?<![\\p{L}\\d$€£])(?:" + before + "|" + code + ")\\s?" + NUMBER + "|(?<![\\d.,])" + NUMBER + "\\s?" + after);
    }

    /** An amount the email says was paid; a subtotal isn't. */
    private static Pattern total(Pattern amount) {
        return Pattern.compile("(?i)(?<!sub[ -])\\b(?:total|paid|charged|amount|payment of)\\b[^\\d$€£]{0,25}(?-i:" + amount.pattern() + ")");
    }

    /** Payments that could still use a receipt. */
    static List<Expense> waiting(Collection<Expense> ledger) {
        return ledger.stream().filter(e -> e.getRecurringId() == null && !(e instanceof RecurringExpense) && !e.isIncome() && !e.isRefund()
            && !e.isExcluded() && (e.getReceiptPath() == null || e.getReceiptPath().isEmpty())).toList();
    }

    /** Whether a subject is that of proof of payment, rather than a quote, a reminder or an advert. */
    static boolean isReceipt(String subject) { return RECEIPT.matcher(subject).find() && !NOT_PROOF.matcher(subject).find(); }

    /** What's needed from an email, or null when it can't be a receipt. {@code pdfText} reads a PDF's words. */
    Candidate candidate(MailReader.Email email, java.util.function.Function<byte[], String> pdfText) {
        if (!isReceipt(email.subject())) return null;
        String text = email.subject() + " " + email.text();
        byte[] pdf = null;
        for (byte[] file : email.pdfs()) {
            String words = pdfText.apply(file);
            if (words.isBlank()) continue;
            // Several attached: the receipt itself is better proof than the invoice.
            if (pdf == null || words.toLowerCase(Locale.ROOT).contains("receipt")) pdf = file;
            text += " " + words.replaceAll("\\s+", " ");
        }
        Set<Long> amounts = new HashSet<>(), totals = new HashSet<>();
        for (Matcher m = baseAmount.matcher(text); m.find(); ) {
            amounts.add(cents(value(m)));
            // "R250 120 Main Road" may be R250 and an address.
            String first = number(m).split("[ \\u00a0\\u202f]")[0];
            if (first.matches("\\d+")) amounts.add(cents(Double.parseDouble(first)));
        }
        for (Matcher m = total(baseAmount).matcher(text); m.find(); ) totals.add(cents(value(m)));
        for (Matcher m = baseAmount.matcher(email.subject()); m.find(); ) totals.add(cents(value(m)));
        Map<String, Set<Double>> foreign = new TreeMap<>();
        for (Map.Entry<String, String> f : FOREIGN.entrySet()) {
            if (f.getKey().equals(currencies.getBaseCurrency())) continue;
            // Marketing is full of dollar prices, so only an amount said to be paid or the total counts.
            Matcher m = total(amount(f.getValue(), f.getKey())).matcher(text);
            while (m.find()) foreign.computeIfAbsent(f.getKey(), k -> new HashSet<>()).add(value(m));
        }
        if (amounts.isEmpty() && foreign.isEmpty()) return null;
        String shop = shopName(email);
        String domain = email.address().replaceFirst("^.*@", "").replaceFirst("\\.(co|com|org|net)?\\.?\\p{L}+$", "");
        Set<String> names = words(shop + " " + email.from() + " " + domain), fullNames = new HashSet<>();
        for (String name : List.of(shop, email.from(), domain)) fullNames.add(String.join("", words(name)));
        fullNames.removeIf(n -> n.length() < 4);
        // A big mailbox has thousands of these, so keep only what a match needs.
        MailReader.Email kept = new MailReader.Email(email.date(), email.from(), email.address(), email.subject(), pdf == null ? email.text() : "", List.of());
        return new Candidate(kept, id(kept, pdf), shop, names, fullNames, amounts, totals, foreign, pdf);
    }

    private static String id(MailReader.Email email, byte[] pdf) {
        try {
            java.security.MessageDigest hash = java.security.MessageDigest.getInstance("SHA-256");
            hash.update(String.join("\n", email.date().toString(), email.address(), email.subject(), email.text()).getBytes(StandardCharsets.UTF_8));
            if (pdf != null) hash.update(pdf);
            return java.util.HexFormat.of().formatHex(hash.digest(), 0, 16);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every Java has it
        }
    }

    /** "Receipt from Blue Door for R20" names the shop better than the payment company that sent it. */
    static String shopName(MailReader.Email email) {
        Matcher m = FROM_SHOP.matcher(email.subject());
        String name = m.find() && !words(m.group(1)).isEmpty() && !A_DATE.matcher(m.group(1)).find() ? m.group(1) : email.from();
        if (name.isBlank()) name = email.address().replaceFirst("^.*@", "");
        String clean = name.trim();
        for (String before = ""; !before.equals(clean); ) {
            before = clean;
            clean = COMPANY.matcher(clean).replaceFirst("").trim();
            String shorter = DEPARTMENT.matcher(clean).replaceFirst("").trim();
            if (!words(shorter).isEmpty()) clean = shorter;
        }
        return clean.length() > PayeeNames.MAX_LENGTH ? clean.substring(0, PayeeNames.MAX_LENGTH).trim() : clean;
    }

    private static Set<String> words(String text) {
        Set<String> words = new LinkedHashSet<>(Arrays.asList(text.toLowerCase(Locale.ROOT).replaceAll("['’]s\\b", "").split("[^\\p{L}\\p{N}]+")));
        words.removeIf(w -> w.isEmpty() || COMMON.contains(w) || w.matches("\\d+"));
        return words;
    }

    private static String number(Matcher m) { return m.group(1) != null ? m.group(1) : m.group(2); }

    private static double value(Matcher m) {
        String s = number(m).replaceAll("[ \\u00a0\\u202f]", "");
        boolean cents = s.matches(".*[.,]\\d{2}");
        String digits = s.replaceAll("[.,]", "");
        return Double.parseDouble(digits) / (cents ? 100 : 1);
    }

    private static long cents(double amount) { return Math.round(amount * 100); }

    // ------------------------------------------------------------ matching

    /** How strong a pair is, from the shop's whole name with the total down to a total without a name. */
    private static final int SURE = 4, TOTAL = 3, FITS = 2, NAMELESS = 1;

    /** {@code gap} is how badly the dates fit: a payment normally comes on the day of the email or after it. */
    private record Pair(Expense payment, Candidate mail, int strength, long gap) {
        long lag() { return ChronoUnit.DAYS.between(mail.email.date(), payment.getDate()); }
    }

    /** Whether an email could be about one of these payments. Most of a mailbox isn't, and doesn't need remembering. */
    boolean isUseful(Candidate c, Collection<Expense> payments) {
        for (Expense e : payments) {
            if (inTime(e, c) && (c.amounts.contains(cents(currencies.toBase(e.getAmount(), e.getCurrency())))
                || !c.foreignTotals.isEmpty() && sameShop(names(e), c.names, 3))) return true;
        }
        return false;
    }

    private static boolean inTime(Expense e, Candidate c) {
        long gap = ChronoUnit.DAYS.between(c.email.date(), e.getDate());
        return gap >= -DAYS_BEFORE && gap <= DAYS_AFTER;
    }

    /** The words of the bank's name for the shop, in order; empty when the bank doesn't say. */
    private static Set<String> names(Expense e) {
        return isNameless(e) ? Set.of() : words(MerchantNames.readable(e.getDescription()));
    }

    /** For a purchase in another currency some banks print what the shop charged: "POS Purchase 10.40 Pixelcloud". */
    private static final Pattern CHARGED = Pattern.compile("(?i)purchase (\\d+\\.\\d{2}) (?=.*\\p{L}{2})");

    private static boolean isNameless(Expense e) {
        return e.getDescription() == null || e.getDescription().isBlank() || UnusualFinder.NAMELESS.matcher(e.getDescription().trim()).matches();
    }

    /** One stray amount in an email proves little, so without a name it has to be what the email says was paid in all. */
    private static boolean isTheTotal(long amount, Candidate c) {
        return c.totals.contains(amount) && c.totals.stream().allMatch(t -> t <= amount);
    }

    /** The same, or the only amount in the email. */
    private static boolean isAllThatWasPaid(long amount, Candidate c) {
        return c.totals.isEmpty() ? c.amounts.size() == 1 && c.amounts.contains(amount) : isTheTotal(amount, c);
    }

    /**
     * Whether the bank's text starts with the shop's whole name, or is that name cut short. Sharing a first word
     * isn't enough: "Cape Garage" isn't "Cape Books".
     */
    private static boolean isTheShop(Set<String> bank, Candidate c) {
        String text = String.join("", bank);
        Set<String> starts = new HashSet<>();
        StringBuilder start = new StringBuilder();
        for (String word : bank) starts.add(start.append(word).toString());
        return c.fullNames.stream().anyMatch(n -> starts.contains(n) || n.length() >= 6 && text.startsWith(n)
            || text.length() >= 6 && n.startsWith(text));
    }

    /** An order confirmation and an invoice for one purchase: the second isn't the receipt of another payment. */
    private static boolean sameBuy(Candidate a, Candidate b) {
        Set<Long> of = a.totals.isEmpty() ? a.amounts : a.totals, other = b.totals.isEmpty() ? b.amounts : b.totals;
        return a.shop.equalsIgnoreCase(b.shop) && Math.abs(ChronoUnit.DAYS.between(a.email.date(), b.email.date())) <= 2
            && (!Collections.disjoint(of, other) || a.foreignTotals.values().stream().anyMatch(t -> b.foreignTotals.values().stream().anyMatch(u -> !Collections.disjoint(t, u))));
    }

    /** Emails of different days, each as long before its payment as the other: someone who buys the same thing every day. */
    private static boolean eachItsOwn(Pair a, Pair b) { return a.lag() == b.lag() && !a.mail.email.date().equals(b.mail.email.date()); }

    List<Match> match(Collection<Expense> payments, List<Candidate> found) { return match(payments, found, List.of()); }

    /**
     * At most one receipt per payment and one payment per receipt, the surest first.
     *
     * @param taken emails that became a receipt, or were turned down, before
     */
    List<Match> match(Collection<Expense> payments, List<Candidate> found, List<Candidate> taken) {
        // Every export holds the whole mailbox, so the same email can be in several.
        Map<String, Candidate> once = new java.util.LinkedHashMap<>();
        for (Candidate c : found) once.putIfAbsent(c.id, c);
        Collection<Candidate> mails = once.values();
        List<Pair> pairs = new ArrayList<>();
        Map<String, Map<Candidate, Double>> ratios = new TreeMap<>(); // one per email
        List<Pair> foreign = new ArrayList<>();
        for (Expense e : payments) {
            boolean nameless = isNameless(e);
            Set<String> names = names(e);
            double paid = currencies.toBase(e.getAmount(), e.getCurrency());
            Matcher printed = CHARGED.matcher(nameless ? "" : e.getDescription());
            double charged = printed.find() ? Double.parseDouble(printed.group(1)) : 0;
            List<Pair> unnamed = new ArrayList<>();
            for (Candidate c : mails) {
                if (!inTime(e, c)) continue;
                long days = ChronoUnit.DAYS.between(c.email.date(), e.getDate()), gap = days >= 0 ? 2 * days : 1 - 2 * days;
                boolean exact = c.amounts.contains(cents(paid));
                if (nameless) {
                    if (exact && isTheTotal(cents(paid), c)) unnamed.add(new Pair(e, c, NAMELESS, gap));
                } else if (exact && sameShop(names, c.names, 1)) {
                    pairs.add(new Pair(e, c, !isAllThatWasPaid(cents(paid), c) ? FITS : isTheShop(names, c) ? SURE : TOTAL, gap));
                } else if (sameShop(names, c.names, 3)) {
                    if (charged > 0) { // no need to go by the rate
                        if (c.foreignTotals.values().stream().anyMatch(t -> t.contains(charged))) {
                            boolean all = c.foreignTotals.values().stream().allMatch(t -> Collections.max(t) <= charged);
                            pairs.add(new Pair(e, c, all && isTheShop(names, c) ? SURE : FITS, gap));
                        }
                        continue;
                    }
                    c.foreignTotals.forEach((code, totals) -> {
                        double total = Collections.max(totals);
                        if (total > 0) ratios.computeIfAbsent(code, k -> new IdentityHashMap<>()).put(c, paid / total);
                    });
                    if (!c.foreignTotals.isEmpty()) foreign.add(new Pair(e, c, FITS, gap));
                }
            }
            // Two different shops with that amount: there's no telling which it was.
            if (unnamed.stream().map(p -> p.mail.shop.toLowerCase(Locale.ROOT)).distinct().count() == 1) pairs.addAll(unnamed);
        }
        for (Pair p : foreign) {
            double paid = currencies.toBase(p.payment.getAmount(), p.payment.getCurrency());
            boolean fits = p.mail.foreignTotals.entrySet().stream().anyMatch(f -> {
                double rate = rate(f.getKey(), ratios.get(f.getKey()));
                return rate > 0 && f.getValue().stream().anyMatch(t -> t > 0 && Math.abs(paid / t / rate - 1) <= RATE_MARGIN);
            });
            if (fits) pairs.add(p);
        }
        pairs.sort(Comparator.comparingInt((Pair p) -> -p.strength)
            .thenComparing(p -> DELIVERY.matcher(p.mail.email.subject()).find()).thenComparingLong(Pair::gap)
            .thenComparing(p -> p.payment.getDate()).thenComparing(p -> p.mail.email.date()));
        List<Pair> matched = new ArrayList<>();
        Set<Object> used = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Match> matches = new ArrayList<>();
        for (Pair p : pairs) {
            if (used.contains(p.payment) || used.contains(p.mail)) continue;
            used.add(p.payment);
            used.add(p.mail);
            boolean sure = p.strength == SURE && matched.stream().noneMatch(o -> sameBuy(o.mail, p.mail) && !eachItsOwn(o, p))
                && taken.stream().noneMatch(o -> sameBuy(o, p.mail) && (p.lag() != 0 || o.email.date().equals(p.mail.email.date())));
            matched.add(p);
            MailReader.Email m = p.mail.email;
            matches.add(new Match(p.payment, p.mail.id, p.mail.shop, m.subject(), m.date(), p.mail.pdf != null ? p.mail.pdf : asText(m), p.mail.pdf != null ? ".pdf" : ".txt", sure));
        }
        matches.sort(Comparator.comparing((Match m) -> m.payment.getDate()).reversed());
        return matches;
    }

    /** The user's rate, or the usual one between the receipts and what the bank took; 0 when unknown. */
    private double rate(String code, Map<Candidate, Double> ratios) {
        if (currencies.hasRate(code)) return currencies.toBase(1, code);
        if (ratios == null || ratios.size() < RATE_EVIDENCE) return 0;
        List<Double> sorted = ratios.values().stream().sorted().toList();
        return sorted.get(sorted.size() / 2);
    }

    /** Banks cut names short and run them together ("BLUEDOORCOZA"), so the start of a longer word is enough. */
    private static boolean sameShop(Set<String> bank, Set<String> shop, int shortest) {
        if (bank.isEmpty()) return false;
        // The bank puts the shop's name first and often a town after it, which many shops share.
        if (sameName(Set.of(bank.iterator().next()), shop, shortest)) return true;
        return bank.stream().filter(w -> sameName(Set.of(w), shop, 3)).count() >= 2;
    }

    private static boolean sameName(Set<String> a, Set<String> b, int shortest) {
        for (String x : a) for (String y : b) {
            if (x.equals(y) && x.length() >= shortest) return true;
            if (Math.min(x.length(), y.length()) >= 4 && (x.startsWith(y) || y.startsWith(x))) return true;
        }
        return false;
    }

    private static byte[] asText(MailReader.Email m) {
        return ("From: " + m.from() + " <" + m.address() + ">\nDate: " + m.date() + "\nSubject: " + m.subject() + "\n\n"
            + m.text().replaceAll("(.{60,100}?) ", "$1\n") + "\n").getBytes(StandardCharsets.UTF_8);
    }
}
