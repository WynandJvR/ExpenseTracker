package com.wyn.expensetracker;

/** Reads bank descriptions: strips references and dates, and tells whether two name the same merchant. */
final class MerchantNames {

    private MerchantNames() {}

    /**
     * True when two bank descriptions name the same merchant/service: equal once reference
     * numbers and dates are stripped, one contains the other, a long shared prefix, or known
     * aliases ("CLAUDE.AI" / "ANTHROPIC").
     */
    static boolean sameMerchant(String a, String b) {
        return sameMerchantKey(normalizeDescription(a), normalizeDescription(b));
    }

    /** {@link #sameMerchant} for descriptions already passed through {@link #normalizeDescription}. */
    static boolean sameMerchantKey(String x, String y) {
        if (x.isEmpty() || y.isEmpty()) return false;
        if (x.equals(y)) return true;
        // "payment to john" / "payment to mom" differ only in the person: never fuzzy-match those.
        if (PERSON_PAYMENT.matcher(x).find() || PERSON_PAYMENT.matcher(y).find()) return false;
        String shorter = x.length() <= y.length() ? x : y, longer = shorter == x ? y : x;
        // Whole words only, so "fee" isn't found in "coffee bean".
        if (shorter.length() >= 4 && (" " + longer + " ").contains(" " + shorter + " ")) return true;
        if (shorter.length() >= 4 && commonPrefixLength(x, y) >= shorter.length() * 0.6) return true;
        return areBrandAliases(x, y);
    }

    private static final java.util.Set<String> BANK_WORDS =
        java.util.Set.of("payment", "transfer", "debit", "credit", "order", "internet", "purchase", "from", "account");

    /** Whether two descriptions have a word of four or more letters in common. Weak on its own: use it to back up an amount. */
    static boolean shareWord(String a, String b) {
        java.util.Set<String> words = new java.util.HashSet<>(java.util.Arrays.asList(normalizeDescription(a).split("[^\\p{L}]+")));
        for (String w : normalizeDescription(b).split("[^\\p{L}]+")) if (w.length() >= 4 && !BANK_WORDS.contains(w) && words.contains(w)) return true;
        return false;
    }

    private static final java.util.regex.Pattern PERSON_PAYMENT =
        java.util.regex.Pattern.compile("\\b(payment|pmt|transfer|paid|send|sent)\\s+(to|from)\\b|^(fnb ob pmt|payshap)\\b");

    /** Check if two descriptions refer to the same brand/service via known aliases. */
    static boolean areBrandAliases(String a, String b) {
        String[][] aliases = {
            {"claude", "anthropic"},
            {"chatgpt", "openai"},
            {"google one", "google storage"},
            {"ms", "microsoft"},
            {"netflix", "netflix.com"},
            {"spotify", "spotify ab"},
            {"amazon prime", "amzn prime", "amazon.com"},
            {"apple.com", "apple icloud", "apple one"},
        };
        for (String[] group : aliases) {
            boolean aMatch = false, bMatch = false;
            for (String alias : group) {
                // Whole words only: "ms" must not match "TOMS MEGASTORE".
                if (containsWord(a, alias)) aMatch = true;
                if (containsWord(b, alias)) bMatch = true;
            }
            if (aMatch && bMatch) return true;
        }
        return false;
    }

    private static boolean containsWord(String text, String word) {
        for (int i = text.indexOf(word); i >= 0; i = text.indexOf(word, i + 1)) {
            boolean startOk = i == 0 || !Character.isLetterOrDigit(text.charAt(i - 1));
            int end = i + word.length();
            boolean endOk = end == text.length() || !Character.isLetterOrDigit(text.charAt(end));
            if (startOk && endOk) return true;
        }
        return false;
    }

    private static int commonPrefixLength(String a, String b) {
        int len = Math.min(a.length(), b.length());
        for (int i = 0; i < len; i++) {
            if (a.charAt(i) != b.charAt(i)) return i;
        }
        return len;
    }

