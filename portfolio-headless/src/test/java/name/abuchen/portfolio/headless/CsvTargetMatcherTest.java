package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Portfolio;

class CsvTargetMatcherTest
{
    @Test
    void matchesUserNamesAndUniqueReferencePortfolio()
    {
        var client = new Client();
        var account = new Account("Example Giro");
        client.addAccount(account);
        client.addAccount(new Account("Example Tagesgeld"));
        var portfolio = new Portfolio("Example Depot");
        portfolio.setReferenceAccount(account);
        client.addPortfolio(portfolio);
        var result = CsvTargetMatcher.detect(client, "example-giro-2026.csv", report(""));
        assertThat(result.accountId()).isEqualTo(account.getUUID());
        assertThat(result.portfolioId()).isEqualTo(portfolio.getUUID());
        assertThat(result.accountReason()).contains("filename");
    }

    @Test
    void leavesAmbiguousMatchesUnselected()
    {
        var client = new Client();
        client.addAccount(new Account("Example Giro"));
        client.addAccount(new Account("Example Tagesgeld"));
        assertThat(CsvTargetMatcher.detect(client, "example.csv", report("")).accountId()).isNull();
    }

    @Test
    void usesSavingsSubtypeAndUniqueBankPrefix()
    {
        var client = new Client();
        client.addAccount(new Account("Example Girokonto"));
        var savings = new Account("Example Tagesgeld PLUS-Konto");
        client.addAccount(savings);
        var second = new Account("Samplebank City");
        client.addAccount(second);
        assertThat(CsvTargetMatcher.detect(client, "example-tagesgeld.csv", report("")).accountId())
                        .isEqualTo(savings.getUUID());
        assertThat(CsvTargetMatcher.detect(client, "sample.csv", report("")).accountId())
                        .isEqualTo(second.getUUID());
    }

    @Test
    void usesSavingsProductInsteadOfTheSameProviderCheckingAccount()
    {
        var client = new Client();
        var checking = new Account("Example Girokonto");
        client.addAccount(checking);
        var portfolio = new Portfolio("Example Depot");
        portfolio.setReferenceAccount(checking);
        client.addPortfolio(portfolio);
        var statement = report("Umsätze Tagesgeld PLUS-Konto;Zeitraum: 01.11.2026 - 21.11.2026\n");

        assertThat(CsvTargetMatcher.detect(client, "example-tagesgeldplus.csv", statement).accountId()).isNull();
        assertThat(CsvTargetMatcher.detect(client, "example.csv", statement).accountId()).isNull();
        var savings = new Account("Example Tagesgeldkonto");
        client.addAccount(savings);
        assertThat(CsvTargetMatcher.detect(client, "example-tagesgeldplus.csv", statement).accountId())
                        .isEqualTo(savings.getUUID());
    }

    @Test
    void onlyUsesAccountIdentifiersFromStatementHeading()
    {
        var client = new Client();
        var account = new Account("Savings");
        account.setNote("IBAN: DE00000000000000000001");
        client.addAccount(account);
        var statement = report("Account;DE00000000000000000001\n");
        assertThat(CsvTargetMatcher.detect(client, "export.csv", statement).accountId()).isEqualTo(account.getUUID());
        var counterparty = AutomaticCsvAnalyzer.analyze("Date;Amount;Description\n2026-10-01;10;DE00000000000000000001\n", "UTF-8");
        assertThat(CsvTargetMatcher.detect(client, "export.csv", counterparty).accountId()).isNull();
    }

    private static AutomaticCsvAnalyzer.Result report(String heading)
    {
        return AutomaticCsvAnalyzer.analyze(heading + "Date;Amount;Description\n2026-10-01;10;Test\n", "UTF-8");
    }
}
