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
    /** A receipt and the payment it belongs to. {@code file} is the PDF, or the email's words when there is none. */
    record Match(Expense payment, String shop, String subject, LocalDate emailed, byte[] file, String extension) {}

    /** An email that might be a receipt, with the amounts in it read once. */
    record Candidate(MailReader.Email email, String shop, Set<String> names, Set<Long> amounts,
                     Map<String, Set<Double>> foreignTotals, byte[] pdf) {}

    /** Banks date a payment on the day or a few days later. */
    private static final int DAYS_BEFORE = 2, DAYS_AFTER = 6;
    /** How far the bank's exchange rate may be from the usual one. */
    private static final double RATE_MARGIN = 0.12;
    /** Shops needed to work out an exchange rate the user hasn't set. */
    private static final int RATE_EVIDENCE = 3;

    private static final Pattern RECEIPT = Pattern.compile("(?i)\\b(receipt|invoice|order|payment|paid|purchase|kwitansie|faktuur|bestelling)\\b");
    private static final Pattern NOT_PROOF = Pattern.compile("(?i)\\b(quote|quotation|statement|unpaid|overdue|failed|declined|reminder|refund(ed)?|sale|% off|jobs?)\\b");
    /** About the parcel rather than the payment. */
    private static final Pattern DELIVERY = Pattern.compile("(?i)\\b(on (its|the) way|out for delivery|delivered|delivery|shipped|dispatched|courier|collected|collection)\\b");
    private static final String NUMBER = "(\\d{1,3}(?:[ ,\\u00a0\\u202f]\\d{3})+(?:[.,]\\d{2})?(?!\\d)|\\d+(?:[.,]\\d{2})?(?!\\d))";
    private static final Map<String, String> FOREIGN = Map.of("USD", "$", "EUR", "€", "GBP", "£");
    private static final Pattern FROM_SHOP = Pattern.compile(
        "(?i)\\b(?:receipt|invoice|order|purchase|payment)\\b[^\\n]{0,20}?\\b(?:from|to)\\s+(.{2,60}?)(?=\\s+(?:for|of|on|is|has|was)\\b|\\s*[#\\[(:|]|\\s+-|[.!]?$)");
    private static final Pattern COMPANY = Pattern.compile("(?i)[,\\s]+(inc|llc|ltd|limited|pbc|gmbh|\\(?pty\\)?(\\s+ltd)?|cc)\\.?$");
    /** Words that say nothing about which shop it is. */
    private static final Set<String> COMMON = Set.of("receipt", "receipts", "payment", "payments", "invoice", "order", "orders", "online", "store",
        "shop", "team", "billing", "support", "info", "noreply", "reply", "mail", "email", "the", "and", "from", "your", "purchase", "card", "south",
        "africa", "corp", "com", "org", "net", "www", "app", "fnb", "pos", "for", "service", "services", "messaging", "notifications", "accounts",
        "yoco", "paypal", "payfast", "paystack", "stripe", "ozow", "snapscan", "zapper", "gmail", "outlook", "hotmail");

    private final CurrencyManager currencies;
    private final Pattern baseAmount;

    ReceiptMatcher(CurrencyManager currencies) {
        this.currencies = currencies;
        this.baseAmount = amount(CurrencyManager.getSymbol(currencies.getBaseCurrency()), currencies.getBaseCurrency());
    }

    private static Pattern amount(String symbol, String code) {
        return Pattern.compile("(?<![\\p{L}\\d$€£])(?:" + Pattern.quote(symbol) + "|" + code + ")\\s?" + NUMBER + "|(?<![\\d.,])" + NUMBER + "\\s?" + code + "\\b");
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
        Set<Long> amounts = new HashSet<>();
        for (Matcher m = baseAmount.matcher(text); m.find(); ) amounts.add(cents(value(m)));
        Map<String, Set<Double>> foreign = new TreeMap<>();
        for (Map.Entry<String, String> f : FOREIGN.entrySet()) {
            if (f.getKey().equals(currencies.getBaseCurrency())) continue;
            // Marketing is full of dollar prices, so only an amount said to be paid or the total counts.
            Matcher m = Pattern.compile("(?i)\\b(?:total|paid|charged|amount|payment of)\\b[^\\d$€£]{0,25}(?-i:" + amount(f.getValue(), f.getKey()).pattern() + ")").matcher(text);
            while (m.find()) foreign.computeIfAbsent(f.getKey(), k -> new HashSet<>()).add(value(m));
        }
        if (amounts.isEmpty() && foreign.isEmpty()) return null;
        String shop = shopName(email);
        Set<String> names = words(shop + " " + email.from() + " " + email.address().replaceFirst("^.*@", "").replaceFirst("\\.(co|com|org|net)?\\.?\\p{L}+$", ""));
        // A big mailbox has thousands of these, so keep only what a match needs.
        MailReader.Email kept = new MailReader.Email(email.date(), email.from(), email.address(), email.subject(), pdf == null ? email.text() : "", List.of());
        return new Candidate(kept, shop, names, amounts, foreign, pdf);
    }

    /** "Receipt from Blue Door for R20" names the shop better than the payment company that sent it. */
    static String shopName(MailReader.Email email) {
        Matcher m = FROM_SHOP.matcher(email.subject());
        String name = m.find() && !words(m.group(1)).isEmpty() ? m.group(1) : email.from();
        if (name.isBlank()) name = email.address().replaceFirst("^.*@", "");
        String clean = name.trim();
        for (String before = ""; !before.equals(clean); ) {
            before = clean;
            clean = COMPANY.matcher(clean).replaceFirst("").trim();
        }
        return clean.length() > PayeeNames.MAX_LENGTH ? clean.substring(0, PayeeNames.MAX_LENGTH).trim() : clean;
    }

    private static Set<String> words(String text) {
        Set<String> words = new HashSet<>(Arrays.asList(text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")));
        words.removeIf(w -> w.isEmpty() || COMMON.contains(w) || w.matches("\\d+"));
        return words;
    }

    private static double value(Matcher m) {
        String s = (m.group(1) != null ? m.group(1) : m.group(2)).replaceAll("[ \\u00a0\\u202f]", "");
        boolean cents = s.matches(".*[.,]\\d{2}");
        String digits = s.replaceAll("[.,]", "");
        return Double.parseDouble(digits) / (cents ? 100 : 1);
    }

    private static long cents(double amount) { return Math.round(amount * 100); }

    // ------------------------------------------------------------ matching

    private record Pair(Expense payment, Candidate mail, int strength, long gap) {}

    /** At most one receipt per payment and one payment per receipt, the surest first. */
    List<Match> match(Collection<Expense> payments, List<Candidate> mails) {
        List<Pair> pairs = new ArrayList<>();
        Map<String, List<Double>> ratios = new TreeMap<>();
        List<Pair> foreign = new ArrayList<>();
        for (Expense e : payments) {
            boolean nameless = e.getDescription() == null || e.getDescription().isBlank() || UnusualFinder.NAMELESS.matcher(e.getDescription().trim()).matches();
            Set<String> names = nameless ? Set.of() : words(MerchantNames.withoutProcessor(MerchantNames.withoutBankPrefix(e.getDescription().trim())));
            double paid = currencies.toBase(e.getAmount(), e.getCurrency());
            List<Pair> unnamed = new ArrayList<>();
            for (Candidate c : mails) {
                long gap = ChronoUnit.DAYS.between(c.email.date(), e.getDate());
                if (gap < -DAYS_BEFORE || gap > DAYS_AFTER) continue;
                boolean exact = c.amounts.contains(cents(paid));
                if (nameless) {
                    if (exact) unnamed.add(new Pair(e, c, 1, Math.abs(gap)));
                } else if (exact && sameName(names, c.names, 1)) {
                    pairs.add(new Pair(e, c, 3, Math.abs(gap)));
                } else if (sameName(names, c.names, 3)) {
                    c.foreignTotals.forEach((code, totals) -> totals.forEach(t -> { if (t > 0) ratios.computeIfAbsent(code, k -> new ArrayList<>()).add(paid / t); }));
                    if (!c.foreignTotals.isEmpty()) foreign.add(new Pair(e, c, 2, Math.abs(gap)));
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
            .thenComparing(p -> DELIVERY.matcher(p.mail.email.subject()).find()).thenComparingLong(Pair::gap));
        Set<Object> used = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Match> matches = new ArrayList<>();
        for (Pair p : pairs) {
            if (used.contains(p.payment) || used.contains(p.mail)) continue;
            used.add(p.payment);
            used.add(p.mail);
            MailReader.Email m = p.mail.email;
            matches.add(new Match(p.payment, p.mail.shop, m.subject(), m.date(), p.mail.pdf != null ? p.mail.pdf : asText(m), p.mail.pdf != null ? ".pdf" : ".txt"));
        }
        matches.sort(Comparator.comparing((Match m) -> m.payment.getDate()).reversed());
        return matches;
    }

    /** The user's rate, or the usual one between the receipts and what the bank took; 0 when unknown. */
    private double rate(String code, List<Double> ratios) {
        if (currencies.hasRate(code)) return currencies.toBase(1, code);
        if (ratios == null || ratios.size() < RATE_EVIDENCE) return 0;
        List<Double> sorted = ratios.stream().sorted().toList();
        return sorted.get(sorted.size() / 2);
    }

    /** Banks cut names short and run them together ("BLUEDOORCOZA"), so the start of a longer word is enough. */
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
