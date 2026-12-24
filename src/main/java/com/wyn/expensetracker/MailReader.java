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
import java.time.LocalDateTime;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/** Reads exported email: a Google Takeout zip, an .mbox file or a single .eml. Nothing is sent anywhere. */
final class MailReader {
    /** An email as far as receipts are concerned. {@code from} is the sender's name, {@code address} their address. */
    record Email(LocalDate date, String from, String address, String subject, String text, List<byte[]> pdfs) {}

    /** Bigger messages are holiday photos, not receipts. */
    private static final int MAX_MESSAGE = 12_000_000;
    /** No real header is longer, and a broken one mustn't keep the reader busy. */
    private static final int MAX_HEADER = 4_000;
    private static final int MAX_LINE = 1_000_000;
    private static final int MAX_DEPTH = 8;
    /** Gmail's own labels for mail that was sent or thrown away, in English and Afrikaans. */
    private static final Set<String> NOT_RECEIVED = Set.of("sent", "draft", "drafts", "spam", "trash", "bin", "gestuur", "konsepte", "gemorspos", "asblik");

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
        String name = file.getName().toLowerCase(Locale.ROOT);
        if (!name.endsWith(".zip")) {
            try (InputStream in = new FileInputStream(file)) {
                return readMessages(in, name, wanted, each);
            }
        }
        int count = 0;
        try (ZipFile zip = new ZipFile(file, StandardCharsets.ISO_8859_1)) {
            for (ZipEntry entry : Collections.list(zip.entries())) {
                String inner = entry.getName().toLowerCase(Locale.ROOT);
                if (!isMailName(inner)) continue;
                try (InputStream in = zip.getInputStream(entry)) {
                    count += readMessages(in, inner, wanted, each);
                }
            }
        } catch (ZipException e) {
            throw new IOException("the download isn't complete or is damaged. Download it again.", e);
        }
        return count;
    }

    /** Messages in an mbox start with a "From " line after an empty one; an .eml is one message without it. */
    private static int readMessages(InputStream in, String name, Wanted wanted, Consumer<Email> each) throws IOException {
        Lines lines = new Lines(new BufferedInputStream(in, 1 << 16));
        boolean mailbox = !name.endsWith(".eml");
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        int count = 0;
        boolean afterBlank = true, any = false;
        while (true) {
            byte[] line = lines.next();
            boolean starts = line != null && mailbox && startsWithFrom(line, afterBlank);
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
    private static final Pattern SEPARATOR = Pattern.compile("From (\\S+@\\S+\\s*|\\S+ .*\\d\\d:\\d\\d.*\\d{4}.*)\\R?");
    /** Unmistakable even when the empty line before it is missing. */
    private static final Pattern FULL_SEPARATOR = Pattern.compile("From \\S+@\\S+ (Mon|Tue|Wed|Thu|Fri|Sat|Sun) \\p{L}{3} .*\\d\\d:\\d\\d.*\\d{4}.*\\R?");

    private static boolean startsWithFrom(byte[] line, boolean afterBlank) {
        return line.length > 5 && line.length < 1000 && line[0] == 'F' && line[1] == 'r' && line[2] == 'o' && line[3] == 'm' && line[4] == ' '
            && (afterBlank ? SEPARATOR : FULL_SEPARATOR).matcher(new String(line, StandardCharsets.ISO_8859_1)).matches();
    }

    // ------------------------------------------------------------ one message

    /** Null when it isn't wanted or can't be read. {@code raw} holds one byte per character. */
    static Email parse(String raw, Wanted wanted) {
        try {
            Map<String, String> headers = headers(raw);
            LocalDate date = date(headers.get("date"));
            if (date == null || date.isBefore(wanted.since) || !received(headers.getOrDefault("x-gmail-labels", ""))) return null;
            String subject = decodeWords(headers.getOrDefault("subject", "")).trim();
            if (!wanted.subject.test(subject)) return null;
            StringBuilder text = new StringBuilder();
            List<byte[]> pdfs = new ArrayList<>();
            readPart(raw, headers, text, pdfs, 0);
            // "Blue Door <orders@bluedoor.co.za>", or just the address.
            String from = decodeWords(headers.getOrDefault("from", "")).trim();
            int open = from.lastIndexOf('<');
            String mail = from.substring(open < 0 ? from.lastIndexOf(' ') + 1 : open + 1).replace(">", "").trim();
            if (mail.indexOf('@') < 0) mail = "";
            String name = (open < 0 ? from : from.substring(0, open)).replace("\"", "").trim();
            return new Email(date, name, mail, subject,
                text.toString().replaceAll("[\\s\\u00a0\\u200b-\\u200f\\u202f\\ufeff]+", " ").trim(), pdfs);
        } catch (RuntimeException | StackOverflowError e) {
            return null; // one broken email mustn't stop the rest
        }
    }

    private static boolean received(String labels) {
        for (String label : decodeWords(labels).split(",")) if (NOT_RECEIVED.contains(label.replace("\"", "").trim().toLowerCase(Locale.ROOT))) return false;
        return true;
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
                if (name != null) headers.merge(name, line.trim(), (a, b) -> a.length() + b.length() > MAX_HEADER ? a : a + " " + b);
                continue;
            }
            int colon = line.indexOf(':');
            name = colon <= 0 ? null : line.substring(0, colon).toLowerCase(Locale.ROOT);
            if (name != null && headers.containsKey(name)) name = null; // the first one counts
            if (name != null) headers.put(name, line.substring(colon + 1, Math.min(line.length(), colon + 1 + MAX_HEADER)).trim());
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
        String joined = accented(header).replaceAll("(\\?=)\\s+(=\\?)", "$1$2");
        return ENCODED_WORD.matcher(joined).replaceAll(m -> {
            byte[] bytes = m.group(2).equalsIgnoreCase("B") ? decode(m.group(3), "base64") : unquote(m.group(3).replace('_', ' '));
            return Matcher.quoteReplacement(new String(bytes, charset(m.group(1))));
        });
    }

    /** Some senders put accents in a header as they are, in UTF-8. */
    private static String accented(String header) {
        if (header.chars().allMatch(c -> c < 0x80)) return header;
        String text = new String(header.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
        return text.indexOf('\ufffd') < 0 ? text : header;
    }

    /** The words of an HTML email. */
    private static String plain(String html) {
        String text = withoutTags(html)
            .replaceAll("(?i)&nbsp;|&#160;|&#xa0;", " ").replace("&pound;", "£").replace("&euro;", "€").replace("&quot;", "\"").replace("&apos;", "'");
        return Pattern.compile("&#(\\d{1,6});").matcher(text)
            .replaceAll(m -> Matcher.quoteReplacement(Character.isValidCodePoint(Integer.parseInt(m.group(1))) ? Character.toString(Integer.parseInt(m.group(1))) : " "))
            .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }

    private static final Pattern HIDDEN_START = Pattern.compile("(?i)<(style|script|head)\\b");

    /** One pass from start to end, so that broken HTML can't take long. */
    private static String withoutTags(String html) {
        StringBuilder text = new StringBuilder(html.length() / 2);
        Set<String> neverClosed = new java.util.HashSet<>();
        Matcher hidden = HIDDEN_START.matcher(html);
        for (int at = 0; at < html.length(); ) {
            int open = html.indexOf('<', at);
            text.append(html, at, open < 0 ? html.length() : open).append(' ');
            if (open < 0) break;
            hidden.region(open, html.length());
            String close = html.startsWith("<!--", open) ? "-->" : hidden.lookingAt() ? "</" + hidden.group(1).toLowerCase(Locale.ROOT) : ">";
            int end = neverClosed.contains(close) ? -1 : close.startsWith("</") ? indexIgnoringCase(html, close, open) : html.indexOf(close, open);
            if (end < 0) {
                neverClosed.add(close);
                end = close.equals(">") ? -1 : html.indexOf('>', open);
                if (end < 0) break;
                at = end + 1;
            } else {
                at = close.startsWith("</") ? end : end + close.length();
            }
        }
        return text.toString();
    }

    private static int indexIgnoringCase(String text, String wanted, int from) {
        for (int i = text.indexOf("</", from); i >= 0; i = text.indexOf("</", i + 2)) if (text.regionMatches(true, i, wanted, 0, wanted.length())) return i;
        return -1;
    }

    private static final Pattern DATE = Pattern.compile("(?<!\\d)(\\d{1,2})[ -]+(\\p{L}{3})\\p{L}*[. -]+(\\d{4}|\\d{2})(?!\\d)(?:\\s+(\\d{1,2}):(\\d{2}))?(?:.*?([+-]\\d{2}):?(\\d{2})(?!\\d))?");
    private static final List<String> MONTHS = List.of("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec");

    /** "Tue, 2 Jun 2026 23:30:00 +0200", and the ways old and careless programs write it. Null when it isn't a date. */
    private static LocalDate date(String header) {
        Matcher m = DATE.matcher(header == null ? "" : header.substring(0, Math.min(header.length(), 200)));
        if (!m.find()) return null;
        int month = MONTHS.indexOf(m.group(2).toLowerCase(Locale.ROOT)) + 1, year = Integer.parseInt(m.group(3));
        try {
            LocalDate day = LocalDate.of(year < 100 ? 2000 + year : year, month, Integer.parseInt(m.group(1)));
            if (m.group(4) == null) return day;
            LocalDateTime sent = day.atTime(Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5)));
            ZoneId zone = m.group(6) != null ? ZoneOffset.of(m.group(6) + ":" + m.group(7)) : header.matches(".*\\b(GMT|UTC?|Z)\\b.*") ? ZoneOffset.UTC : ZoneId.systemDefault();
            return sent.atZone(zone).withZoneSameInstant(ZoneId.systemDefault()).toLocalDate();
        } catch (DateTimeException e) {
            return null;
        }
    }
}
