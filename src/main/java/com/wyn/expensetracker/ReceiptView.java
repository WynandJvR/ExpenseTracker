package com.wyn.expensetracker;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ScrollPane;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;

import java.awt.Desktop;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A receipt, inside the app: an email as readable text, a photo or a PDF as it looks. */
final class ReceiptView {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH);
    private static final Pattern IMAGE = Pattern.compile("(?i).*\\.(jpe?g|png|bmp|gif)");
    private static final double WIDTH = 560;
    private static final int MAX_PAGES = 10;

    private ReceiptView() {}

    static void show(SharedState state, Expense payment, File file) throws IOException {
        Stage stage = new Stage();
        stage.initOwner(state.getStage());
        stage.initModality(Modality.WINDOW_MODAL);
        stage.setTitle("Receipt");
        Scene scene = new Scene(build(state, payment, file, stage::close), 660, 760);
        scene.getStylesheets().add(ReceiptView.class.getResource("/styles.css").toExternalForm());
        scene.setOnKeyPressed(e -> { if (e.getCode() == KeyCode.ESCAPE) stage.close(); });
        stage.setScene(scene);
        stage.show();
    }

    /** The window's content, separate from the window so it can also be rendered offscreen. */
    static Parent build(SharedState state, Expense payment, File file, Runnable close) throws IOException {
        String name = file.getName().toLowerCase(Locale.ROOT);
        Email email = name.endsWith(".txt") ? Email.read(Files.readString(file.toPath())) : null;

        VBox who = new VBox(4, Ui.wrapped(state.title(payment), "view-title"),
            Ui.label("Paid " + payment.getDate().format(DAY) + " · " + payment.getCategory(), "view-subtitle"));
        HBox.setHgrow(who, Priority.ALWAYS);
        Region amount = Ui.label(CurrencyManager.fmt(payment.getAmount(), state.getCurrencyManager().resolveExpenseCurrency(payment)), "kpi-value");
        amount.setMinWidth(Region.USE_PREF_SIZE);
        HBox top = new HBox(16, who, amount);
        top.setAlignment(Pos.TOP_LEFT);

        VBox paper = new VBox(8);
        paper.getStyleClass().add("card");
        paper.setAlignment(Pos.TOP_CENTER);
        paper.getChildren().addAll(email != null ? email.lines() : IMAGE.matcher(name).matches() ? List.of(photo(file))
            : name.endsWith(".pdf") ? pages(file) : List.of(Ui.wrapped("This kind of file can only be shown by another program.", "muted-text")));
        ScrollPane scroll = new ScrollPane(paper);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.getStyleClass().add("scroll-pane");
        VBox.setVgrow(scroll, Priority.ALWAYS);

        HBox buttons = new HBox(8, Ui.spacer());
        // An email's text shows nothing more elsewhere; a photo or PDF can be printed or zoomed there.
        if (email == null) buttons.getChildren().add(Ui.button("Open in another program", "ghost-button", () -> openElsewhere(file)));
        Button done = Ui.button("Close", "secondary-button", close);
        done.setCancelButton(true);
        buttons.getChildren().add(done);

        VBox content = new VBox(16, top, scroll, buttons);
        content.setStyle("-fx-padding: 24 26 20 26;");
        content.getStyleClass().addAll("root-pane", "content-view");
        return content;
    }

    /** An emailed receipt as it was saved: who, when and what about, then the text. */
    record Email(String from, String date, String subject, List<String> body) {
        /** Web addresses, tracking codes and lines of dashes say nothing to a person. */
        private static final Pattern NOISE = Pattern.compile("https?://\\S+|\\bwww\\.\\S+|\\[?image:[^\\]\\n]*\\]?|\\S{45,}|[\\u200B-\\u200F\\u034F\\u00AD\\uFEFF]|(?:[-_=*~] ?){4,}|\\bProduct Image\\b");
        private static final Map<String, String> HTML = Map.ofEntries(Map.entry("nbsp", " "), Map.entry("zwnj", ""), Map.entry("shy", ""),
            Map.entry("rsquo", "’"), Map.entry("lsquo", "‘"), Map.entry("rdquo", "”"), Map.entry("ldquo", "“"), Map.entry("ndash", "–"),
            Map.entry("mdash", "—"), Map.entry("hellip", "…"), Map.entry("bull", "•"), Map.entry("quot", "\""), Map.entry("apos", "'"),
            Map.entry("lt", "<"), Map.entry("gt", ">"), Map.entry("euro", "€"), Map.entry("pound", "£"), Map.entry("#39", "'"), Map.entry("amp", "&"));
        private static final Pattern ENTITY = Pattern.compile("&(#?\\w{1,8});");

        static Email read(String text) {
            String[] parts = text.replace("\r\n", "\n").split("\n\n", 2);
            String from = "", date = "", subject = "";
            for (String line : parts[0].split("\n")) {
                if (line.startsWith("From: ")) from = line.substring(6).trim();
                else if (line.startsWith("Date: ")) date = day(line.substring(6).trim());
                else if (line.startsWith("Subject: ")) subject = line.substring(9).trim();
            }
            // It was cut into lines wherever one got long, so let the window decide instead.
            String body = NOISE.matcher(parts.length < 2 ? "" : ENTITY.matcher(parts[1])
                .replaceAll(m -> Matcher.quoteReplacement(HTML.getOrDefault(m.group(1), m.group())))).replaceAll(" ").replaceAll("\\s+", " ").trim();
            return new Email(from, date, subject, paragraphs(body));
        }

        private static String day(String date) {
            try {
                return LocalDate.parse(date).format(DAY);
            } catch (DateTimeParseException e) {
                return date;
            }
        }

        private static final Pattern AMOUNT = Pattern.compile("(?<![\\w.,])(-?(R|ZAR|\\$|€|£|USD|EUR|GBP) ?\\d[\\d ,]*([.,]\\d{2})?|\\d[\\d ,]*[.,]\\d{2}( ?(ZAR|USD|EUR|GBP))?)(?![\\w])");

        /** The email's own layout is gone, so a line ends after each amount, as on a till slip, or after a sentence. */
        private static List<String> paragraphs(String body) {
            List<String> lines = new ArrayList<>();
            int from = 0;
            var m = AMOUNT.matcher(body);
            while (m.find()) {
                addSentences(lines, body.substring(from, m.start()), m.group().trim());
                from = m.end();
            }
            addSentences(lines, body.substring(from), "");
            return lines;
        }

        private static void addSentences(List<String> lines, String text, String amount) {
            String[] sentences = text.trim().split("(?<=[.!?])\\s+(?=\\p{Lu})");
            for (int i = 0; i < sentences.length; i++) {
                boolean last = i == sentences.length - 1;
                String line = sentences[i].trim();
                String before = lines.isEmpty() ? "" : lines.get(lines.size() - 1);
                if (last && !amount.isEmpty() && line.matches("\\d{1,2}") && before.contains("\t")) {
                    // A table's "price, how many, total" for the item above.
                    lines.set(lines.size() - 1, before.substring(0, before.indexOf('\t')) + (line.equals("1") ? "" : " × " + line) + "\t" + amount);
                } else if (last && !amount.isEmpty()) lines.add(line + "\t" + amount);
                else if (!line.isEmpty()) lines.add(line);
            }
        }

        List<Node> lines() {
            List<Node> nodes = new ArrayList<>();
            nodes.add(Ui.wrapped(subject.isEmpty() ? "Emailed receipt" : subject, "card-title"));
            nodes.add(Ui.wrapped(from + (date.isEmpty() ? "" : " · " + date), "faint-text"));
            for (String line : body) {
                int tab = line.indexOf('\t');
                Region text = Ui.wrapped(tab < 0 ? line : line.substring(0, tab), tab < 0 ? "muted-text" : "list-row-text");
                text.setMaxWidth(Double.MAX_VALUE);
                if (tab < 0) {
                    nodes.add(text);
                    continue;
                }
                HBox.setHgrow(text, Priority.ALWAYS);
                Region amount = Ui.label(line.substring(tab + 1), "list-row-amount");
                amount.setMinWidth(Region.USE_PREF_SIZE);
                HBox row = new HBox(16, text, amount);
                row.setAlignment(Pos.BOTTOM_LEFT);
                nodes.add(row);
            }
            for (Node n : nodes) if (n instanceof Region r) r.setMaxWidth(Double.MAX_VALUE);
            return nodes;
        }
    }

    private static Node photo(File file) throws IOException {
        Image image = new Image(file.toURI().toString());
        if (image.isError()) throw new IOException("this picture can't be read");
        return fitted(image);
    }

    private static List<Node> pages(File file) throws IOException {
        List<Node> pages = new ArrayList<>();
        try (PDDocument pdf = PDDocument.load(file)) {
            PDFRenderer renderer = new PDFRenderer(pdf);
            for (int i = 0; i < Math.min(MAX_PAGES, pdf.getNumberOfPages()); i++) {
                BufferedImage page = renderer.renderImageWithDPI(i, 144);
                int w = page.getWidth(), h = page.getHeight();
                WritableImage image = new WritableImage(w, h);
                image.getPixelWriter().setPixels(0, 0, w, h, PixelFormat.getIntArgbInstance(), page.getRGB(0, 0, w, h, null, 0, w), 0, w);
                pages.add(fitted(image));
            }
            if (pdf.getNumberOfPages() > MAX_PAGES) pages.add(Ui.label("The first " + MAX_PAGES + " of " + pdf.getNumberOfPages() + " pages", "faint-text"));
        }
        return pages;
    }

    private static ImageView fitted(Image image) {
        ImageView view = new ImageView(image);
        view.setPreserveRatio(true);
        view.setSmooth(true);
        view.setFitWidth(Math.min(WIDTH, image.getWidth()));
        return view;
    }

    private static void openElsewhere(File file) {
        // Off the JavaFX thread: on some systems the two wait for each other.
        Thread opening = new Thread(() -> {
            try {
                Desktop.getDesktop().open(file);
            } catch (IOException | RuntimeException e) {
                javafx.application.Platform.runLater(() -> Toast.show("No program could open it"));
            }
        }, "open-receipt");
        opening.setDaemon(true);
        opening.start();
    }
}
