package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.ReconciliationModel.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import name.abuchen.portfolio.datatransfer.Extractor.Item;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Transaction;
import name.abuchen.portfolio.money.Values;

final class ReconciliationEvidence
{
    private static final Pattern ISIN = Pattern.compile("\\b[A-Z]{2}[A-Z0-9]{9}[0-9]\\b");
    private static final Pattern SYMBOL_LINE = Pattern.compile(
                    "^\\s*(?:(?:Symbol|Ticker):\\s*([A-Z0-9.-]{2,12})(?=\\s|$)|([A-Z]{2,8})\\s+[0-9]{1,2}\\.[0-9]{1,2}\\.[0-9]{4}\\s*)$");
    private static final Pattern SHARES = Pattern.compile("^\\s*([0-9.,]+)\\s*(?:Stk\\.|Stück|shares)(?=\\s|$|\\|)", Pattern.CASE_INSENSITIVE);
    private static final Pattern BANK_ID = Pattern.compile("(?i)\\b[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\b");
    private static final Pattern LABELLED_REFERENCE = Pattern.compile(
                    "(?i)\\b(?:ref(?:erence|erenz)?\\.?|transaction id|booking reference)\\s*[:#]?\\s+([a-z0-9][a-z0-9/-]{7,})\\b");
    private static final Set<AccountTransaction.Type> INCOME_CREDITS = Set.of(AccountTransaction.Type.DIVIDENDS,
                    AccountTransaction.Type.INTEREST, AccountTransaction.Type.DEPOSIT);
    private static final Set<String> BOOKING_TYPES = Set.of("DEPOSIT", "WITHDRAWAL", "INTEREST", "INTEREST_CHARGE",
                    "TAXES", "TAX_REFUND", "FEES", "FEES_REFUND", "DIVIDEND", "BUY", "SELL");
    private static final Pattern CASH_ROW = Pattern.compile(
                    "^\\s*\\|?\\s*(\\d{1,2}\\.\\d{1,2}\\.(?:\\d{4}|\\d{2})|\\d{4}-\\d{2}-\\d{2})\\s+[| ]*(.*?)\\s+([-+−]?[\\d.,]+[.,]\\d{2})(?:\\s+(?:EUR|USD|CHF))?\\s*\\|?\\s*$");
    private static final Pattern STARTS_WITH_DATE = Pattern.compile(
                    "^\\s*\\|?\\s*(\\d{1,2}\\.\\d{1,2}\\.(?:\\d{4}|\\d{2})|\\d{4}-\\d{2}-\\d{2})\\s+.*");
    private static final Pattern AMOUNT_LINE = Pattern.compile("^\\s*[-+−]?[\\d.,]+[.,]\\d{2}(?:\\s+(?:EUR|USD|CHF))?\\s*$");

    record CashRow(int line, LocalDate date, BigDecimal amount, String note, AccountTransaction.Type type) {}
    record CorporateRows(Set<Integer> covered, List<Action> corrections, List<SpinOff> spinOffs) {}

