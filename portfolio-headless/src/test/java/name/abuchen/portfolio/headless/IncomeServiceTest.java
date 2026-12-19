package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import name.abuchen.portfolio.model.*;
import name.abuchen.portfolio.money.Money;

class IncomeServiceTest
{
    @Test
    void usesPpNetGrossAndDebitSemanticsAndGroupsAcrossYearBoundaries()
    {
        var client = new Client();
        client.setBaseCurrency("EUR");
        var account = new Account("Cash");
        account.setCurrencyCode("EUR");
        client.addAccount(account);
        var security = new Security("Fund", "EUR");
        client.addSecurity(security);
        var dividend = new AccountTransaction(LocalDateTime.of(2024, 12, 31, 12, 0), "EUR", 800, security,
                        AccountTransaction.Type.DIVIDENDS);
        dividend.addUnit(new Transaction.Unit(Transaction.Unit.Type.TAX, Money.of("EUR", 150)));
        dividend.addUnit(new Transaction.Unit(Transaction.Unit.Type.FEE, Money.of("EUR", 50)));
        account.addTransaction(dividend);
        account.addTransaction(new AccountTransaction(LocalDateTime.of(2025, 1, 1, 12, 0), "EUR", 200, null,
                        AccountTransaction.Type.INTEREST));
        account.addTransaction(new AccountTransaction(LocalDateTime.of(2025, 1, 2, 12, 0), "EUR", 100, null,
                        AccountTransaction.Type.INTEREST_CHARGE));
        account.addTransaction(new AccountTransaction(LocalDateTime.of(2025, 1, 3, 12, 0), "EUR", 3000, null,
                        AccountTransaction.Type.TAXES));
        var net = IncomeService.calculate(client, 7, LocalDate.of(2024, 1, 1), LocalDate.of(2025, 12, 31), false, null,
                        null, null);
        assertThat(net.totals().count()).isEqualTo(3);
        assertThat(net.totals().dividends()).isEqualTo(PortfolioService.moneyValue(dividend.getMonetaryAmount()));
        assertThat(net.totals().interestCharges().amount()).isEqualByComparingTo("-1");
        assertThat(net.totals().total().amount()).isEqualByComparingTo("9");
        assertThat(net.years()).extracting(IncomeService.Bucket::key).containsExactly("2024", "2025");
        var gross = IncomeService.calculate(client, 7, net.from(), net.to(), true, null, security.getUUID(),
                        "DIVIDEND");
        assertThat(gross.totals().total()).isEqualTo(PortfolioService.moneyValue(dividend.getGrossValue()));
        assertThat(gross.totals().taxes().amount()).isEqualByComparingTo("1.5");
    }

    @Test
    void missingFxNeverUsesPpOneToOneFallbackAsAnAuthoritativeTotal()
    {
        var client = new Client();
        client.setBaseCurrency("EUR");
        var account = new Account("Unknown currency");
        account.setCurrencyCode("ZZZ");
        client.addAccount(account);
        account.addTransaction(new AccountTransaction(LocalDateTime.of(2025, 1, 1, 0, 0), "ZZZ", 100, null,
                        AccountTransaction.Type.INTEREST));
        var report = IncomeService.calculate(client, 0, LocalDate.of(2025, 1, 1), LocalDate.of(2025, 12, 31), false,
                        null, null, null);
        assertThat(report.totals().complete()).isFalse();
        assertThat(report.totals().total()).isNull();
        assertThat(report.warnings()).hasSize(1);
        assertThat(report.payments().getFirst().originalNet().currency()).isEqualTo("ZZZ");
    }

    @Test
    void emptyRangeHasZeroCompleteTotalsAndInvalidFiltersAreRejected()
    {
        var client = new Client();
        client.setBaseCurrency("EUR");
        assertThat(IncomeService.calculate(client, 0, null, null, false, null, null, null).totals().total().amount())
                        .isZero();
        assertThatThrownBy(() -> IncomeService.calculate(client, 0, LocalDate.of(2025, 2, 1), LocalDate.of(2025, 1, 1),
                        false, null, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> IncomeService.calculate(client, 0, null, null, false, "foreign-account", null, null))
                        .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void foreignAmountsAndAttachedCostsUsePublicPpConversionAtEachBookingDate()
    {
        var client = new Client();
        client.setBaseCurrency("EUR");
        var account = new Account("USD cash");
        account.setCurrencyCode("USD");
        client.addAccount(account);
        var rates = new Security("USD/EUR", "USD");
        rates.setTargetCurrencyCode("EUR");
        rates.addPrice(new SecurityPrice(LocalDate.of(2025, 1, 1),
                        name.abuchen.portfolio.money.Values.Quote.factorize(0.5)));
        rates.addPrice(new SecurityPrice(LocalDate.of(2025, 1, 2),
                        name.abuchen.portfolio.money.Values.Quote.factorize(0.6)));
        client.addSecurity(rates);
        for (int day : List.of(1, 2))
        {
            var tx = new AccountTransaction(LocalDateTime.of(2025, 1, day, 12, 0), "USD", 10000, null,
                            AccountTransaction.Type.INTEREST);
            tx.addUnit(new Transaction.Unit(Transaction.Unit.Type.TAX, Money.of("USD", 2000)));
            account.addTransaction(tx);
        }
        var report = IncomeService.calculate(client, 0, LocalDate.of(2025, 1, 1), LocalDate.of(2025, 1, 2), true, null,
                        null, null);
        var converter = new name.abuchen.portfolio.money.CurrencyConverterImpl(
                        new name.abuchen.portfolio.money.ExchangeRateProviderFactory(client), "EUR");
        for (var payment : report.payments())
        {
            var tx = account.getTransactions().stream().filter(t -> t.getUUID().equals(payment.transactionId()))
                            .findFirst().orElseThrow();
            assertThat(payment.gross()).isEqualTo(
                            PortfolioService.moneyValue(tx.getGrossValue().with(converter.at(tx.getDateTime()))));
            assertThat(payment.originalNet().currency()).isEqualTo("USD");
        }
        assertThat(report.totals().complete()).isTrue();
        assertThat(report.totals().total().amount()).isEqualByComparingTo("132");
        assertThat(report.totals().taxes().amount()).isEqualByComparingTo("22");
    }
}
