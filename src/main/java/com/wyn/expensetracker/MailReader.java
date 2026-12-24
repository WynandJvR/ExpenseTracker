package com.wyn.expensetracker;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Reads exported email: a Google Takeout zip, an .mbox file or a single .eml. Nothing is sent anywhere. */
final class MailReader {
    /** An email as far as receipts are concerned. {@code from} is the sender's name, {@code address} their address. */
    record Email(LocalDate date, String from, String address, String subject, String text, List<byte[]> pdfs) {}

    /** Bigger messages are holiday photos, not receipts. */
    private static final int MAX_MESSAGE = 40_000_000;
    private static final int MAX_LINE = 1_000_000;
    private static final int MAX_DEPTH = 8;
    private static final Pattern NOT_RECEIVED = Pattern.compile("\\b(Sent|Drafts?|Spam|Trash|Bin)\\b");

    private MailReader() {}

    static boolean isMail(File f) {
        String name = f.getName().toLowerCase(Locale.ROOT);
        return f.isFile() && (name.endsWith(".zip") || isMailName(name));
    }

    private static boolean isMailName(String name) { return name.endsWith(".mbox") || name.endsWith(".eml"); }

    /** What to read: emails from {@code since} on, with a subject that {@code subject} accepts. */
    record Wanted(LocalDate since, Predicate<String> subject) {}

