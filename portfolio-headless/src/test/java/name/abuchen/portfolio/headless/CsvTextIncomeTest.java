package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import name.abuchen.portfolio.headless.ApiDtos.CsvAmountSemantics;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Transaction.Unit;
import name.abuchen.portfolio.money.Money;

class CsvTextIncomeTest
{
    @ParameterizedTest
    @CsvSource({"1005,251,13,741", "851,213,11,627", "719,180,9,530", "737,184,10,543", "350,88,4,258"})
    void readsStatementAmountsWithoutCurrencyAndIgnoresRepeatedTotals(long gross, long tax, long soli, long net)
    {
        var transaction = income(net);
        String text = "Kontostand 4.019,58 + Zinsen für Guthaben " + decimal(gross)
                        + "+ 1,0000 v.H. Haben-Zins bis 30.09.2026 Kapitalertragsteuer " + decimal(tax)
                        + "- Solidaritätszuschlag " + decimal(soli) + "- 2,64- 2,64- Abrechnung 7,41+";
        var result = CsvTextIncome.analyze(transaction, text);
        assertThat(result.error()).isNull();
        assertThat(result.semantics()).isEqualTo(CsvAmountSemantics.AMOUNT_IS_FINAL);
        assertThat(result.taxes()).isEqualTo(tax + soli);
        assertThat(CsvTextIncome.analyze(transaction, text)).isEqualTo(result);
        assertThat(transaction.getUnits().count()).isOne();
    }

    @ParameterizedTest
    @CsvSource({"429,79,350", "646,80,566"})
    void readsCouponTaxWithTrailingMinus(long gross, long tax, long net)
    {
        var result = CsvTextIncome.analyze(income(net), "Abr.Betrag Brutto " + decimal(gross)
                        + " EUR Steuerabzug " + decimal(tax) + "- EUR");
        assertThat(result.error()).isNull();
        assertThat(result.semantics()).isEqualTo(CsvAmountSemantics.AMOUNT_IS_FINAL);
    }

    @Test
    void reconcilesFeesAndMappedTaxesWithoutDoubleCounting()
    {
        var transaction = income(900);
        transaction.addUnit(new Unit(Unit.Type.TAX, Money.of("EUR", 75)));
        var result = CsvTextIncome.analyze(transaction,
                        "Bruttobetrag 10,00 EUR Kapitalertragsteuer 0,75 EUR Gebühren 0,25 EUR");
        assertThat(result.error()).isNull();
        assertThat(result.fees()).isEqualTo(25);
        assertThat(result.taxes()).isEqualTo(75);
        assertThat(transaction.getUnits().count()).isEqualTo(2);
        assertThat(CsvTextIncome.analyze(transaction, "Steuerabzug 0,76 EUR").error()).contains("conflicts");
    }

    @Test
    void detectsPreChargeAmountsAndRejectsInconsistentOrUnreadableLabels()
    {
        assertThat(CsvTextIncome.analyze(income(1000), "Bruttobetrag 10,00 EUR Steuerabzug 1,00 EUR").semantics())
                        .isEqualTo(CsvAmountSemantics.AMOUNT_EXCLUDES_CHARGES);
        for (String text : new String[] { "Steuerabzug unknown EUR", "Steuerabzug 1,00 USD", "Steuerabzug 1,00USD", "Steuerabzug 1,00%",
                        "Bruttobetrag 12,00 EUR Steuerabzug 1,00 EUR" })
            assertThat(CsvTextIncome.analyze(income(900), text).error()).isNotNull();
        var unknownCurrency = income(1000);
        unknownCurrency.setCurrencyCode(null);
        assertThat(CsvTextIncome.analyze(unknownCurrency, "Steuerabzug 1,00-").error()).isNotNull();
    }

    @Test
    void doesNotInterpretTransfersAndZeroSettlementsAsIncome()
    {
        assertThat(CsvTextIncome.isInterest("EINGANG", "Zinsen für Guthaben 10,05+")).isTrue();
        assertThat(CsvTextIncome.isInterest("TRANSFER", "Zinsen für Guthaben 10,05+")).isFalse();
        assertThat(CsvTextIncome.isInterest("EINGANG", "Sollzinssätze 7,91 v.H. Abrechnung 0,00+")).isFalse();
    }

    @Test
    void readsExplicitPurchaseFeesWithPPCashDirection()
    {
        var transaction = new name.abuchen.portfolio.model.PortfolioTransaction();
        transaction.setType(name.abuchen.portfolio.model.PortfolioTransaction.Type.BUY);
        transaction.setCurrencyCode("EUR");
        transaction.setAmount(10100);
        var finding = CsvTextIncome.analyze(transaction, "Bruttobetrag 100,00 EUR Gebühr 1,00 EUR");
        assertThat(finding.error()).isNull();
        assertThat(finding.semantics()).isEqualTo(CsvAmountSemantics.AMOUNT_IS_FINAL);
        assertThat(finding.fees()).isEqualTo(100);
    }

    private static AccountTransaction income(long amount)
    {
        var transaction = new AccountTransaction(AccountTransaction.Type.INTEREST);
        transaction.setCurrencyCode("EUR");
        transaction.setAmount(amount);
        return transaction;
    }

    private static String decimal(long amount)
    {
        return String.format(java.util.Locale.GERMANY, "%.2f", amount / 100.0);
    }
}