    static CorporateRows coveredSpinOffs(Client client, ReconciliationDocument file, String portfolioId)
    {
        var csv = file.csv();
        if (csv == null || portfolioId == null || csv.headerRecord() < 1 || csv.headerRecord() > csv.records().size())
            return new CorporateRows(Set.of(), List.of(), List.of());
        var headers = csv.records().get(csv.headerRecord() - 1).cells();
        var required = List.of("category", "type", "symbol", "date", "shares", "amount", "fee", "tax", "transaction_id");
        if (!headers.containsAll(required) || !headers.contains("account_type"))
            return new CorporateRows(Set.of(), List.of(), List.of());
        record Key(String isin, LocalDate date) {}
        record Row(int line, BigDecimal shares, String id, String name, String accountType) {}
        var groups = new java.util.LinkedHashMap<Key, List<Row>>();
        for (var record : csv.records())
        {
            if (record.cells().size() != headers.size())
                continue;
            java.util.function.Function<String, String> cell = name -> record.cells().get(headers.indexOf(name)).strip();
            String type = cell.apply("type");
            String isin = cell.apply("symbol");
            if (!"CORPORATE_ACTION".equals(cell.apply("category")) || !Set.of("SPIN_OFF", "SPIN_OFF_CANCELLED").contains(type)
                            || !ISIN.matcher(isin).matches() || !List.of("amount", "fee", "tax").stream().map(cell).allMatch(String::isBlank)
                            || !BANK_ID.matcher(cell.apply("transaction_id")).matches())
                continue;
            String quantity = cell.apply("shares");
            if (!quantity.matches("[+-]?[0-9]{1,10}(?:\\.[0-9]{1,20})?"))
                continue;
            try
            {
                var shares = new BigDecimal(quantity);
                if (shares.signum() != ("SPIN_OFF".equals(type) ? 1 : -1))
                    continue;
                var key = new Key(isin, LocalDate.parse(cell.apply("date")));
                groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(
                                new Row(Math.toIntExact(record.number()), shares, cell.apply("transaction_id"),
                                                headers.contains("name") ? cell.apply("name") : isin, cell.apply("account_type")));
            }
            catch (NumberFormatException | java.time.DateTimeException e)
            {
                // Malformed events remain in the source for review.
            }
        }
        var covered = new java.util.LinkedHashSet<Integer>();
        var corrections = new ArrayList<Action>();
        var spinOffs = new ArrayList<SpinOff>();
        var portfolio = ImportedItemSupport.portfolio(client, portfolioId);
        groups.forEach((key, rows) -> {
            if (rows.stream().map(Row::id).distinct().count() != rows.size()
                            || rows.stream().map(row -> row.shares().abs().stripTrailingZeros()).distinct().count() != 1
                            || rows.stream().map(Row::accountType).distinct().count() != 1)
                return;
            var count = rows.stream().map(Row::shares).reduce(BigDecimal.ZERO, BigDecimal::add);
            if (count.signum() <= 0 || count.compareTo(rows.getLast().shares()) != 0)
                return;
            var deliveries = portfolio.getTransactions().stream()
                            .filter(tx -> tx.getType() == name.abuchen.portfolio.model.PortfolioTransaction.Type.DELIVERY_INBOUND
                                            && tx.getSecurity() != null && key.isin().equals(tx.getSecurity().getIsin()))
                            .filter(tx -> tx.getDateTime().toLocalDate().equals(key.date())
                                            || tx.getDateTime().toLocalDate().isAfter(key.date()) && tx.getNote() != null
                                                            && (tx.getNote().startsWith("Bestandsabgleich laut Auszug")
                                                                            || tx.getNote().startsWith("Statement position adjustment")))
                            .toList();
            if (deliveries.isEmpty() && rows.size() == 3 && rows.getFirst().shares().signum() > 0
                            && rows.get(1).shares().signum() < 0
                            && count.stripTrailingZeros().scale() <= Values.Share.precision())
            {
                var last = rows.getLast();
                var security = ReconciliationChanges.findSecurity(client, key.isin());
                String name = security != null ? security.getName() : last.name();
                if (ImportedItemSupport.blank(name) || name.length() > 500)
                    name = key.isin();
                var lines = rows.stream().map(Row::line).toList();
                covered.addAll(lines);
                spinOffs.add(new SpinOff(new Source(file.id(), last.line()), lines, portfolioId, portfolio.getName(),
                                key.isin(), name, key.date(), count.stripTrailingZeros()));
                return;
            }
            var matches = deliveries.stream()
                            .filter(tx -> count.compareTo(BigDecimal.valueOf(tx.getShares(), Values.Share.precision())) == 0)
                            .toList();
            if (matches.size() != 1)
                return;
            rows.forEach(row -> covered.add(row.line()));
            var matched = matches.getFirst();
            if (!matched.getDateTime().toLocalDate().equals(key.date()))
            {
                var old = BookingModel.draft(new name.abuchen.portfolio.model.TransactionPair<>(portfolio, matched));
                var draft = new BookingModel.Draft(old.type(), key.date().atStartOfDay(), old.accountId(), old.portfolioId(),
                                old.securityId(), old.targetAccountId(), old.targetPortfolioId(), old.currency(),
                                old.amount(), old.targetAmount(), old.shares(), old.fees(), old.taxes(), old.forexCurrency(),
                                old.forexGross(), old.exchangeRate(), old.note(), old.exDate(), old.units(), old.targetUnits());
                corrections.add(new Action(ActionType.EDIT, new Source(file.id(), rows.getLast().line()), matched.getUUID(),
                                null, draft, null, null));
            }
        });
        return new CorporateRows(Set.copyOf(covered), List.copyOf(corrections), List.copyOf(spinOffs));
    }