    /** Passes on the wanted emails that were received, and returns how many emails there were in all. */
    static int read(File file, Wanted wanted, Consumer<Email> each) throws IOException {
        try (InputStream in = new BufferedInputStream(new FileInputStream(file), 1 << 16)) {
            if (!file.getName().toLowerCase(Locale.ROOT).endsWith(".zip")) return readMessages(in, wanted, each);
            int count = 0;
            ZipInputStream zip = new ZipInputStream(in, StandardCharsets.UTF_8);
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                if (isMailName(entry.getName().toLowerCase(Locale.ROOT))) count += readMessages(zip, wanted, each);
            }
            return count;
        }
    }

    /** Messages in an mbox start with a "From " line after an empty one; an .eml is one message without it. */
    private static int readMessages(InputStream in, Wanted wanted, Consumer<Email> each) throws IOException {
        Lines lines = new Lines(in);
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        int count = 0;
        boolean afterBlank = true, any = false;
        while (true) {
            byte[] line = lines.next();
            boolean starts = line != null && afterBlank && startsWithFrom(line);
            if ((starts || line == null) && any) {
                count++;
                Email email = message.size() >= MAX_MESSAGE ? null : parse(message.toString(StandardCharsets.ISO_8859_1), wanted);
                if (email != null) each.accept(email);
                message = new ByteArrayOutputStream();
                any = false;
            }
            if (line == null) return count;
            afterBlank = line.length <= 2 && (line[0] == '\n' || line[0] == '\r');
            if (starts) continue;
            any |= !afterBlank;
            if (message.size() < MAX_MESSAGE) message.write(line, 0, line.length);
        }
    }

    /** Splits a stream into lines, keeping the line ends, so a mailbox of any size can be read a bit at a time. */
    private static final class Lines {
        private final InputStream in;
        private final byte[] buffer = new byte[1 << 16];
        private int at, end;

        Lines(InputStream in) { this.in = in; }

        /** Null at the end. A line that is absurdly long comes in pieces. */
        byte[] next() throws IOException {
            byte[] start = null;
            while (true) {
                if (at == end) {
                    at = 0;
                    end = Math.max(0, in.read(buffer));
                    if (end == 0) return start;
                }
                int stop = at;
                while (stop < end && buffer[stop] != '\n') stop++;
                boolean whole = stop < end;
                byte[] piece = Arrays.copyOfRange(buffer, at, whole ? stop + 1 : stop);
                at = whole ? stop + 1 : end;
                if (start != null) {
                    byte[] joined = Arrays.copyOf(start, start.length + piece.length);
                    System.arraycopy(piece, 0, joined, start.length, piece.length);
                    piece = joined;
                }
                if (whole || piece.length > MAX_LINE) return piece;
                start = piece;
            }
        }
    }

    /** "From 123@xxx Mon Jun 01 …", which ordinary text starting with "From" doesn't look like. */
    private static final Pattern SEPARATOR = Pattern.compile("From (\\S+@\\S+|\\S+ .*\\d\\d:\\d\\d.*\\d{4})[^\\r\\n]*\\R?");

    private static boolean startsWithFrom(byte[] line) {
        return line.length > 5 && line.length < 1000 && line[0] == 'F' && line[1] == 'r' && line[2] == 'o' && line[3] == 'm' && line[4] == ' '
            && SEPARATOR.matcher(new String(line, StandardCharsets.ISO_8859_1)).matches();
    }

    // ------------------------------------------------------------ one message

    /** Null when it isn't wanted or can't be read. {@code raw} holds one byte per character. */
    static Email parse(String raw, Wanted wanted) {
        try {
            Map<String, String> headers = headers(raw);
            LocalDate date = date(headers.get("date"));
            if (date == null || date.isBefore(wanted.since) || NOT_RECEIVED.matcher(headers.getOrDefault("x-gmail-labels", "")).find()) return null;
            String subject = decodeWords(headers.getOrDefault("subject", "")).trim();
            if (!wanted.subject.test(subject)) return null;
            StringBuilder text = new StringBuilder();
            List<byte[]> pdfs = new ArrayList<>();
            readPart(raw, headers, text, pdfs, 0);
            String from = decodeWords(headers.getOrDefault("from", ""));
            Matcher address = Pattern.compile("<?([^<>\\s]+@[^<>\\s]+)>?\\s*$").matcher(from);
            String mail = address.find() ? address.group(1) : "";
            String name = from.replaceFirst("\\s*<[^<>]*>\\s*$", "").replace("\"", "").trim();
            return new Email(date, name, mail, subject,
                text.toString().replaceAll("[\\s\\u00a0\\u200b-\\u200f\\u202f\\ufeff]+", " ").trim(), pdfs);
        } catch (RuntimeException | StackOverflowError e) {
            return null; // one broken email mustn't stop the rest
        }
    }

    private static void readPart(String raw, Map<String, String> headers, StringBuilder text, List<byte[]> pdfs, int depth) {
        String type = headers.getOrDefault("content-type", "text/plain"), kind = type.toLowerCase(Locale.ROOT).trim();
        String body = body(raw);
        if (kind.startsWith("multipart/")) {
            String boundary = parameter(type, "boundary");
            if (boundary == null || depth >= MAX_DEPTH) return;
            String[] parts = ("\n" + body).split("\\r?\\n--" + Pattern.quote(boundary) + "(?:--)?[ \\t]*(?=\\r?\\n|$)");
            for (int i = 1; i < parts.length; i++) {
                String part = parts[i].replaceFirst("^\\r?\\n", "");
                if (!part.isBlank()) readPart(part, headers(part), text, pdfs, depth + 1);
            }
            return;
        }
        String names = (type + headers.getOrDefault("content-disposition", "")).toLowerCase(Locale.ROOT);
        boolean pdf = kind.startsWith("application/pdf") || names.contains(".pdf");
        if (!pdf && !kind.startsWith("text/plain") && !kind.startsWith("text/html")) return;
        byte[] bytes = decode(body, headers.getOrDefault("content-transfer-encoding", "").toLowerCase(Locale.ROOT).trim());
        if (pdf) {
            pdfs.add(bytes);
            return;
        }
        String content = new String(bytes, charset(parameter(type, "charset")));
        text.append(' ').append(kind.startsWith("text/html") ? plain(content) : content);
    }

    private static Map<String, String> headers(String raw) {
        Map<String, String> headers = new HashMap<>();
        String name = null;
        for (int at = 0; at < raw.length(); ) {
            int end = raw.indexOf('\n', at);
            String line = (end < 0 ? raw.substring(at) : raw.substring(at, end)).replace("\r", "");
            at = end < 0 ? raw.length() : end + 1;
            if (line.isEmpty()) break;
            if (Character.isWhitespace(line.charAt(0))) {
                if (name != null) headers.merge(name, line.trim(), (a, b) -> a + " " + b);
                continue;
            }
            int colon = line.indexOf(':');
            name = colon <= 0 ? null : line.substring(0, colon).toLowerCase(Locale.ROOT);
            if (name != null && headers.containsKey(name)) name = null; // the first one counts
            if (name != null) headers.put(name, line.substring(colon + 1).trim());
        }
        return headers;
    }

    private static String body(String raw) {
        if (raw.startsWith("\n") || raw.startsWith("\r\n")) return raw.stripLeading(); // a part without headers
        int lf = raw.indexOf("\n\n"), crlf = raw.indexOf("\r\n\r\n");
        if (lf < 0 && crlf < 0) return "";
        return crlf >= 0 && (lf < 0 || crlf < lf) ? raw.substring(crlf + 4) : raw.substring(lf + 2);
    }

    private static String parameter(String header, String name) {
        Matcher m = Pattern.compile("(?i)[;\\s]" + name + "\\s*=\\s*(?:\"([^\"]*)\"|([^;\\s]+))").matcher(header);
        return !m.find() ? null : m.group(1) != null ? m.group(1) : m.group(2);
    }

    private static Charset charset(String name) {
        try {
            return name == null ? StandardCharsets.UTF_8 : Charset.forName(name);
        } catch (IllegalArgumentException e) {
            return StandardCharsets.UTF_8;
        }
    }

    private static byte[] decode(String body, String encoding) {
        if (encoding.equals("base64")) return Base64.getMimeDecoder().decode(body.replaceAll("[^A-Za-z0-9+/=]", ""));
        return encoding.equals("quoted-printable") ? unquote(body.replaceAll("=[ \\t]*\\r?\\n", "")) : body.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static byte[] unquote(String s) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(s.length());
        for (int i = 0; i < s.length(); i++) {
            int hi = s.charAt(i) == '=' && i + 2 < s.length() ? Character.digit(s.charAt(i + 1), 16) : -1;
            int lo = hi < 0 ? -1 : Character.digit(s.charAt(i + 2), 16);
            if (lo < 0) {
                out.write(s.charAt(i));
            } else {
                out.write(hi * 16 + lo);
                i += 2;
            }
        }
        return out.toByteArray();
    }

    private static final Pattern ENCODED_WORD = Pattern.compile("=\\?([^?*]+)(?:\\*[^?]*)?\\?([BbQq])\\?([^?]*)\\?=");

    /** Names and subjects with accents are sent as "=?UTF-8?Q?Caf=C3=A9?=". */
    static String decodeWords(String header) {
        String joined = header.replaceAll("(\\?=)\\s+(=\\?)", "$1$2");
        return ENCODED_WORD.matcher(joined).replaceAll(m -> {
            byte[] bytes = m.group(2).equalsIgnoreCase("B") ? decode(m.group(3), "base64") : unquote(m.group(3).replace('_', ' '));
            return Matcher.quoteReplacement(new String(bytes, charset(m.group(1))));
        });
    }

    /** The words of an HTML email. */
    private static String plain(String html) {
        String text = html.replaceAll("(?is)<(style|script|head)\\b.*?</\\1\\s*>|<!--.*?-->", " ").replaceAll("<[^>]*>", " ")
            .replaceAll("(?i)&nbsp;|&#160;|&#xa0;", " ").replace("&pound;", "£").replace("&euro;", "€").replace("&quot;", "\"").replace("&apos;", "'");
        return Pattern.compile("&#(\\d{1,6});").matcher(text)
            .replaceAll(m -> Matcher.quoteReplacement(Character.isValidCodePoint(Integer.parseInt(m.group(1))) ? Character.toString(Integer.parseInt(m.group(1))) : " "))
            .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }

    private static final List<DateTimeFormatter> DATES = List.of(
        DateTimeFormatter.ofPattern("d MMM yyyy H:mm[:ss] Z", Locale.ENGLISH), DateTimeFormatter.ofPattern("d MMM yyyy H:mm[:ss] z", Locale.ENGLISH));

    private static LocalDate date(String header) {
        if (header == null) return null;
        String text = header.replaceAll("\\(.*?\\)", " ").replaceFirst("^\\s*\\p{L}+\\s*,", "").replaceAll("\\s+", " ").trim();
        for (DateTimeFormatter format : DATES) {
            try {
                return ZonedDateTime.parse(text, format).withZoneSameInstant(ZoneId.systemDefault()).toLocalDate();
            } catch (DateTimeException e) {
                // try the next one
            }
        }
        return null;
    }
}
