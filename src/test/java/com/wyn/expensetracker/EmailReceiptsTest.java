package com.wyn.expensetracker;

import javafx.collections.FXCollections;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/** Exported email is read correctly, and a receipt only goes to a payment it really belongs to. */
class EmailReceiptsTest {
    @TempDir Path folder;
    private final ExpenseManager manager = new ExpenseManager();
    private final CurrencyManager currencies = new CurrencyManager();
    private SharedState state;
    private TransactionActions actions;

    @BeforeEach
    void open() {
        currencies.setBaseCurrency("ZAR");
        state = new SharedState(manager, new FileStorage(folder.toString()),
            FXCollections.observableArrayList("Food", "Uncategorized"), new HashMap<>(), null, null);
        actions = new TransactionActions(state);
    }

    private static Expense paid(double amount, String date, String description) {
        Expense e = new Expense(amount, "Uncategorized", LocalDate.parse(date), description);
        e.setImportId("imp");
        return e;
    }

    private static String mail(String date, String from, String subject, String body) {
        return "From 123@xxx Mon Jun 01 10:00:00 +0000 2026\r\nX-Gmail-Labels: Inbox\r\nFrom: " + from + "\r\nSubject: " + subject
            + "\r\nDate: Mon, " + date + " 10:00:00 +0200\r\nContent-Type: text/plain; charset=utf-8\r\n\r\n" + body + "\r\n\r\n";
    }

    private List<MailReader.Email> read(String mbox) throws IOException {
        Path file = folder.resolve("mail.mbox");
        Files.writeString(file, mbox, StandardCharsets.UTF_8);
        return read(file.toFile());
    }

    private static List<MailReader.Email> read(File file) throws IOException {
        List<MailReader.Email> emails = new ArrayList<>();
        MailReader.read(file, new MailReader.Wanted(LocalDate.of(2026, 1, 1), s -> true), emails::add);
        return emails;
    }

    private List<ReceiptMatcher.Match> match(String mbox, Expense... payments) throws IOException {
        ReceiptMatcher matcher = new ReceiptMatcher(currencies);
        return matcher.match(List.of(payments), read(mbox).stream()
            .map(e -> matcher.candidate(e, pdf -> new String(pdf, StandardCharsets.UTF_8))).filter(Objects::nonNull).toList());
    }

    // ------------------------------------------------------------ reading

    @Test
    void readsNestedPartsAccentsAndAttachments() throws IOException {
        String raw = "From 1@xxx\nFrom: =?UTF-8?Q?Caf=C3=A9_Blue?= <hello@bluecafe.co.za>\nSubject: =?UTF-8?B?WW91ciByZWNlaXB0?=\n =?UTF-8?Q?_no_7?=\n"
            + "Date: Tue, 2 Jun 2026 23:30:00 +0200 (SAST)\nContent-Type: multipart/mixed;\n boundary=\"out\"\n\n--out\nContent-Type: multipart/alternative; boundary=in\n\n"
            + "--in\nContent-Type: text/html; charset=\"UTF-8\"\nContent-Transfer-Encoding: quoted-printable\n\n<style>p{x:R999}</style><p>Total:&nbsp;<b>R1=\n 250,50</b> caf=C3=A9 &amp; bar</p>\n--in--\n"
            + "--out\nContent-Type: application/pdf; name=\"a.pdf\"\nContent-Transfer-Encoding: base64\n\n"
            + Base64.getMimeEncoder().encodeToString("PDF WORDS".getBytes(StandardCharsets.UTF_8)) + "\n--out--\n\nFrom 2@xxx\nFrom: b@b.co\nSubject: Two\nDate: 3 Jun 2026 08:00 GMT\n\nFrom here on it is text.\n";
        List<MailReader.Email> emails = read(raw);
        assertEquals(2, emails.size());
        MailReader.Email first = emails.get(0);
        assertEquals("Café Blue", first.from());
        assertEquals("hello@bluecafe.co.za", first.address());
        assertEquals("Your receipt no 7", first.subject());
        assertEquals("Total: R1 250,50 café & bar", first.text());
        assertEquals("PDF WORDS", new String(first.pdfs().get(0), StandardCharsets.UTF_8));
        assertEquals("From here on it is text.", emails.get(1).text());
    }