    static List<CashRow> cashRows(ReconciliationDocument file)
    {
        var result = new ArrayList<CashRow>();
        var lines = file.lines();
        for (int index = 0; index < lines.size(); index++)
        {
            var line = lines.get(index);
            String text = line.text();
            if (!STARTS_WITH_DATE.matcher(text).matches())
                continue;
            boolean amountOnFirstLine = CASH_ROW.matcher(text).matches();
            var notes = new ArrayList<String>();
            for (int following = index + 1; following < Math.min(index + 6, lines.size()); following++)
            {
                String continuation = lines.get(following).text();
                if (STARTS_WITH_DATE.matcher(continuation).matches() || continuation.matches("(?iu).*(?:Seite \\d+|Betrag EUR).*"))
                    break;
                if (AMOUNT_LINE.matcher(continuation).matches())
                {
                    if (!amountOnFirstLine)
                        text += " " + continuation.strip();
                    break;
                }
                if (continuation.matches("(?iu).*(?:Konto|Überweisung|transfer|Verwendungszweck|abbuchung).*"))
                    notes.add(continuation.strip());
            }
            var matcher = CASH_ROW.matcher(text);
            if (!matcher.matches())
                continue;
            var dates = ReconciliationDocument.dates(matcher.group(1));
            var amounts = ReconciliationDocument.amounts(matcher.group(3), matcher.group(3).contains(","));
            if (dates.size() != 1 || amounts.size() != 1 || amounts.getFirst().signum() == 0)
                continue;
            String note = (matcher.group(2).strip() + " " + String.join(" ", notes)).strip();
            String meaning = note.toLowerCase(Locale.ROOT);
            var amount = amounts.getFirst();
            AccountTransaction.Type type = null;
            if (meaning.matches(".*(?:abrechnung|zinsgutschrift|interest payment).*") && amount.signum() > 0)
                type = AccountTransaction.Type.INTEREST;
            if (meaning.matches(".*(?:dividende|dividend|gebühr|tax|steuer).*"))
                type = null;
            else if (type == null && amount.signum() < 0)
                type = AccountTransaction.Type.REMOVAL;
            else if (type == null && amount.signum() > 0)
                type = AccountTransaction.Type.DEPOSIT;
            result.add(new CashRow(line.number(), dates.getFirst(), amount, note, type));
        }
        return List.copyOf(result);
    }

    static List<Control> controls(ReconciliationDocument file, FileStatus target)
    {
        var result = new ArrayList<Control>();
        if (target == null)
            return result;
        var runningBalance = runningBalance(file, target.accountId());
        if (runningBalance != null)
            result.add(runningBalance);
        LocalDate statementDate = file.lines().stream()
                        .filter(line -> line.text().toLowerCase(Locale.ROOT).matches(".*(?:stand|zum|as of|date|datum|zeitraum).*"))
                        .limit(20).flatMap(line -> ReconciliationDocument.dates(line.text()).stream())
                        .max(LocalDate::compareTo).orElse(null);
        if (statementDate == null)
            return result;
        var lines = file.lines();
        for (int index = 0; index < lines.size(); index++)
        {
            var line = lines.get(index);
            String text = line.text();
            var amounts = ReconciliationDocument.amounts(text, text.contains(","));
            var source = new Source(file.id(), line.number());
            if (target.accountId() != null && !amounts.isEmpty()
                            && text.toLowerCase(Locale.ROOT).matches(".*(?:kontostand vom|neuer kontostand|endsaldo|closing balance|cashkonto).*"))
            {
                var date = ReconciliationDocument.dates(text).stream().findFirst().orElse(statementDate);
                result.add(new Control(target.accountId(), null, date, amounts.getLast().toPlainString(), source));
            }
            var shares = SHARES.matcher(text);
            if (!file.pdf() || target.portfolioId() == null || !shares.find())
                continue;
            String identifier = positionIdentifier(lines, index);
            if (identifier == null)
                continue;
            String raw = shares.group(1);
            var quantity = ReconciliationDocument.amounts(raw, text.contains("Stk.") || raw.contains(","));
            if (!quantity.isEmpty())
                result.add(new Control(target.portfolioId(), identifier, statementDate,
                                quantity.getFirst().toPlainString(), source));
        }
        return List.copyOf(result);
    }

