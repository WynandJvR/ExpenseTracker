# ExpenseTracker

A desktop app (JavaFX) that turns your bank statements into a clear picture of where your money goes. Drop in a statement and it does the rest: every line is checked against the statement's balances, transfers between your own accounts are set aside, and spending is categorised automatically.

## Features

### Import — the main way in
- **Drag and drop** PDF, CSV, OFX/QFX or QIF statements (several at once), or pick them with *Choose files…*
- **Statements folder** — point the app at the folder where you save statements; new ones are imported whenever the app opens (and when you come back to it). Removed imports aren't brought back.
- **Balance check** — for statements that print balances (e.g. FNB), opening balance + money in − money out must equal the closing balance. Each import shows ✓ Matches or ⚠ Check. Lines that don't move the balance (such as failed debit-order notices) are skipped.
- **Classification** — own-account transfers (pockets, savings, investments, loan draw-downs) are excluded from totals; credits are income or refunds; fee reversals are refunds of bank fees.
- **Categories** — built-in list of common South African merchants, plus rules learned from you: change a transaction's category once and similar transactions (and future imports) follow. Right-click → *This is one of my own accounts* turns a payee into a transfer.
- **No double counting** — re-importing a file, or importing overlapping statements (even a PDF and a CSV of the same period), only adds new transactions; genuine repeated same-day charges are kept.
- One undo (Ctrl+Z) reverses a whole import. CSV columns and date formats are detected automatically; a mapping dialog appears only when they can't be.
- **Emailed receipts** — drop in your exported Gmail (the zip from [Google Takeout](https://takeout.google.com), Mail only). Receipts are matched to payments by shop, amount and date, shown for you to approve, then attached. They also name card payments the bank left blank. The email is read on your computer and only the matched receipts are kept.
- Receipt scanning (OCR via Tesseract) is still available for till slips.

### Overview
- Money in, money out, what's left over, and your latest account balance for the selected month
- "Where your money went" — categories as bars, with budgets (suggested from what you usually spend)
- Money in vs out for the last six months
- Notes that need attention: uncategorised transactions, statements that don't add up, an out-of-date latest statement, categories over budget
- Upcoming bills, savings goals and debts

### Check-up
- **Repeating payments** found in your statements, however old: subscriptions, debit orders and memberships, with what each costs a year, when it started and whether the price went up. Say *I know it* (it's added to Recurring), *I'll cancel it* (you're told if it charges again) or *Not a subscription*
- **Unusual transactions** from the last 12 months: possible double charges, price increases, penalty fees, and amounts far above normal, especially to someone you hadn't paid before. *Query it* tags the ones to take up with your bank
- The sidebar shows how many things are waiting for you

### Transactions
- One searchable table; switch between *This month* and *All time*, filter by type (spending, income, refunds, transfers), category, amount or tag
- Group by shop to categorise everything from one shop at once, and rename a shop once to see that name everywhere
- Double-click to edit; right-click for refunds, tags, receipts, recurring and own-account actions
- Select several rows to recategorise, retype, tag or delete them together
- Undo and redo, including from the message after each change; export to Excel

### Planning
- **Recurring** bills and income (daily → yearly, per-occurrence skip/edit), with what they come to in a month
- **Analytics** — spending by category, trends, income vs spending, budgets, projections and a cash-flow calendar
- **Debts** — amortisation schedules; link a debt to a keyword so its debit orders count as payments
- **Savings goals**, multiple profiles, multi-currency with exchange rates

## Install

On Windows, download the installer from the [latest release](https://github.com/WynandJvR/ExpenseTracker/releases/latest). On other systems, build it as below.

## Prerequisites

- **Java 17** or later
- **Maven 3.6+**

## Build & Run

```bash
# Clone the repository
git clone https://github.com/WynandJvR/ExpenseTracker.git
cd ExpenseTracker

# Run the application
mvn javafx:run

# Run tests
mvn test

# Package
mvn package
```

## Keyboard Shortcuts

| Shortcut | Action |
|---|---|
| Ctrl+N | Add a transaction |
| Ctrl+F | Search transactions |
| Ctrl+Z / Ctrl+Shift+Z | Undo / redo |
| Alt+Left / Alt+Right | Previous / next month |
| Ctrl+1 to Ctrl+7 | Open a screen, in sidebar order |
| Ctrl+, | Settings |
| Ctrl+E | Export to Excel |
| Ctrl+Shift+C | Copy what's on this screen as text |
| Enter / Delete | Edit / delete the selected transactions |
| F1 | This list |

On a Mac, use ⌘ instead of Ctrl and ⌥ instead of Alt.

## Data Storage

All data is stored per profile in `~/.expenseTracker/profiles/<name>/` as UTF-8 text files. Nothing is sent anywhere.

| File | Contents |
|---|---|
| `expenses.txt` | All expense records |
| `categories.txt` | User-defined categories |
| `incomes.txt` | Monthly income entries |
| `budgets.txt` | Per-category budget limits |
| `categorization_rules.txt` | Categorisation rules (including ones learned from your edits) |
| `statements.txt` | Imported statements: period, balances, balance check |
| `fingerprints.txt` | Identities of imported transactions (prevents double counting) |
| `auto_import.txt` / `dismissed.txt` | Statements folder, and removed imports the folder scan should skip |
| `settings.txt`, `exchange_rates.txt` | Base currency, recurring income, exchange rates |
| `debts.txt`, `goals.txt`, `import_log.txt`, … | Debts, savings goals, import history, and other features |

## Tech Stack

- **JavaFX 21** — UI framework with FXML layout
- **Apache POI 5.2.5** — Excel export
- **Tess4j 5.11.0** — OCR for receipt scanning
- **Apache PDFBox 2.0.31** — PDF bank statement parsing
- **JUnit 5** — testing

## Architecture

Each screen is an FXML view with its own controller. They share one `SharedState`, and every change to the ledger is a `Command`, so it can be undone.

- **Shell** — `MainController`: sidebar, month, profiles, undo/redo and shortcuts
- **Screens** — `DashboardController` (Overview), `ExpensesController` (Transactions), `ImportController`, `CheckupController`, `RecurringController`, `AnalyticsController`, `DebtController`, `SettingsController`
- **Changes** — `TransactionActions` runs, saves and rolls back changes to transactions; `ExpenseManager` holds the ledger and the undo history
- **Detection** — `SubscriptionFinder` (repeating payments), `UnusualFinder` and `AnomalyDetector` (odd transactions), `Checkup` (what you decided about them), `MerchantNames` (reading bank descriptions)
- **Forms** — `FormDialog` is the base of every dialog; `Ui` has the shared building blocks
- **Import** — `StatementImporter`, with `FnbPdfParser`, `CsvStatementParser` and others; `MailReader` and `ReceiptMatcher` for emailed receipts; `ReceiptScanner` for till slips
- **Storage** — `FileStorage` (text files), `ExcelExporter`

## License

This project is for personal use.