    private static final String DEBIT_ORDER = "magtape( debit)?+|naedo|aeedo|eft debit|direct debit|((external|internal) )?debit order"
        + "|stop order|debicheck|service agreement|scheduled payment(?! to\\b)";

    /** How the bank says it was paid. Left in, "MAGTAPE DEBIT GYM" and "MAGTAPE DEBIT NETFLIX" look alike. */
    private static final java.util.regex.Pattern BANK_PREFIX = java.util.regex.Pattern.compile(
        "^((refund )?((pos|fuel|online|contactless|international|recurring|((debit|credit|chq|cheque|recurring) )?card) )?purchase"
        + "|card payment|digital payment(?! to\\b)|magtape credit|rtc credit|" + DEBIT_ORDER + ")[\\s:*\\-]+(?=.*\\p{L}{2})",
        java.util.regex.Pattern.CASE_INSENSITIVE);

    private static final java.util.regex.Pattern IS_DEBIT_ORDER = java.util.regex.Pattern.compile(
        "^(" + DEBIT_ORDER + ")\\b|\\bdebit order\\b", java.util.regex.Pattern.CASE_INSENSITIVE);

    /** "RENT AUG" and "RENT SEP 2026" are the same payment. Not right after "to": June and April are people too. */
    private static final java.util.regex.Pattern MONTH = java.util.regex.Pattern.compile(
        "(?<!\\b(to|from))\\s+(jan(uary)?|feb(ruary)?|mar(ch)?|apr(il)?|may|june?|july?|aug(ust)?|sept?(ember)?|oct(ober)?|nov(ember)?|dec(ember)?"
        + "|mrt|maart|mei|junie|julie|okt(ober)?|des(ember)?)(\\s*'?\\d{2,4})?$");

    /** Payment companies that put their own name before the shop's: "YOCO *BLUE DOOR" is the shop Blue Door. */
    private static final java.util.regex.Pattern PROCESSOR = java.util.regex.Pattern.compile(
        "^(yoco|paypal|payfast|paystack|ik|izettle|zettle|sumup|sq|dlocal|dlo|dl|epc|snapscan|zapper|peach|ozow) ?\\* ?(?=.*\\p{L}{2})",
        java.util.regex.Pattern.CASE_INSENSITIVE);

    static String withoutProcessor(String description) { return PROCESSOR.matcher(description).replaceFirst(""); }

    /** The description without the bank's own words in front, which may be stacked ("DEBICHECK DEBIT ORDER X"). */
    static String withoutBankPrefix(String description) {
        String rest = description;
        for (String before = ""; !before.equals(rest); ) {
            before = rest;
            rest = BANK_PREFIX.matcher(rest).replaceFirst("");
        }
        return rest;
    }

