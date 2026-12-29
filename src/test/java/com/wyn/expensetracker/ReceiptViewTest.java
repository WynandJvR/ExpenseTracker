package com.wyn.expensetracker;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** An emailed receipt is shown inside the app, as lines a person can read. */
class ReceiptViewTest {

    @Test
    void anEmailBecomesReadableLines() {
        ReceiptView.Email email = ReceiptView.Email.read("From: Blue Door <orders@bluedoor.co>\nDate: 2026-12-05\nSubject: Your order\n\n"
            + "Thanks for your order! View it at https://bluedoor.co/o/9912?utm=abc Flat white R 38.00 Butter\ncroissant R42.50 Total R80.50 "
            + "Questions? Reply to this email.\n");
        assertEquals("Blue Door <orders@bluedoor.co>", email.from());
        assertEquals("5 December 2026", email.date());
        assertEquals("Your order", email.subject());
        assertEquals(List.of("Thanks for your order!", "View it at Flat white\tR 38.00", "Butter croissant\tR42.50", "Total\tR80.50",
            "Questions?", "Reply to this email."), email.body());
    }

    @Test
    void codesAndTablesFromTheEmailAreTidied() {
        ReceiptView.Email email = ReceiptView.Email.read("Subject: Order\n\nWe&rsquo;ve packed it. - - - - - - Oat milk R 27.99 2 R 55.98 Bread R20.00 1 R20.00\n");
        assertEquals(List.of("We’ve packed it.", "Oat milk × 2\tR 55.98", "Bread\tR20.00"), email.body());
    }

    @Test
    void anEmptyOrOddFileStillOpens() {
        assertEquals(List.of(), ReceiptView.Email.read("").body());
        assertEquals("5 Dec", ReceiptView.Email.read("Date: 5 Dec").date());
    }
}
