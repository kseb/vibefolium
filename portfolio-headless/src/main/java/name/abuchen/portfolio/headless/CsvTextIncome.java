package name.abuchen.portfolio.headless;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.regex.Pattern;

import name.abuchen.portfolio.headless.ApiDtos.CsvAmountSemantics;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Transaction;
import name.abuchen.portfolio.model.Transaction.Unit;
import name.abuchen.portfolio.money.CurrencyUnit;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;

/**
 * Narrow prose adapter: PP has no report-text inference API. PP money, units,
 * transaction types and downstream validation remain authoritative.
 */
final class CsvTextIncome
{
    private static final String NUMBER = "([+-]?[0-9][0-9.,]*[+-]?)(?![0-9.,A-Za-z%+-])";
    private static final String TAX_LABEL = "(?:Kapitalertragsteuer|Solidarit[aä]tszuschlag|Kirchensteuer|Steuerabzug|Steuern?"
                    + "|withholding tax|income tax|solidarity surcharge|tax(?:es)?)";
    private static final String FEE_LABEL = "(?:Geb(?:ü|ue|u)hr(?:en)?|Provision|Entgelt|fees?|commission)";
    private static final String MONEY = "\\s*:?\\s*" + NUMBER + "(?:\\s+([A-Z]{3})\\b)?";
    private static final Pattern TAX = Pattern.compile("(?i)\\b" + TAX_LABEL + MONEY);
    private static final Pattern TAX_MENTION = Pattern.compile("(?i)\\b" + TAX_LABEL + "\\b");
    private static final Pattern FEE = Pattern.compile("(?i)\\b" + FEE_LABEL + MONEY);
    private static final Pattern FEE_MENTION = Pattern.compile("(?i)\\b" + FEE_LABEL + "\\b");
    private static final Pattern GROSS = Pattern.compile(
                    "(?i)\\b(?:Zinsen f[üu]r Guthaben|Zinsertrag|gross interest|interest earned|Bruttobetrag|gross amount|Abr\\.Betrag\\s+Brutto)\\b" + MONEY
                    + "|\\bHabenzinsen\\b.{0,80}?" + NUMBER + "\\s+([A-Z]{3})\\b");

    private static final Pattern DIVIDEND_DETAILS = Pattern.compile(
                    "(?i)\\b(?:Depotbestand|Bestand|Holdings|Position)\\s*:\\s*"
                                    + "(?<shares>[0-9][0-9.,]*)\\s+"
                                    + "(?<issuer>\\p{L}[^:;|\\r\\n]{0,119}?)\\s+"
                                    + "(?<wkn>[A-Z0-9]{6})\\s+(?<currency>[A-Z]{3})\\s+"
                                    + "(?<perShare>[0-9][0-9.,]*)\\s+"
                                    + "(?:Abr\\.Betrag\\s+Brutto|Bruttobetrag|gross amount)\\b");

    record DividendDetails(String issuer, String wkn, int identifierStart, String currency, long shares,
                    long foreignGross)
    {
        boolean identifies(String candidateWkn)
        {
            return wkn.equalsIgnoreCase(candidateWkn);
        }
    }

    record Finding(CsvAmountSemantics semantics, Long gross, long fees, long taxes, String error)
    {
    }

    private CsvTextIncome()
    {
    }

    static boolean isInterest(String sourceType, String text)
    {
        return sourceType.matches(".*(INTEREST|ZINS).*")
                        || sourceType.matches("(?:KONTOABSCHLUSS|ABSCHLUSS|ABRECHNUNG|EINGANG|SETTLEMENT|ACCOUNT CLOSING|STATEMENT)")
                                        && text.toLowerCase(Locale.ROOT).matches(
                                                        "(?s).*\\b(habenzinsen|zinsen für guthaben|zinsertrag|interest earned|gross interest)\\b.*");
    }

    static DividendDetails dividendDetails(String text)
    {
        var match = DIVIDEND_DETAILS.matcher(text);
        if (!match.find())
            return null;
        String issuer = match.group("issuer").strip();
        String wkn = match.group("wkn").toUpperCase(Locale.ROOT);
        int identifierStart = match.start("wkn");
        String currency = match.group("currency").toUpperCase(Locale.ROOT);
        var shares = CsvImportService.parseDecimal(match.group("shares"));
        var perShare = CsvImportService.parseDecimal(match.group("perShare"));
        if (match.find() || CurrencyUnit.getInstance(currency) == null || shares == null || perShare == null
                        || shares.signum() <= 0 || perShare.signum() <= 0)
            return null;
        try
        {
            return new DividendDetails(issuer, wkn, identifierStart, currency,
                            shares.movePointRight(Values.Share.precision()).longValueExact(),
                            CsvImportService.minor(shares.multiply(perShare)
                                            .setScale(Values.Amount.precision(), RoundingMode.HALF_UP)));
        }
        catch (ArithmeticException e)
        {
            return null;
        }
    }