    /** More of the bank's own words, which say how money moved rather than who it went to. */
    private static final java.util.regex.Pattern CHANNEL = java.util.regex.Pattern.compile(
        "^(fnb app (rtc )?(payment|pmt) (to|from)|payshap (credit|account off-us|payment to)|fnb ob pmt|internet pmt to|payment to|fnb app(?= transfer (to|from)\\b))\\s+(?=.*\\p{L}{2})",
        java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.util.regex.Pattern CARD_NUMBER = java.util.regex.Pattern.compile("\\s*\\d{4,6}\\*+\\d{4}.*$");
    /** Anything after a star or an address with a digit in it: "GAMES.EU*7K2P". */
    private static final java.util.regex.Pattern STUCK_CODE = java.util.regex.Pattern.compile("(?<=\\S{3})\\*(?=\\S*\\d)\\S{3,}$");
    private static final java.util.regex.Pattern REFERENCE = java.util.regex.Pattern.compile(
        "#?[\\d,]{4,}|[a-z]{1,4}-?\\d{3,}|\\d{1,2}/\\d{1,2}(/\\d{2,4})?|(?=.{5,}).*([a-z]\\d+[a-z]|\\d[a-z]+\\d).*", java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.util.Map<String, String> READABLE = new java.util.concurrent.ConcurrentHashMap<>();

    /** Who it was, without the bank's own words, card numbers and references: "MAGTAPE DEBIT GYMCO 0412345678 AB123456" is "GYMCO". */
    static String readable(String description) {
        if (description == null) return "";
        if (READABLE.size() >= MAX_REMEMBERED) READABLE.clear();
        return READABLE.computeIfAbsent(description, d -> {
            String clean = CARD_NUMBER.matcher(d.trim()).replaceFirst("");
            clean = withoutProcessor(CHANNEL.matcher(withoutBankPrefix(clean)).replaceFirst("")).replaceFirst("^\\d+\\.\\d{2}\\s+(?=\\p{L})", "");
            clean = STUCK_CODE.matcher(clean).replaceFirst("");
            for (int space; (space = clean.lastIndexOf(' ')) > 0 && REFERENCE.matcher(clean.substring(space + 1)).matches(); ) clean = clean.substring(0, space).trim();
            return clean.replaceAll("[^\\p{L}]", "").length() >= 2 && !isOnlyBankWords(clean) ? clean : d.trim();
        });
    }

    private static final java.util.Set<String> JOINING = java.util.Set.of("to", "of", "on", "at", "in", "and", "the", "for", "from", "de", "van", "der", "den");
    private static final java.util.Set<String> ABBREVIATIONS = java.util.Set.of("atm", "usa", "uif", "vat", "sa", "za", "eft", "ai", "uk", "eu");

    /** "GREENLEAF MARKET ON LONG" is easier to read as "Greenleaf Market on Long". Text the bank wrote normally stays as it is. */
    static String withoutCapitals(String name) {
        if (name.chars().anyMatch(Character::isLowerCase)) return name;
        StringBuilder out = new StringBuilder();
        for (String word : name.split("(?<=[\\s/&(\\-])")) {
            String letters = word.replaceAll("[^\\p{L}]", "").toLowerCase(java.util.Locale.ROOT);
            // KFC, MTN and AB12 are read letter by letter.
            boolean code = word.chars().anyMatch(Character::isDigit) || ABBREVIATIONS.contains(letters)
                || letters.length() <= 3 && !letters.matches(".*[aeiouy].*") && !letters.matches("dr|mr|mrs|st");
            if (code) out.append(word);
            else if (out.length() > 0 && JOINING.contains(letters)) out.append(word.toLowerCase(java.util.Locale.ROOT));
            else {
                String lower = word.toLowerCase(java.util.Locale.ROOT);
                int first = 0;
                while (first < lower.length() && !Character.isLetter(lower.charAt(first))) first++;
                out.append(first == lower.length() ? lower : lower.substring(0, first) + Character.toUpperCase(lower.charAt(first)) + lower.substring(first + 1));
            }
        }
        return out.toString();
    }

    /** Whether the bank put its own words in front, so this isn't something the user typed. */
    static boolean isBankText(String description) {
        String d = description.trim();
        return !withoutBankPrefix(d).equals(d) || CHANNEL.matcher(d).find();
    }

    /**
     * Whether two descriptions name the same payee and differ only in the reference or the month
     * ("RENT AB1234", "RENT"). False when there is no name, only an account number.
     */
    static boolean differOnlyInReference(String a, String b) {
        String x = nameOnly(a);
        return x.length() >= 3 && !isOnlyBankWords(x) && x.equals(nameOnly(b)) && isDebitOrder(a) == isDebitOrder(b);
    }

    private static String nameOnly(String description) {
        String name = description;
        for (String before = ""; !before.equals(name); ) {
            before = name;
            name = MONTH.matcher(readable(name).toLowerCase()).replaceFirst("").trim();
        }
        return name;
    }

    private static final java.util.Set<String> SMALL_WORDS = java.util.Set.of("to", "of", "pmt", "app", "fnb", "ob", "rtc", "magtape", "eft", "pos", "stop");

    /** "MAGTAPE DEBIT 0012345678" says how it was paid and to which number, but not to whom. */
    static boolean isOnlyBankWords(String description) {
        for (String w : description.toLowerCase().split("[^\\p{L}]+")) if (!w.isEmpty() && !BANK_WORDS.contains(w) && !SMALL_WORDS.contains(w)) return false;
        return true;
    }

    /**
     * Stricter than {@link #sameMerchant}: also the same way of paying, so the phone contract's debit
     * order isn't taken for airtime or a handset bought at the same company.
     */
    static boolean samePayment(String a, String b) {
        String x = paymentKey(a), y = paymentKey(b);
        if (isDebitOrder(a) == isDebitOrder(b)) return sameMerchantKey(x, y);
        return !hasPurchasePrefix(a) && !hasPurchasePrefix(b) && x.equals(y);
    }

    static boolean isDebitOrder(String description) { return description != null && IS_DEBIT_ORDER.matcher(description.trim()).find(); }

    private static boolean hasPurchasePrefix(String description) {
        return !isDebitOrder(description) && !withoutBankPrefix(description.trim()).equals(description.trim());
    }

    private static String paymentKey(String description) {
        String key = withoutBankPrefix(description.toLowerCase().trim()).replaceAll("\\bdebit order\\b", " ")
            .replaceAll("\\d{4,}", " ").replaceAll("[^\\p{L}\\d]+", " ").trim();
        return MONTH.matcher(key).replaceFirst("");
    }

    /** Years of statements repeat the same descriptions, and every check reads them all. */
    private static final java.util.Map<String, String> NORMALIZED = new java.util.concurrent.ConcurrentHashMap<>();
    private static final int MAX_REMEMBERED = 20_000;

    static String normalizeDescription(String description) {
        if (description == null || description.isBlank()) return "";
        String known = NORMALIZED.get(description);
        if (known != null) return known;
        if (NORMALIZED.size() >= MAX_REMEMBERED) NORMALIZED.clear();
        String normalized = normalize(description);
        NORMALIZED.put(description, normalized);
        return normalized;
    }

    private static String normalize(String description) {
        // Without a name the number is all that tells one payee from another.
        if (isOnlyBankWords(description)) return description.toLowerCase().replaceAll("\\s+", " ").trim();
        String normalized = withoutProcessor(withoutBankPrefix(description.toLowerCase().trim()));
        // Remove a reference stuck to letters ("INV1234", "OR100200")
        normalized = normalized.replaceAll("(?<=\\p{L}.{0,60})\\s+[a-z]{1,4}-?\\d{3,}$", "");
        // Remove trailing reference numbers (common in bank statements)
        normalized = normalized.replaceAll("\\s*#\\d+$", "");
        normalized = normalized.replaceAll("\\s*ref\\s*:?\\s*\\d+$", "");
        // Remove trailing dates in common formats
        normalized = normalized.replaceAll("\\s*\\d{2}/\\d{2}/\\d{2,4}$", "");
        // Remove embedded dates (e.g., "CLAUDE 03/26" or "NETFLIX 2026-03-01")
        normalized = normalized.replaceAll("\\s*\\d{2,4}[/-]\\d{2}[/-]\\d{2,4}", "");
        normalized = normalized.replaceAll("\\s*\\d{2}/\\d{2}", "");
        // Normalize separators: asterisks, dashes, underscores → spaces
        normalized = normalized.replaceAll("[*_\\-/]+", " ");
        // Remove common transaction noise
        normalized = normalized.replaceAll("\\s*(payment|debit order|recurring|subscription|sub|subscript)\\s*$", "");
        // Remove trailing digits (transaction IDs)
        normalized = normalized.replaceAll("\\s+\\d{4,}$", "");
        // Remove multiple spaces and trim
        normalized = normalized.replaceAll("\\s+", " ").trim();
        normalized = MONTH.matcher(normalized).replaceFirst("");
        return normalized;
    }
}