    private static String positionIdentifier(List<Line> lines, int start)
    {
        var isins = new java.util.LinkedHashSet<String>();
        var tickers = new java.util.LinkedHashSet<String>();
        for (int index = start; index < Math.min(lines.size(), start + 4); index++)
        {
            String text = lines.get(index).text();
            if (index > start && SHARES.matcher(text).find())
                break;
            ISIN.matcher(text).results().map(java.util.regex.MatchResult::group).forEach(isins::add);
            var ticker = SYMBOL_LINE.matcher(text);
            if (ticker.matches())
            {
                String value = ticker.group(1) == null ? ticker.group(2) : ticker.group(1);
                if (name.abuchen.portfolio.money.CurrencyUnit.getInstance(value) == null)
                    tickers.add(value);
            }
        }
        return isins.size() == 1 ? isins.getFirst() : isins.isEmpty() && tickers.size() == 1 ? tickers.getFirst() : null;
    }

    private static Control runningBalance(ReconciliationDocument file, String accountId)
    {
        var csv = file.csv();
        if (csv == null || accountId == null || csv.headerRecord() < 1 || csv.headerRecord() > csv.records().size())
            return null;
        var headers = csv.records().get(csv.headerRecord() - 1).cells().stream()
                        .map(cell -> cell.strip().toLowerCase(Locale.ROOT)).toList();
        int balance = headers.indexOf("saldo nach buchung");
        int date = headers.indexOf("buchungstag");
        if (balance < 0 || date < 0)
            return null;
        var controls = new ArrayList<Control>();
        for (var record : csv.records().subList(csv.headerRecord(), csv.records().size()))
        {
            if (record.cells().size() <= Math.max(balance, date))
                continue;
            var dates = ReconciliationDocument.dates(record.cells().get(date));
            var amounts = ReconciliationDocument.amounts(record.cells().get(balance), true);
            if (dates.size() == 1 && amounts.size() == 1)
                controls.add(new Control(accountId, null, dates.getFirst(), amounts.getFirst().toPlainString(),
                                new Source(file.id(), Math.toIntExact(record.number()))));
        }
        if (controls.size() == 1)
            return controls.getFirst();
        if (controls.size() < 2 || controls.getFirst().date().equals(controls.getLast().date()))
            return null;
        boolean descending = controls.getFirst().date().isAfter(controls.getLast().date());
        for (int i = 1; i < controls.size(); i++)
            if (descending ? controls.get(i).date().isAfter(controls.get(i - 1).date())
                            : controls.get(i).date().isBefore(controls.get(i - 1).date()))
                return null;
        return descending ? controls.getFirst() : controls.getLast();
    }

    /**
     * For a mapped but unlabelled amount column, corroborate the gross convention
     * with independent historical bookings of the same kind and currency.
     */
    static Set<Item> inferredGrossIncome(Account account, List<Item> extracted)
    {
        if (account == null)
            return Set.of();
        record Kind(AccountTransaction.Type type, String currency) {}
        var groups = new java.util.HashMap<Kind, List<Item>>();
        for (var item : extracted)
        {
            if (item.getFailureMessage() == null && item.getSubject() instanceof AccountTransaction tx
                            && (tx.getType() == AccountTransaction.Type.DIVIDENDS
                                            || tx.getType() == AccountTransaction.Type.INTEREST)
                            && (item.getData("headless.csv.mappedTax") instanceof Long tax && tax > 0
                                            || item.getData("headless.csv.mappedFee") instanceof Long fee && fee > 0))
                groups.computeIfAbsent(new Kind(tx.getType(), tx.getCurrencyCode()), key -> new ArrayList<>()).add(item);
        }

        var result = new java.util.HashSet<Item>();
        for (var group : groups.values())
        {
            var gross = new java.util.HashSet<String>();
            var net = new java.util.HashSet<String>();
            for (var item : group)
            {
                var incoming = (AccountTransaction) item.getSubject();
                long charges = incoming.getUnitSum(Transaction.Unit.Type.TAX, Transaction.Unit.Type.FEE).getAmount();
                if (charges == 0 || incoming.getAmount() <= charges)
                    continue;
                var prior = account.getTransactions().stream().filter(tx -> sameIncome(tx, incoming)).toList();
                if (prior.size() != 1)
                    continue;
                var stored = prior.getFirst();
                if (sameCharges(stored, incoming))
                {
                    if (stored.getAmount() == incoming.getAmount() - charges)
                        gross.add(stored.getUUID());
                    else if (stored.getAmount() == incoming.getAmount())
                        net.add(stored.getUUID());
                }
                else if (stored.getAmount() == incoming.getAmount() && splitTaxes(account, stored, incoming).size() == 1
                                && incoming.getUnitSum(Transaction.Unit.Type.FEE).isZero()
                                && stored.getUnitSum(Transaction.Unit.Type.TAX, Transaction.Unit.Type.FEE).isZero())
                {
                    gross.add(stored.getUUID());
                }
            }
            if (gross.size() >= 2 && gross.size() > 2L * net.size())
                result.addAll(group);
        }
        return Set.copyOf(result);
    }

