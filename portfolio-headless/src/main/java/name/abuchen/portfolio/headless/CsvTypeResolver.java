package name.abuchen.portfolio.headless;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;

/**
 * Narrow headless extension: PP's CSV enum format maps source strings/patterns,
 * but does not infer statement types from prose. This adapter only selects a
 * stable CSVTransactionExtractor.Type code; PP still extracts and validates it.
 */
final class CsvTypeResolver
{
    private static final Set<String> CODES = Set.of("BUY", "SELL", "DELIVERY_INBOUND", "DELIVERY_OUTBOUND",
                    "PORTFOLIO_TRANSFER_IN", "PORTFOLIO_TRANSFER_OUT", "DEPOSIT", "REMOVAL", "DIVIDENDS", "INTEREST",
                    "INTEREST_CHARGE", "FEES", "FEES_REFUND", "TAXES", "TAX_REFUND", "TRANSFER_IN", "TRANSFER_OUT");

    private CsvTypeResolver()
    {
    }

    static String automatic(String source, String text, String amount)
    {
        String value = normalize(source);
        if (CODES.contains(value))
            return value;
        if (isTaxAdjustment(value))
            return "TAX_REFUND";
        if (value.matches(".*(TAX.REFUND|STEUER.*ERSTATT).*"))
            return "TAX_REFUND";
        if (value.matches("(?:WERTPAPIER[E]?|SECURIT(?:Y|IES)|INVESTMENT[S]?)"))
        {
            String description = normalize(text);
            if (description.matches(".*\\b(?:STEUERERSTATTUNG|TAX REFUND)\\b.*"))
                return "TAX_REFUND";
            if (description.matches(".*\\b(?:STEUERBELASTUNG|STEUERABZUG|WITHHOLDING TAX|TAX DEBIT|TAX CHARGE)\\b.*"))
                return "TAXES";
        }
        if (value.matches(".*(FEE.*REFUND|GEBUHR.*ERSTATT|GEBUEHR.*ERSTATT).*"))
            return "FEES_REFUND";
        if (value.matches(".*(INTEREST.CHARGE|ZINSBELAST|SOLLZINS).*"))
            return "INTEREST_CHARGE";
        if (value.matches(".*(VERKAUF|SELL|SALE).*"))
            return "SELL";
        if (value.matches(".*(BUY|KAUF|SPARPLAN|PURCHASE|WERTPAPIER).*"))
            return "BUY";
        if (value.matches(".*(DIVIDEND|KUPON|ERTRAEGNIS|AUSSCHUTT|DISTRIBUTION).*"))
            return "DIVIDENDS";
        if (CsvTextIncome.isInterest(value, text))
            return "INTEREST";
        if (value.matches(".*(FEES?|GEBUHR|GEBUEHR|ENTGELT|PROVISION).*"))
            return "FEES";
        if (value.matches(".*(TAX|STEUER).*"))
            return "TAXES";
        if (value.equals("EINGANG") || value.matches(".*(GUTSCHRIFT|GEHALT|LOHN|RENTE|INBOUND|DEPOSIT).*"))
            return "DEPOSIT";
        if (value.equals("AUSGANG") || value.matches(".*(BELASTUNG|LASTSCHRIFT|WITHDRAW|OUTBOUND).*"))
            return "REMOVAL";
        if (value.matches(".*(TRANSFER|UBERTRAG|UBERWEISUNG).*"))
            return amount != null && (amount.strip().startsWith("-") || amount.strip().endsWith("-")) ? "REMOVAL" : "DEPOSIT";
        return null;
    }

    static boolean isTaxAdjustment(String value)
    {
        return normalize(value).matches(".*(TAX.OPTIM|TAX.ADJUST|STEUERKORREKTUR).*");
    }

    static String normalize(String value)
    {
        return Normalizer.normalize(value == null ? "" : value.strip(), Normalizer.Form.NFD)
                        .replaceAll("\\p{M}+", "").replace("ß", "ss").toUpperCase(Locale.ROOT);
    }

    static String label(String code, String fallback)
    {
        return switch (code)
        {
            case "TRANSFER_IN" -> "Cash transfer (inbound)";
            case "TRANSFER_OUT" -> "Cash transfer (outbound)";
            case "PORTFOLIO_TRANSFER_IN" -> "Portfolio transfer (inbound)";
            case "PORTFOLIO_TRANSFER_OUT" -> "Portfolio transfer (outbound)";
            default -> fallback;
        };
    }

    static String description(String code)
    {
        return switch (code)
        {
            case "BUY" -> "Buy securities: holdings increase and the reference account is debited.";
            case "SELL" -> "Sell securities: holdings decrease and the proceeds are credited to the reference account.";
            case "DELIVERY_INBOUND" -> "Securities enter the portfolio without a purchase or a corresponding cash debit.";
            case "DELIVERY_OUTBOUND" -> "Securities leave the portfolio without a sale or a corresponding cash credit.";
            case "DEPOSIT" -> "Money enters the account; security holdings do not change.";
            case "REMOVAL" -> "Money leaves the account; security holdings do not change.";
            case "DIVIDENDS" -> "Income from a security is credited to the account.";
            case "INTEREST" -> "Interest income is credited to the account.";
            case "INTEREST_CHARGE" -> "Interest expense is debited from the account.";
            case "FEES" -> "Fees are debited from the account.";
            case "FEES_REFUND" -> "Previously charged fees are credited back to the account.";
            case "TAXES" -> "Taxes are debited from the account.";
            case "TAX_REFUND" -> "A tax refund is credited to the account.";
            case "TRANSFER_IN", "TRANSFER_OUT" -> "Money moves between your own accounts; the two sides belong to one transfer.";
            case "PORTFOLIO_TRANSFER_IN", "PORTFOLIO_TRANSFER_OUT" -> "Securities move between your own portfolios without a purchase or sale.";
            default -> "";
        };
    }
}