    @Test
    void readsATakeoutZipAndLeavesOutSpamAndSentMail() throws IOException {
        File zip = folder.resolve("takeout.zip").toFile();
        String ok = mail("1 Jun 2026", "Shop <a@shop.co>", "Hello", "Hi");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip.toPath()))) {
            out.putNextEntry(new ZipEntry("Takeout/Mail/settings.json"));
            out.write("{}".getBytes(StandardCharsets.UTF_8));
            out.putNextEntry(new ZipEntry("Takeout/Mail/All mail.mbox"));
            out.write((ok + ok.replace("Inbox", "Spam") + ok.replace("Inbox", "Sent,Opened") + ok.replace("Jun 2026", "Jun 2020") + ok).getBytes(StandardCharsets.UTF_8));
        }
        assertTrue(MailReader.isMail(zip));
        List<MailReader.Email> emails = new ArrayList<>();
        assertEquals(5, MailReader.read(zip, new MailReader.Wanted(LocalDate.of(2026, 1, 1), s -> true), emails::add));
        assertEquals(2, emails.size());
    }

    @Test
    void aBrokenEmailDoesNotStopTheRest() throws IOException {
        String broken = "From 1@xxx\r\nFrom: x\r\nDate: nonsense\r\nContent-Type: multipart/mixed\r\n\r\n--\r\n\r\n";
        assertEquals(1, read(broken + mail("1 Jun 2026", "Shop <a@shop.co>", "Hello", "Hi")).size());
    }

    @Test
    void oddEmailsAreReadQuicklyAndCorrectly() {
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(5), () -> {
            for (String bad : List.of("<", "<!--", "<style>", "</", "&#1")) read("From 1@xxx\nFrom: a@b.co\nSubject: x\nDate: 1 Jun 2026 10:00 +0200\nContent-Type: text/html\n\n" + bad.repeat(40_000) + "\n");
            for (String bad : List.of("a@", "<", " ", "(")) read("From 1@xxx\nFrom: " + bad.repeat(40_000) + "< \nSubject: x\nDate: 1 Jun 2026" + bad.repeat(40_000) + "\n\nHi\n");
            match(mail("1 Jun 2026", "Blue Door <a@bluedoor.co.za>", "Your receipt", "R1 " + "123 ".repeat(40_000)), paid(5, "2026-06-01", "Blue Door"));
        });
    }

    @Test
    void datesAreReadTheWayPeopleWriteThem() throws IOException {
        for (String date : List.of("Mon, 1 Jun 2026 10:00:00 +0200", "1 JUN 26 10:00 GMT+0200", "Mon 1 June 2026 10:00:00", "01-Jun-2026 10:00:00 +02:00", "Mon, 1 Jun 2026 08:00:00 GMT (UTC)"))
            assertEquals(LocalDate.of(2026, 6, 1), read("From 1@xxx\nFrom: a@b.co\nSubject: x\nDate: " + date + "\n\nHi\n").get(0).date(), date);
    }

    @Test
    void mailboxesAreSplitOnlyBetweenEmails() throws IOException {
        String one = "From 1@xxx Mon Jun 01 10:00:00 +0000 2026\nFrom: Caf\u00e9 Blue <a@b.co>\nSubject: x\nDate: 1 Jun 2026 10:00 +0200\n\nHi\n";
        List<MailReader.Email> two = read(one + one + "\nFrom orders@shop.co we wish you well\n");
        assertEquals(2, two.size());
        assertEquals("Caf\u00e9 Blue", two.get(0).from());
        assertEquals("Hi From orders@shop.co we wish you well", two.get(1).text());
    }

    @Test
    void onlyGmailsOwnLabelsLeaveAnEmailOut() throws IOException {
        String ok = mail("1 Jun 2026", "Shop <a@shop.co>", "Hello", "Hi");
        assertEquals(1, read(ok.replace("Inbox", "Inbox,Sent to accountant")).size());
        assertEquals(0, read(ok.replace("Inbox", "=?UTF-8?Q?Inbox=2CSpam?=")).size());
    }

    @Test
    void anIncompleteZipSaysSo() throws IOException {
        Path zip = folder.resolve("takeout.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            out.putNextEntry(new ZipEntry("All mail.mbox"));
            out.write(mail("1 Jun 2026", "Shop <a@shop.co>", "Hello", "Hi").getBytes(StandardCharsets.UTF_8));
        }
        Files.write(zip, Arrays.copyOf(Files.readAllBytes(zip), (int) Files.size(zip) - 40));
        assertTrue(assertThrows(IOException.class, () -> read(zip.toFile())).getMessage().contains("Download it again"));
    }

    // ------------------------------------------------------------ matching

    @Test
    void onlyProofOfPaymentIsAReceipt() {
        for (String no : List.of("Payment unsuccessful", "Your invoice is due", "Complete your order", "Payment could not be processed", "Credit note for order 7",
            "Your order was not paid", "Your payment didn't go through", "Order your favourite pizza today")) assertFalse(ReceiptMatcher.isReceipt(no), no);
        for (String yes : List.of("Your order 77 is confirmed", "Tax invoice 12", "Payment received", "Thank you for your purchase")) assertTrue(ReceiptMatcher.isReceipt(yes), yes);
    }

    @Test
    void amountsAreReadInEveryUsualStyle() throws IOException {
        Expense paid = paid(1250.50, "2026-06-01", "Blue Door");
        for (String style : List.of("R1.250,50", "R1,250.50", "R 1250.50", "ZAR 1 250,50", "1250.50 ZAR"))
            assertEquals(1, match(mail("1 Jun 2026", "Blue Door <a@b.co>", "Your receipt", style), paid).size(), style);
        assertEquals(0, match(mail("1 Jun 2026", "Blue Door <a@b.co>", "Your receipt", "R1.250,50"), paid(1, "2026-06-01", "Blue Door")).size());
        assertEquals(1, match(mail("1 Jun 2026", "Blue Door <a@b.co>", "Your receipt", "R250 120 Main Road"), paid(250, "2026-06-01", "Blue Door")).size());
        currencies.setExchangeRates(Map.of("USD", 17.5, "EUR", 20.0));
        for (String style : List.of("US$1,250.50", "$1250.50", "1,250.50 USD"))
            assertEquals(1, match(mail("1 Jun 2026", "Blue Door <a@b.co>", "Your receipt", "Total " + style), paid(1250.5 * 17.5, "2026-06-01", "Blue Door")).size(), style);
        assertEquals(1, match(mail("1 Jun 2026", "Blue Door <a@b.co>", "Your receipt", "Total 49,90 €"), paid(998, "2026-06-01", "Blue Door")).size());
    }

    @Test
    void sharedScrapsOfANameProveNothing() throws IOException {
        assertEquals(0, match(mail("1 Jun 2026", "Domino's <a@dominos.co.za>", "Your receipt", "R99.00"), paid(99, "2026-06-01", "POS Purchase McDonald's")).size());
        assertEquals(0, match(mail("1 Jun 2026", "Red Window <a@redwindow.co.za>", "Your receipt", "R99.00"), paid(99, "2026-06-01", "POS Purchase Bluedoor.co.za")).size());
        assertEquals(0, match(mail("1 Jun 2026", "Green Town Books <a@gtb.co.za>", "Your receipt", "R99.00"), paid(99, "2026-06-01", "POS Purchase Petrolco Green Hill")).size());
    }

    @Test
    void aPaymentWithoutANameMustBeTheWholeTotal() throws IOException {
        String order = mail("1 Jun 2026", "Blue Door <a@bluedoor.co.za>", "Your order", "Was R900.00 Delivery R50.00 Total R820.00");
        assertEquals(0, match(order, paid(50, "2026-06-01", "Card purchase")).size());
        assertEquals(1, match(order, paid(820, "2026-06-01", "Card purchase")).size());
        assertEquals(0, match(mail("1 Jun 2026", "Blue Door <a@bluedoor.co.za>", "New on our order page", "Only R89.90"), paid(89.90, "2026-06-01", "Card purchase")).size());
    }

    @Test
    void equalPaymentsEachGetTheirOwnReceipt() throws IOException {
        String later = mail("4 Jun 2026", "Blue Door <a@bluedoor.co.za>", "Receipt two", "R35.00"), earlier = mail("2 Jun 2026", "Blue Door <a@bluedoor.co.za>", "Receipt one", "R35.00");
        List<ReceiptMatcher.Match> found = match(later + earlier, paid(35, "2026-06-03", "Blue Door"), paid(35, "2026-06-05", "Blue Door"));
        assertEquals(List.of("Receipt two", "Receipt one"), found.stream().map(ReceiptMatcher.Match::subject).toList());
    }

    @Test
    void theForeignAmountTheBankPrintsDecides() throws IOException {
        currencies.setExchangeRates(Map.of("USD", 16.5));
        String receipt = mail("1 Jun 2026", "Pixelcloud <a@pixelcloud.io>", "Your receipt", "Total $10.40");
        List<ReceiptMatcher.Match> found = match(receipt, paid(168, "2026-06-01", "POS Purchase Pixelcloud Storage"), paid(171.60, "2026-06-03", "POS Purchase 10.40 Pixelcloud"));
        assertEquals(1, found.size());
        assertEquals(171.60, found.get(0).payment().getAmount());
        assertEquals(0, match(receipt, paid(171.60, "2026-06-03", "POS Purchase 10.50 Pixelcloud")).size());
    }

    @Test
    void theShopIsNamedAfterWhoItIsNotADateOrDepartment() throws IOException {
        Map<String, String> subjects = Map.of("Your receipt from 30 Sept 2026", "Blue Door", "Note about your order from August 17, 2026", "Blue Door", "Receipt from Red Window", "Red Window");
        for (Map.Entry<String, String> s : subjects.entrySet())
            assertEquals(s.getValue(), ReceiptMatcher.shopName(read(mail("1 Jun 2026", "Blue Door - Support Dept <a@b.co>", s.getKey(), "R1")).get(0)), s.getKey());
        assertEquals("Orders", ReceiptMatcher.shopName(read(mail("1 Jun 2026", "Orders <a@b.co>", "Hello", "R1")).get(0)));
    }

    @Test
    void oneEmailCannotSetTheExchangeRate() throws IOException {
        assertEquals(0, match(mail("1 Jun 2026", "Pixelcloud <a@pixelcloud.io>", "Your receipt", "Total $17.39 Total $20.00 Amount $2.61"), paid(5000, "2026-06-01", "Pixelcloud")).size());
    }

    @Test
    void theShopAndTheAmountMustBothAgree() throws IOException {
        String receipt = mail("1 Jun 2026", "Blue Door <orders@bluedoor.co.za>", "Your receipt", "Total R1 250,50");
        assertEquals(1, match(receipt, paid(1250.50, "2026-06-03", "POS Purchase Bluedoorcoza")).size());
        assertEquals(0, match(receipt, paid(1250.50, "2026-06-03", "POS Purchase Red Window")).size());
        assertEquals(0, match(receipt, paid(1250.00, "2026-06-03", "POS Purchase Blue Door")).size());
        assertEquals(0, match(receipt, paid(1250.50, "2026-06-20", "POS Purchase Blue Door")).size());
        assertEquals(0, match(receipt.replace("Your receipt", "Your quotation for order"), paid(1250.50, "2026-06-03", "POS Purchase Blue Door")).size());
    }

    @Test
    void aPaymentWithoutANameNeedsExactlyOneShopWithThatAmount() throws IOException {
        String one = mail("1 Jun 2026", "Blue Door <a@bluedoor.co.za>", "Order confirmation", "You paid R318.40");
        assertEquals("Blue Door", match(one, paid(318.40, "2026-06-02", "Card purchase")).get(0).shop());
        assertEquals(0, match(one + mail("2 Jun 2026", "Red Window <a@redwindow.co.za>", "Order confirmation", "You paid R318.40"),
            paid(318.40, "2026-06-02", "Card purchase")).size());
    }

    @Test
    void oneReceiptIsNeverUsedTwice() throws IOException {
        String receipt = mail("1 Jun 2026", "Blue Door <a@bluedoor.co.za>", "Your receipt", "R99.00");
        assertEquals(1, match(receipt, paid(99, "2026-06-01", "Blue Door"), paid(99, "2026-06-02", "Blue Door")).size());
        // Two exports of one mailbox hold the same email twice; a second receipt isn't the same email.
        assertEquals(1, match(receipt + receipt, paid(99, "2026-06-01", "Blue Door"), paid(99, "2026-06-02", "Blue Door")).size());
        assertEquals(2, match(receipt + receipt.replace("Your receipt", "Your receipt 2"), paid(99, "2026-06-01", "Blue Door"), paid(99, "2026-06-02", "Blue Door")).size());
    }

    @Test
    void aCancelledOrderIsNotAReceipt() {
        assertFalse(ReceiptMatcher.isReceipt("Order 77 cancelled"));
        assertFalse(ReceiptMatcher.isReceipt("Payment canceled"));
        assertTrue(ReceiptMatcher.isReceipt("Payment received for order 77"));
    }

    @Test
    void thePaymentEmailIsABetterReceiptThanTheDeliveryOne() throws IOException {
        String paid = mail("1 Jun 2026", "Blue Door <a@bluedoor.co.za>", "Payment received for order 7", "R99.00");
        String delivered = mail("3 Jun 2026", "Blue Door <a@bluedoor.co.za>", "Your order 7 has been delivered", "R99.00");
        assertEquals("Payment received for order 7", match(delivered + paid, paid(99, "2026-06-03", "Blue Door")).get(0).subject());
        assertEquals(1, match(delivered, paid(99, "2026-06-03", "Blue Door")).size(), "still better than nothing");
    }

    @Test
    void foreignReceiptsFollowTheRateTheBankUses() throws IOException {
        StringBuilder mbox = new StringBuilder();
        List<Expense> payments = new ArrayList<>();
        double[] dollars = {5, 12, 20, 31};
        for (int i = 0; i < dollars.length; i++) {
            mbox.append(mail("1 " + List.of("Mar", "Apr", "May", "Jun").get(i) + " 2026", "Pixelcloud, Inc. <a@pixelcloud.io>", "Your receipt from Pixelcloud, Inc. #12", "Amount paid $" + dollars[i] + "0"));
            payments.add(paid(dollars[i] * (17 + i * 0.4), "2026-0" + (i + 3) + "-02", "POS Purchase Pixelcloud"));
        }
        assertEquals(4, match(mbox.toString(), payments.toArray(new Expense[0])).size());
        payments.set(1, paid(900, "2026-04-02", "POS Purchase Pixelcloud"));
        assertEquals(3, match(mbox.toString(), payments.toArray(new Expense[0])).size());
        assertEquals(0, match(mbox.toString(), payments.get(0)).size(), "one payment says nothing about the rate");
        currencies.setExchangeRates(Map.of("USD", 17.5));
        assertEquals(1, match(mbox.toString(), payments.get(0)).size());
    }

    // ------------------------------------------------------------ attaching

    @Test
    void onlyANameCutInTheMiddleOfAWordIsCompleted() {
        assertTrue(TransactionActions.isCutOff("blue door c", "Blue Door Coffee"));
        assertTrue(TransactionActions.isCutOff("bluedoorcof", "Blue Door Coffee"));
        assertFalse(TransactionActions.isCutOff("blue", "Blue Door Coffee"));
        assertFalse(TransactionActions.isCutOff("blue door coffee", "Blue Door Coffee"));
    }

    @Test
    void redoKeepsAReceiptAddedByHandMeanwhile() throws IOException {
        manager.loadExpenses(List.of(paid(20, "2026-06-01", "Blue Door")));
        actions.attachReceipts(match(mail("1 Jun 2026", "Blue Door <a@b.co>", "Your receipt", "R20.00"), manager.getExpenses().get(0)));
        manager.undo();
        manager.getExpenses().get(0).setReceiptPath("mine.png");
        manager.redo();
        assertEquals("mine.png", manager.getExpenses().get(0).getReceiptPath());
        manager.undo();
        assertEquals("mine.png", manager.getExpenses().get(0).getReceiptPath());
    }

    @Test
    void attachingSaysWhoItWasAndUndoTakesItAllBack() throws IOException {
        manager.loadExpenses(List.of(paid(80, "2026-06-01", "Card purchase"), paid(20, "2026-06-01", "POS Purchase Yoco *Blue Door C")));
        String mbox = mail("1 Jun 2026", "Steers <a@steers.co.za>", "Your order", "Total R80.00")
            + mail("1 Jun 2026", "Yoco Receipts <r@yoco.com>", "Receipt from Blue Door Coffee for R20.00", "R20.00");
        List<ReceiptMatcher.Match> found = match(mbox, manager.getExpenses().toArray(new Expense[0]));
        assertEquals(2, found.size());
        assertTrue(actions.attachReceipts(found).ok());

        Expense steers = manager.getExpenses().stream().filter(e -> e.getAmount() == 80).findFirst().orElseThrow();
        Expense coffee = manager.getExpenses().stream().filter(e -> e.getAmount() == 20).findFirst().orElseThrow();
        assertEquals("Card purchase Steers", steers.getDescription());
        assertEquals(TransactionClassifier.builtInCategory("Steers"), steers.getCategory());
        assertEquals("POS Purchase Yoco *Blue Door C", coffee.getDescription());
        assertEquals("Blue Door Coffee", state.shownName(coffee));
        File file = actions.receiptFile(coffee);
        assertTrue(Files.readString(file.toPath()).contains("Receipt from Blue Door Coffee"));
        assertTrue(ReceiptMatcher.waiting(manager.getExpenses()).isEmpty());
        assertFalse(actions.attachReceipts(found).changed(), "the same list again does nothing");

        manager.undo();
        assertTrue(manager.getExpenses().stream().allMatch(e -> e.getReceiptPath() == null && "Uncategorized".equals(e.getCategory())));
        assertEquals("Blue Door C", state.shownName(manager.getExpenses().get(1)));
        assertFalse(file.exists());
        manager.redo();
        assertTrue(file.exists());
        assertEquals(2, manager.getExpenses().stream().filter(TransactionActions::hasOwnReceipt).count());
    }

    // ------------------------------------------------------------ exports picked up by themselves

    private File file(Path dir, String name, long modified, String content) throws IOException {
        Files.createDirectories(dir);
        File f = Files.writeString(dir.resolve(name), content).toFile();
        assertTrue(f.setLastModified(modified));
        return f;
    }

    @Test
    void onlyExportsAskedForAreTakenFromDownloads() throws IOException {
        Path downloads = folder.resolve("Downloads"), statements = folder.resolve("Statements");
        long asked = 1_780_000_000_000L;
        file(downloads, "takeout-20260101T100000Z-001.zip", asked - 60_000, "old");
        file(downloads, "photos.zip", asked + 60_000, "not email");
        file(downloads, "takeout-20260603T100000Z-001.zip", asked + 60_000, ""); // still downloading
        file(downloads, "takeout-20260604T100000Z-001.zip", asked + 60_000, "half");
        file(downloads, "takeout-20260604T100000Z-001.zip.part", asked + 60_000, "half");
        File second = file(downloads, "takeout-20260602T100000Z-1-002.zip", asked + 90_000, "b");
        File first = file(downloads, "takeout-20260602T100000Z-1-001.zip", asked + 30_000, "a");
        File mbox = file(statements, "Receipts.mbox", asked - 90_000, "c");
        file(statements, "statement.pdf", asked, "d");

        assertEquals(List.of(mbox, first, second), EmailExport.find(downloads.toFile(), asked, statements.toFile()));
        assertEquals(List.of(), EmailExport.find(downloads.toFile(), 0, null), "never asked, so Downloads is left alone");
        assertEquals(List.of(), EmailExport.find(folder.resolve("missing").toFile(), asked, null));
        File unpacked = file(downloads.resolve("Takeout").resolve("Mail"), "All mail.mbox", asked + 95_000, "e");
        assertEquals(List.of(first, second, unpacked), EmailExport.find(downloads.toFile(), asked, null), "Safari unpacks it");
    }

    @Test
    void exportsAlreadyReadAreRemembered() throws IOException {
        ImportRegistry registry = new ImportRegistry(folder.resolve("profile").toString());
        registry.load();
        assertEquals(0, registry.getEmailAskedFor());
        registry.askedForEmail(1000);
        registry.askedForEmail(2000); // asking again mustn't hide a download from the first time
        registry.emailRead("takeout-1.zip|5|7");
        registry.save();
        ImportRegistry again = new ImportRegistry(folder.resolve("profile").toString());
        again.load();
        assertEquals(1000, again.getEmailAskedFor());
        assertTrue(again.isEmailRead("takeout-1.zip|5|7"));
        assertFalse(again.isEmailRead("takeout-1.zip|6|7"), "a new download of the same name is read");
    }

    @Test
    void onlyAShopAndAmountThatAgreeAreSure() throws IOException {
        String mail = mail("1 Jun 2026", "Blue Door <a@bluedoor.co>", "Your receipt", "Total R20.00");
        assertTrue(match(mail, paid(20, "2026-06-01", "POS Purchase Blue Door")).get(0).sure());
        assertTrue(match(mail, paid(20, "2026-06-01", "POS Purchase Bluedoorcoza")).get(0).sure());
        assertTrue(match(mail, paid(20, "2026-06-01", "POS Purchase Blue Door Hilltown")).get(0).sure());
        assertFalse(match(mail, paid(20, "2026-06-01", "POS Purchase")).get(0).sure(), "the bank didn't name the shop");
        String books = mail("1 Jun 2026", "Cape Books <a@capebooks.co>", "Your receipt", "Total R100.00");
        for (Expense e : List.of(paid(100, "2026-06-03", "POS Purchase Cape Garage")))
            assertTrue(match(books, e).stream().noneMatch(ReceiptMatcher.Match::sure), "one word in common");
        String toys = mail("1 Jun 2026", "Bluebird Toys <a@bluebird.co>", "Your receipt", "Total R100.00");
        assertTrue(match(toys, paid(100, "2026-06-03", "POS Purchase Blue Door")).stream().noneMatch(ReceiptMatcher.Match::sure));
    }

    @Test
    void theTotalGoesBeforeAnItemOnTheReceipt() throws IOException {
        String order = mail("1 Jun 2026", "Blue Door <a@bluedoor.co>", "Your order receipt", "Mug R20.00 Lamp R80.00 Total R100.00");
        List<ReceiptMatcher.Match> found = match(order, paid(20, "2026-06-01", "POS Purchase Blue Door"), paid(100, "2026-06-02", "POS Purchase Blue Door"));
        assertEquals(1, found.size());
        assertEquals(100, found.get(0).payment().getAmount());
        assertTrue(found.get(0).sure());
        assertFalse(match(order, paid(20, "2026-06-01", "POS Purchase Blue Door")).get(0).sure());
    }

    @Test
    void anEmailIsUsedOnceAndUndoTurnsItDown() throws IOException {
        ImportRegistry registry = new ImportRegistry(folder.resolve("profile").toString());
        registry.load();
        state.setImportRegistry(registry);
        manager.loadExpenses(List.of(paid(20, "2026-06-01", "POS Purchase Blue Door"), paid(20, "2026-06-04", "POS Purchase Blue Door")));
        List<ReceiptMatcher.Match> found = match(mail("1 Jun 2026", "Blue Door <a@bluedoor.co>", "Your receipt", "Total R20.00"), manager.getExpenses().toArray(new Expense[0]));
        String id = found.get(0).id();
        assertTrue(actions.attachReceipts(found).ok());
        registry.load(); // as after a restart
        assertEquals(Set.of(id), registry.usedEmails(manager.getExpenses(), false));

        manager.undo();
        registry.load();
        assertEquals(Set.of(), registry.usedEmails(manager.getExpenses(), false));
        assertEquals(Set.of(id), registry.usedEmails(manager.getExpenses(), true), "it doesn't come back by itself");
        manager.redo();
        assertEquals(Set.of(id), registry.usedEmails(manager.getExpenses(), false));
    }

    @Test
    void twoEmailsAboutOnePurchaseDoNotCoverTwoPaymentsUnasked() throws IOException {
        String order = mail("1 Jun 2026", "Blue Door <a@bluedoor.co>", "Order confirmation 7", "Total R20.00"), invoice = mail("1 Jun 2026", "Blue Door <a@bluedoor.co>", "Tax invoice 7", "Total R20.00");
        Expense first = paid(20, "2026-06-01", "POS Purchase Blue Door"), later = paid(20, "2026-06-04", "POS Purchase Blue Door");
        List<ReceiptMatcher.Match> found = match(order + invoice, first, later);
        assertEquals(1, found.stream().filter(ReceiptMatcher.Match::sure).count());
        assertSame(first, found.stream().filter(ReceiptMatcher.Match::sure).findFirst().orElseThrow().payment());
        String four = mail("4 Jun 2026", "Blue Door <a@bluedoor.co>", "Your receipt", "Total R20.00");
        assertTrue(match(order + four, first, later).stream().allMatch(ReceiptMatcher.Match::sure), "two purchases");
    }

    @Test
    void undoingAnImportForgetsItsReceiptsInsteadOfTurningThemDown() throws IOException {
        ImportRegistry registry = new ImportRegistry(folder.resolve("profile").toString());
        registry.load();
        state.setImportRegistry(registry);
        Expense payment = paid(20, "2026-06-01", "POS Purchase Blue Door");
        Command importing = new Command() {
            @Override public void execute() { manager.addExpenses(List.of(payment)); }
            @Override public void undo() { manager.getExpenses().removeIf(e -> true); }
        };
        manager.executeCommand(importing);
        List<ReceiptMatcher.Match> found = match(mail("1 Jun 2026", "Blue Door <a@bluedoor.co>", "Your receipt", "Total R20.00"), payment);
        assertTrue(actions.attachReceipts(found).ok());
        Command forget = new Command() {
            @Override public void execute() {}
            @Override public void undo() { found.forEach(m -> registry.receiptForgotten(m.id())); }
        };
        assertNull(manager.joinLast(forget, forget), "something else came before it");
        assertNotNull(manager.joinLast(importing, forget));
        manager.undo();
        assertTrue(manager.getExpenses().isEmpty(), "one undo takes back both");
        assertFalse(manager.canUndo());
        assertEquals(Set.of(), registry.usedEmails(manager.getExpenses(), true));
        manager.redo();
        assertEquals(1, manager.getExpenses().stream().filter(TransactionActions::hasOwnReceipt).count());
    }

    @Test
    void anEditOfATransactionThatWasReplacedIsNotLostSilently() throws IOException {
        manager.loadExpenses(List.of(paid(20, "2026-06-01", "POS Purchase Blue Door")));
        Expense open = manager.getExpenses().get(0);
        actions.attachReceipts(match(mail("1 Jun 2026", "Blue Door <a@bluedoor.co>", "Your receipt", "Total R20.00"), open));
        assertFalse(actions.edit(open, TransactionActions.copy(open, 20, "Food", open.getDate(), "Lunch")).ok());
    }

    @Test
    void theSamePurchaseEveryDayNeedsNoQuestions() throws IOException {
        StringBuilder mbox = new StringBuilder();
        List<Expense> payments = new ArrayList<>();
        for (int day = 1; day <= 10; day++) {
            mbox.append(mail(day + " Jun 2026", "Blue Door <a@bluedoor.co>", "Your receipt " + day, "Total R25.00"));
            payments.add(paid(25, "2026-06-" + (day < 10 ? "0" : "") + day, "POS Purchase Blue Door"));
        }
        assertEquals(10, match(mbox.toString(), payments.toArray(new Expense[0])).stream().filter(ReceiptMatcher.Match::sure).count());
    }

    @Test
    void aFailedSaveDoesNotTurnAReceiptDown() throws IOException {
        boolean[] full = {true};
        SharedState failing = new SharedState(manager, new FileStorage(folder.resolve("failing").toString()) {
            @Override public void saveExpenses(List<Expense> expenses) throws IOException {
                if (full[0]) throw new IOException("disk full");
                super.saveExpenses(expenses);
            }
        }, FXCollections.observableArrayList("Food", "Uncategorized"), new HashMap<>(), null, null);
        ImportRegistry registry = new ImportRegistry(folder.resolve("profile").toString());
        registry.load();
        failing.setImportRegistry(registry);
        manager.loadExpenses(List.of(paid(20, "2026-06-01", "POS Purchase Blue Door")));
        List<ReceiptMatcher.Match> found = match(mail("1 Jun 2026", "Blue Door <a@bluedoor.co>", "Your receipt", "Total R20.00"), manager.getExpenses().get(0));
        assertFalse(new TransactionActions(failing).attachReceipts(found).ok());
        registry.load();
        assertEquals(Set.of(), registry.usedEmails(manager.getExpenses(), true));
        full[0] = false;
        assertTrue(new TransactionActions(failing).attachReceipts(found).ok());
    }
}