    private static boolean sameCharges(AccountTransaction stored, AccountTransaction incoming)
    {
        return stored.getUnitSum(Transaction.Unit.Type.TAX).equals(incoming.getUnitSum(Transaction.Unit.Type.TAX))
                        && stored.getUnitSum(Transaction.Unit.Type.FEE).equals(incoming.getUnitSum(Transaction.Unit.Type.FEE));
    }

    private static List<AccountTransaction> splitTaxes(Account account, AccountTransaction stored, AccountTransaction incoming)
    {
        long tax = incoming.getUnitSum(Transaction.Unit.Type.TAX).getAmount();
        return account.getTransactions().stream().filter(tx -> tax > 0 && tx.getType() == AccountTransaction.Type.TAXES
                        && tx.getCurrencyCode().equals(stored.getCurrencyCode()) && tx.getAmount() == tax
                        && sameDateAndSecurity(tx, stored)).toList();
    }

    static List<Action> localCorrections(Client original, Client working, List<ReconciliationImports.Income> income,
                    Map<String, ReconciliationDocument> documents)
    {
        var result = new ArrayList<Action>();
        for (var value : income)
        {
            var account = ImportedItemSupport.account(original, value.accountId());
            var current = ImportedItemSupport.account(working, value.accountId());
            var incoming = value.transaction();
            var ids = bankIds(documents.get(value.source().fileId()).line(value.source().line()).text());
            long tax = incoming.getUnitSum(Transaction.Unit.Type.TAX).getAmount();
            var prior = account.getTransactions().stream().filter(tx -> sameIncome(tx, incoming)).toList();
            var exactId = prior.stream().filter(tx -> bankIds(tx.getNote()).stream().anyMatch(ids::contains)).toList();
            var matchingTaxes = account.getTransactions().stream().filter(tx -> tax != 0 && tx.getType() == AccountTransaction.Type.TAXES
                            && tx.getAmount() == tax && sameDateAndSecurity(tx, incoming)).toList();
            var exactNet = prior.stream().filter(tx -> tx.getAmount() == incoming.getAmount()).toList();
            if (exactId.size() == 2 && matchingTaxes.size() == 1 && exactNet.size() == 1)
            {
                long gross = Math.addExact(incoming.getAmount(), tax);
                exactId.stream().filter(tx -> tx.getAmount() == gross).findFirst()
                                .ifPresent(tx -> result.add(remove(tx, value.source())));
            }
            else if (prior.size() == 2 && exactNet.size() == 1 && matchingTaxes.size() == 1)
            {
                long gross = Math.addExact(incoming.getAmount(), tax);
                var grossEntries = prior.stream().filter(tx -> tx.getAmount() == gross
                                && tx.getUnitSum(Transaction.Unit.Type.TAX).isZero()).toList();
                if (grossEntries.size() == 1)
                {
                    result.add(remove(grossEntries.getFirst(), value.source()));
                    result.add(remove(matchingTaxes.getFirst(), value.source()));
                }
            }
            else if (prior.size() == 1)
            {
                var stored = prior.getFirst();
                if (tax == 0)
                {
                    // A cash export can contain the net credit alone while the existing
                    // ledger stores the gross income and a separate tax debit.
                    long difference = stored.getAmount() - incoming.getAmount();
                    boolean uniqueTax = difference > 0 && account.getTransactions().stream()
                                    .filter(tx -> tx.getType() == AccountTransaction.Type.TAXES
                                                    && tx.getCurrencyCode().equals(incoming.getCurrencyCode())
                                                    && sameDateAndSecurity(tx, incoming)).count() == 1
                                    && account.getTransactions().stream().anyMatch(tx -> tx.getType() == AccountTransaction.Type.TAXES
                                                    && tx.getCurrencyCode().equals(incoming.getCurrencyCode())
                                                    && sameDateAndSecurity(tx, incoming) && tx.getAmount() == difference);
                    if (uniqueTax)
                        removeStaged(current, incoming, value.source(), result);
                    continue;
                }
                long fees = incoming.getUnitSum(Transaction.Unit.Type.FEE).getAmount();
                long charges = Math.addExact(tax, fees);
                long net = incoming.getAmount();
                boolean embedded = sameCharges(stored, incoming);
                boolean split = fees == 0 && matchingTaxes.size() == 1
                                && stored.getUnitSum(Transaction.Unit.Type.TAX, Transaction.Unit.Type.FEE).isZero();
                if (stored.getAmount() == net || split && stored.getAmount() == Math.addExact(net, tax)
                                || !value.amountVerified() && embedded && stored.getAmount() == net - charges)
                {
                    removeStaged(current, incoming, value.source(), result);
                    continue;
                }
                if (value.amountVerified() && embedded && (exactId.size() == 1
                                || stored.getAmount() == Math.addExact(net, charges)))
                {
                    removeStaged(current, incoming, value.source(), result);
                    var old = BookingModel.draft(new name.abuchen.portfolio.model.TransactionPair<>(account, stored));
                    result.add(new Action(ActionType.EDIT, value.source(), stored.getUUID(), null,
                                    withAmount(old, net), null, null));
                }
            }
        }
        return result.stream().distinct().toList();
    }

