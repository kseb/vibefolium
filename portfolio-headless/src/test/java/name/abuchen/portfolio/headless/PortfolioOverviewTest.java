package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.SecurityPrice;
import name.abuchen.portfolio.money.CurrencyConverterImpl;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.snapshot.ClientSnapshot;

class PortfolioOverviewTest
{
    private static final LocalDate VALUATION_DATE = LocalDate.parse("2024-01-31");

    @Test
    void mapsCashMultipleHoldingsAndTotalsFromClientSnapshot()
    {
        var client = new Client();
        var account = addAccount(client, "Cash", "EUR", 100);
        var portfolio = new Portfolio("Brokerage");
        portfolio.setReferenceAccount(account);
        client.addPortfolio(portfolio);

        var first = addSecurity(client, "First", "EUR", 20);
        addTransaction(portfolio, first, PortfolioTransaction.Type.BUY, 2);

        var second = addSecurity(client, "Second", "EUR", 5);
        addTransaction(portfolio, second, PortfolioTransaction.Type.BUY, 3);

        var closed = addSecurity(client, "Closed", "EUR", 10);
        addTransaction(portfolio, closed, PortfolioTransaction.Type.BUY, 1);
        addTransaction(portfolio, closed, PortfolioTransaction.Type.SELL, 1);

        var service = new PortfolioService(client);
        var overview = service.getOverview(VALUATION_DATE);

        var converter = new CurrencyConverterImpl(new ExchangeRateProviderFactory(client), client.getBaseCurrency());
        var snapshot = ClientSnapshot.create(client, converter, VALUATION_DATE);

        assertThat(overview.totalCurrentValue())
                        .isEqualTo(PortfolioService.moneyValue(snapshot.getMonetaryAssets()));
        assertThat(overview.totalCurrentValue().amount()).isEqualByComparingTo("155.00");
        assertThat(overview.totalCashValue().amount()).isEqualByComparingTo("100.00");
        assertThat(overview.totalSecuritiesValue().amount()).isEqualByComparingTo("55.00");

        assertThat(overview.accounts()).hasSize(1);
        assertThat(overview.accounts().getFirst().currentBalance().amount()).isEqualByComparingTo("100.00");
        assertThat(overview.portfolios()).hasSize(1);
        assertThat(overview.portfolios().getFirst().currentValue().amount()).isEqualByComparingTo("55.00");

        assertThat(overview.holdings()).extracting(ApiDtos.Holding::name).containsExactlyInAnyOrder("First", "Second");
        assertThat(overview.holdings()).noneMatch(holding -> holding.name().equals("Closed"));

        var firstHolding = overview.holdings().stream().filter(holding -> holding.name().equals("First")).findFirst()
                        .orElseThrow();
        assertThat(firstHolding.totalShares()).isEqualByComparingTo("2.00000000");
        assertThat(firstHolding.latestPrice().amount()).isEqualByComparingTo("20.00000000");
        assertThat(firstHolding.priceDate()).isEqualTo(VALUATION_DATE.minusDays(1));
        assertThat(firstHolding.currentMarketValue().amount()).isEqualByComparingTo("40.00");
    }

    @Test
    void usesExistingExchangeRateInfrastructure()
    {
        var client = new Client();
        addAccount(client, "USD cash", "USD", 100);

        var exchangeRate = new Security("USD/EUR", null, null, null);
        exchangeRate.setCurrencyCode("USD");
        exchangeRate.setTargetCurrencyCode("EUR");
        exchangeRate.addPrice(
                        new SecurityPrice(VALUATION_DATE.minusDays(1), Values.Quote.factorize(0.8)));
        client.addSecurity(exchangeRate);

        var overview = new PortfolioService(client).getOverview(VALUATION_DATE);

        assertThat(overview.accounts().getFirst().currentBalance().amount()).isEqualByComparingTo("100.00");
        assertThat(overview.accounts().getFirst().valueInBaseCurrency().amount()).isEqualByComparingTo("80.00");
        assertThat(overview.totalCashValue().amount()).isEqualByComparingTo("80.00");
    }

    @Test
    void representsUnavailableConversionAsNull()
    {
        var client = new Client();
        addAccount(client, "Unknown currency", "ZZZ", 100);

        var overview = new PortfolioService(client).getOverview(VALUATION_DATE);

        assertThat(overview.accounts().getFirst().currentBalance().currency()).isEqualTo("ZZZ");
        assertThat(overview.accounts().getFirst().valueInBaseCurrency()).isNull();
        assertThat(overview.totalCashValue()).isNull();
        assertThat(overview.totalCurrentValue()).isNull();
    }

    @Test
    void convertsInternalMinorUnitsToDecimalMoneyDto()
    {
        var value = PortfolioService.moneyValue(Money.of("EUR", 12345));

        assertThat(value.amount()).isEqualTo(new BigDecimal("123.45"));
        assertThat(value.currency()).isEqualTo("EUR");
    }

    private static Account addAccount(Client client, String name, String currency, double amount)
    {
        var account = new Account(name);
        account.setCurrencyCode(currency);
        account.addTransaction(new AccountTransaction(VALUATION_DATE.minusDays(2).atStartOfDay(), currency,
                        Values.Amount.factorize(amount), null, AccountTransaction.Type.DEPOSIT));
        client.addAccount(account);
        return account;
    }

    private static Security addSecurity(Client client, String name, String currency, double price)
    {
        var security = new Security(name, null, name, null);
        security.setCurrencyCode(currency);
        security.addPrice(new SecurityPrice(VALUATION_DATE.minusDays(1), Values.Quote.factorize(price)));
        client.addSecurity(security);
        return security;
    }

    private static void addTransaction(Portfolio portfolio, Security security, PortfolioTransaction.Type type,
                    double shares)
    {
        portfolio.addTransaction(new PortfolioTransaction(LocalDateTime.of(2024, 1, 1, 0, 0),
                        security.getCurrencyCode(), Values.Amount.factorize(1), security,
                        Values.Share.factorize(shares), type, 0, 0));
    }
}