    /**
     * PP requires a gross-value FX unit for foreign-currency dividends. The
     * report supplies local gross and a foreign dividend per share, so record
     * the effective ratio of the supported gross amounts in PP's native unit.
     */
    static void applyDividendDetails(AccountTransaction transaction, DividendDetails details, Long gross)
    {
        var security = transaction.getSecurity();
        if (details == null || security == null || !details.identifies(security.getWkn()))
            return;
        if (transaction.getShares() != 0 && transaction.getShares() != details.shares())
            throw new IllegalArgumentException("Dividend shares conflict with the holdings stated in the CSV note");
        transaction.setShares(details.shares());
        String currency = transaction.getCurrencyCode();
        if (!currency.equals(details.currency()) && details.currency().equals(security.getCurrencyCode())
                        && gross != null && gross > 0 && details.foreignGross() > 0
                        && transaction.getUnit(Unit.Type.GROSS_VALUE).isEmpty())
        {
            var rate = BigDecimal.valueOf(gross).divide(BigDecimal.valueOf(details.foreignGross()), Values.MC);
            transaction.addUnit(new Unit(Unit.Type.GROSS_VALUE, Money.of(currency, gross),
                            Money.of(details.currency(), details.foreignGross()), rate));
        }
    }

    static Finding analyze(Transaction transaction, String text)
    {
        try
        {
            long tax = component(transaction, text, TAX, TAX_MENTION, Unit.Type.TAX);
            long fee = component(transaction, text, FEE, FEE_MENTION, Unit.Type.FEE);
            var grossMatcher = GROSS.matcher(text);
            Long gross = null;
            if (grossMatcher.find())
            {
                boolean direct = grossMatcher.group(1) != null;
                checkCurrency(transaction, grossMatcher.group(direct ? 2 : 4));
                gross = minor(grossMatcher.group(direct ? 1 : 3));
                if (grossMatcher.find())
                    throw new IllegalArgumentException("Multiple gross income amounts require review");
            }
            CsvAmountSemantics semantics = null;
            long charges = Math.addExact(tax, fee);
            if (gross != null && charges > 0)
            {
                if (gross == (isCashDebit(transaction) ? Math.subtractExact(transaction.getAmount(), charges)
                                : Math.addExact(transaction.getAmount(), charges)))
                    semantics = CsvAmountSemantics.AMOUNT_IS_FINAL;
                else if (gross == transaction.getAmount())
                    semantics = CsvAmountSemantics.AMOUNT_EXCLUDES_CHARGES;
                else
                    throw new IllegalArgumentException("Income gross amount, charges and CSV amount are inconsistent");
            }
            else if (gross != null && gross != transaction.getAmount())
                throw new IllegalArgumentException("Income gross amount and CSV amount are inconsistent");
            return new Finding(semantics, gross, fee, tax, null);
        }
        catch (IllegalArgumentException | ArithmeticException e)
        {
            return new Finding(null, null, 0, 0, e.getMessage());
        }
    }

    static boolean isCashDebit(Transaction transaction)
    {
        return transaction instanceof PortfolioTransaction portfolio ? portfolio.getType().isPurchase()
                        : transaction instanceof AccountTransaction account && account.getType().isDebit();
    }

    private static long component(Transaction transaction, String text, Pattern amounts,
                    Pattern mentions, Unit.Type type)
    {
        var matcher = amounts.matcher(text);
        long total = 0;
        int count = 0;
        while (matcher.find())
        {
            checkCurrency(transaction, matcher.group(2));
            total = Math.addExact(total, minor(matcher.group(1)));
            count++;
        }
        if (mentions.matcher(text).results().count() != count)
            throw new IllegalArgumentException("A labelled charge amount in the income text could not be read safely");
        long existing = transaction.getUnitSum(type).getAmount();
        if (existing != 0 && count > 0 && existing != total)
            throw new IllegalArgumentException("Text charge amount conflicts with the mapped charge amount");
        if (count > 0 && existing == 0 && total > 0)
            transaction.addUnit(new Unit(type, Money.of(transaction.getCurrencyCode(), total)));
        return count > 0 ? total : existing;
    }

    private static void checkCurrency(Transaction transaction, String currency)
    {
        if (transaction.getCurrencyCode() == null || currency != null
                        && !transaction.getCurrencyCode().equals(currency.toUpperCase(Locale.ROOT)))
            throw new IllegalArgumentException("Text charge currency differs from the transaction currency");
    }

    private static long minor(String value)
    {
        // PP CSV decimal parsing accepts a trailing minus; report texts also use a trailing plus.
        BigDecimal parsed = CsvImportService.parseDecimal(value.replaceAll("\\+$", ""));
        if (parsed == null)
            throw new IllegalArgumentException("A labelled income amount could not be read safely");
        return CsvImportService.minor(parsed.abs());
    }
}