    private static void removeStaged(name.abuchen.portfolio.model.Account account, AccountTransaction incoming,
                    Source source, List<Action> result)
    {
        if (account.getTransactions().stream().anyMatch(tx -> tx.getUUID().equals(incoming.getUUID())))
            result.add(remove(incoming, source));
    }

    static Action bankDraft(Client client, FileStatus target, Source source, LocalDate date, BigDecimal amount,
                    String type, String currency, String securityKey, BigDecimal shares)
    {
        if (target == null || ImportedItemSupport.blank(target.accountId()) || date == null || amount.signum() == 0
                        || !BOOKING_TYPES.contains(type))
            return null;
        var account = ImportedItemSupport.account(client, target.accountId());
        if (!account.getCurrencyCode().equals(currency))
            return null;
        boolean outgoing = Set.of("WITHDRAWAL", "INTEREST_CHARGE", "TAXES", "FEES", "BUY").contains(type);
        if (outgoing != (amount.signum() < 0))
            return null;
        var security = securityKey == null || securityKey.isBlank() ? null : ReconciliationChanges.findSecurity(client, securityKey);
        boolean trade = "BUY".equals(type) || "SELL".equals(type);
        if (("DIVIDEND".equals(type) || trade) && security == null)
            return null;
        if (trade && (shares == null || shares.signum() <= 0 || ImportedItemSupport.blank(target.portfolioId())))
            return null;
        var draft = new BookingModel.Draft(type, date.atStartOfDay(), target.accountId(), trade ? target.portfolioId() : null,
                        security == null ? null : security.getUUID(), null, null, currency, amount.abs().toPlainString(),
                        null, trade ? shares.toPlainString() : null, null, null, null, null, null,
                        "Statement booking", null, null, null);
        return new Action(ActionType.CREATE, source, null, null, draft, null, null);
    }

