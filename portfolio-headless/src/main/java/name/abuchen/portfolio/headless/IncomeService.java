package name.abuchen.portfolio.headless;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeMap;

import name.abuchen.portfolio.headless.ApiDtos.MoneyValue;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Transaction;
import name.abuchen.portfolio.money.CurrencyConverter;
import name.abuchen.portfolio.money.CurrencyConverterImpl;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.money.Money;

/**
 * Web-only grouping of public PP transaction amounts. Reference: desktop
 * PaymentsViewModel.updateWith, EARNINGS mode at cde4fd6d0. No UI dependency or
 * copied calculation.
 */
final class IncomeService
{
    record Totals(MoneyValue dividends, MoneyValue interest, MoneyValue interestCharges, MoneyValue total,
                    MoneyValue taxes, MoneyValue fees, boolean complete, int count) {
    }

    record Bucket(String key, String label, Totals totals) {
    }

    record Payment(String transactionId, String accountId, String accountName, String securityId, String securityName,
                    LocalDate date, String type, MoneyValue originalNet, MoneyValue originalGross, MoneyValue net,
                    MoneyValue gross, MoneyValue taxes, MoneyValue fees) {
    }

    record Report(long dataVersion, LocalDate from, LocalDate to, String baseCurrency, boolean gross, Totals totals,
                    List<Bucket> months, List<Bucket> years, List<Bucket> vehicles, List<Payment> payments,
                    List<String> warnings) {
    }

    static Report calculate(Client client, long version, LocalDate from, LocalDate to, boolean gross, String accountId,
                    String securityId, String type)
    {
        if (from == null)
            from = LocalDate.now().withDayOfYear(1);
        if (to == null)
            to = LocalDate.now();
        if (from.isAfter(to))
            throw new IllegalArgumentException("Start must not be after end");
        if (accountId != null && client.getAccounts().stream().noneMatch(a -> a.getUUID().equals(accountId)))
            throw new ResourceNotFoundException("Account not found");
        if (securityId != null && client.getSecurities().stream().noneMatch(s -> s.getUUID().equals(securityId)))
            throw new ResourceNotFoundException("Security not found");
        if (type != null && !List.of("DIVIDEND", "INTEREST", "INTEREST_CHARGE").contains(type))
            throw new IllegalArgumentException("Unknown income type");
        CurrencyConverter converter = new CurrencyConverterImpl(new ExchangeRateProviderFactory(client),
                        client.getBaseCurrency());
        var payments = new ArrayList<Payment>();
        var warnings = new ArrayList<String>();
        var financial = new PortfolioService(client);
        for (var account : client.getAccounts())
        {
            if (accountId != null && !account.getUUID().equals(accountId))
                continue;
            for (var tx : account.getTransactions())
            {
                String kind = switch (tx.getType())
                {
                    case DIVIDENDS -> "DIVIDEND";
                    case INTEREST -> "INTEREST";
                    case INTEREST_CHARGE -> "INTEREST_CHARGE";
                    default -> null;
                };
                var date = tx.getDateTime().toLocalDate();
                var security = tx.getSecurity();
                if (kind == null || date.isBefore(from) || date.isAfter(to) || type != null && !type.equals(kind)
                                || securityId != null && (security == null || !securityId.equals(security.getUUID())))
                    continue;
                MoneyValue net = null, grossValue = null, taxes = null, fees = null;
                try
                {
                    if (!financial.canConvert(tx.getMonetaryAmount(), date)
                                    || !financial.canConvert(tx.getGrossValue(), date)
                                    || !financial.canConvert(tx.getUnitSum(Transaction.Unit.Type.TAX), date)
                                    || !financial.canConvert(tx.getUnitSum(Transaction.Unit.Type.FEE), date))
                        throw new IllegalArgumentException("Missing exchange rate");
                    net = signed(tx.getMonetaryAmount().with(converter.at(tx.getDateTime())), tx);
                    grossValue = signed(tx.getGrossValue().with(converter.at(tx.getDateTime())), tx);
                    taxes = PortfolioService.moneyValue(
                                    tx.getUnitSum(Transaction.Unit.Type.TAX).with(converter.at(tx.getDateTime())));
                    fees = PortfolioService.moneyValue(
                                    tx.getUnitSum(Transaction.Unit.Type.FEE).with(converter.at(tx.getDateTime())));
                }
                catch (RuntimeException e)
                {
                    net = null;
                    grossValue = null;
                    taxes = null;
                    fees = null;
                    warnings.add("Currency conversion unavailable for " + tx.getUUID());
                }
                payments.add(new Payment(tx.getUUID(), account.getUUID(), account.getName(),
                                security == null ? null : security.getUUID(),
                                security == null ? null : security.getName(), date, kind,
                                signed(tx.getMonetaryAmount(), tx), signed(tx.getGrossValue(), tx), net, grossValue,
                                taxes, fees));
            }
        }
        payments.sort(Comparator.comparing(Payment::date).reversed().thenComparing(Payment::transactionId));
        String currency = client.getBaseCurrency();
        var months = group(payments, p -> p.date().toString().substring(0, 7), p -> p.date().toString().substring(0, 7),
                        currency, gross);
        var years = group(payments, p -> Integer.toString(p.date().getYear()),
                        p -> Integer.toString(p.date().getYear()), currency, gross);
        var vehicles = group(payments,
                        p -> p.securityId() == null ? "account:" + p.accountId() : "security:" + p.securityId(),
                        p -> p.securityName() == null ? p.accountName() : p.securityName(), currency, gross);
        return new Report(version, from, to, currency, gross, totals(payments, currency, gross), months, years,
                        vehicles, List.copyOf(payments), List.copyOf(warnings));
    }

