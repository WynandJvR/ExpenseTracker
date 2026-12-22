package com.wyn.expensetracker;

import java.time.LocalDate;
import java.util.List;

/**
 * A charge that keeps coming back, found in the transactions themselves. Amounts are in the base currency.
 *
 * @param charges    every charge, oldest first
 * @param price      what it costs now
 * @param firstPrice what it cost at first (the same as {@code price} for bills that just go up and down)
 * @param varies     the amount differs each time, like electricity, so there is no "price change"
 * @param active     false once an expected charge hasn't come
 */
record Subscription(String name, String category, List<Expense> charges, RecurrenceType frequency,
                    double price, double firstPrice, boolean varies, boolean active) {

    Expense latest() { return charges.get(charges.size() - 1); }

    LocalDate since() { return charges.get(0).getDate(); }

    LocalDate next() { return ExpenseManager.nthDate(frequency, latest().getDate(), 1); }

    double perYear() { return price * RecurringController.perMonth(frequency) * 12; }

    /** How much more it costs than at first, as a fraction; 0 if it didn't go up noticeably. */
    double increase() { return price <= firstPrice * 1.02 ? 0 : price / firstPrice - 1; }

    /** The bank's description without reference numbers and dates. */
    String merchant() { return MerchantNames.normalizeDescription(latest().getDescription()); }
}