    static boolean printsBookingType(String text, String type)
    {
        // A date and amount are evidence of the values, not of the booking type.
        String label = switch (type)
        {
            case "DEPOSIT" -> "einzahlung|überweisungseingang|eingehende überweisung|deposit|incoming transfer";
            case "WITHDRAWAL" -> "auszahlung|überweisungsausgang|ausgehende überweisung|withdrawal|outgoing transfer";
            case "INTEREST" -> "zinsgutschrift|interest payment";
            case "INTEREST_CHARGE" -> "sollzinsen|interest charge";
            case "TAXES" -> "steuerabzug|withholding tax";
            case "TAX_REFUND" -> "steuererstattung|tax refund";
            case "FEES" -> "gebühr|fee";
            case "FEES_REFUND" -> "gebührenerstattung|fee refund";
            case "DIVIDEND" -> "dividende|dividend";
            case "BUY" -> "kauf|buy";
            case "SELL" -> "verkauf|sell";
            default -> null;
        };
        if (label == null)
            return false;
        String normalized = text.toLowerCase(Locale.ROOT);
        if (Set.of("DEPOSIT", "WITHDRAWAL").contains(type)
                        && (ISIN.matcher(text).find() || normalized.matches(".*\\b(?:kauf|verkauf|buy|sell|dividende|dividend|zinsgutschrift)\\b.*")))
            return false;
        if ("FEES".equals(type) && normalized.matches(".*\\b(?:gebührenerstattung|fee refund)\\b.*"))
            return false;
        return normalized.matches(".*\\b(?:" + label + ")\\b.*");
    }

    private static BookingModel.Draft withAmount(BookingModel.Draft draft, long amount)
    {
        return new BookingModel.Draft(draft.type(), draft.dateTime(), draft.accountId(), draft.portfolioId(),
                        draft.securityId(), draft.targetAccountId(), draft.targetPortfolioId(), draft.currency(),
                        BigDecimal.valueOf(amount, Values.Amount.precision()).toPlainString(), draft.targetAmount(),
                        draft.shares(), draft.fees(), draft.taxes(), draft.forexCurrency(), draft.forexGross(), draft.exchangeRate(),
                        draft.note(), draft.exDate(), draft.units(), draft.targetUnits());
    }

    private static boolean sameIncome(AccountTransaction first, AccountTransaction second)
    {
        return first.getCrossEntry() == null && first.getType() == second.getType() && sameDateAndSecurity(first, second)
                        && first.getCurrencyCode().equals(second.getCurrencyCode());
    }

    private static boolean sameDateAndSecurity(AccountTransaction first, AccountTransaction second)
    {
        return first.getDateTime().toLocalDate().equals(second.getDateTime().toLocalDate())
                        && Objects.equals(first.getSecurity() == null ? null : first.getSecurity().getUUID(),
                                        second.getSecurity() == null ? null : second.getSecurity().getUUID());
    }

    static List<String> bankIds(String text)
    {
        if (text == null)
            return List.of();
        return java.util.stream.Stream.concat(BANK_ID.matcher(text).results().map(java.util.regex.MatchResult::group),
                        LABELLED_REFERENCE.matcher(text).results().map(match -> match.group(1)))
                        .map(id -> id.toLowerCase(Locale.ROOT)).distinct().toList();
    }

    static boolean hasExistingCashEvidence(Account account, AccountTransaction incoming, Set<LocalDate> dates,
                    java.time.LocalDateTime timestamp, String source)
    {
        var references = bankIds(source);
        if (references.isEmpty() && timestamp == null)
            return false;
        return account.getTransactions().stream().filter(tx -> tx.getCrossEntry() == null
                        && tx.getMonetaryAmount().equals(incoming.getMonetaryAmount())
                        && (tx.getType() == incoming.getType()
                                        || INCOME_CREDITS.contains(tx.getType()) && INCOME_CREDITS.contains(incoming.getType()))
                        && (dates.contains(tx.getDateTime().toLocalDate())
                                        && bankIds(tx.getNote()).stream().anyMatch(references::contains)
                                        || timestamp != null && tx.getType() == incoming.getType()
                                                        && timestamp.equals(tx.getDateTime())))
                        .limit(2).count() == 1;
    }

    private static Action remove(Transaction tx, Source source)
    {
        return new Action(ActionType.DELETE, source, tx.getUUID(), null, null, null, null);
    }

    private ReconciliationEvidence() {}
}