    private static MoneyValue signed(Money amount, AccountTransaction transaction)
    {
        return PortfolioService.moneyValue(transaction.getType().isDebit() ? amount.multiply(-1) : amount);
    }

    private static List<Bucket> group(List<Payment> payments, java.util.function.Function<Payment, String> key,
                    java.util.function.Function<Payment, String> label, String currency, boolean gross)
    {
        var groups = new TreeMap<String, List<Payment>>();
        payments.forEach(p -> groups.computeIfAbsent(key.apply(p), ignored -> new ArrayList<>()).add(p));
        return groups.entrySet().stream().map(e -> new Bucket(e.getKey(), label.apply(e.getValue().getFirst()),
                        totals(e.getValue(), currency, gross))).toList();
    }

    private static Totals totals(List<Payment> payments, String currency, boolean gross)
    {
        if (payments.stream().anyMatch(p -> p.net() == null || p.gross() == null))
            return new Totals(null, null, null, null, null, null, false, payments.size());
        return new Totals(sum(payments, currency, gross, "DIVIDEND"), sum(payments, currency, gross, "INTEREST"),
                        sum(payments, currency, gross, "INTEREST_CHARGE"), sum(payments, currency, gross, null),
                        add(payments.stream().map(Payment::taxes).toList(), currency),
                        add(payments.stream().map(Payment::fees).toList(), currency), true, payments.size());
    }

    private static MoneyValue sum(List<Payment> payments, String currency, boolean gross, String kind)
    {
        return add(payments.stream().filter(p -> kind == null || kind.equals(p.type()))
                        .map(p -> gross ? p.gross() : p.net()).toList(), currency);
    }

    private static MoneyValue add(List<MoneyValue> values, String currency)
    {
        // PP Money retains checked integer precision and currency invariants
        // when grouping.
        Money total = Money.of(currency, 0);
        for (var value : values)
            total = total.add(Money.of(currency, value.amount()
                            .movePointRight(name.abuchen.portfolio.money.Values.Money.precision()).longValueExact()));
        return PortfolioService.moneyValue(total);
    }
}
