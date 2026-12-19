package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.Security;

class PortfolioServiceTest
{
    @Test
    void mapsModelObjectsToDtos()
    {
        var client = new Client();
        client.setBaseCurrency("USD");

        var account = new Account("Checking");
        account.setCurrencyCode("USD");
        account.addTransaction(new AccountTransaction(LocalDateTime.now().minusDays(1), "USD", 12345, null,
                        AccountTransaction.Type.DEPOSIT));
        client.addAccount(account);

        var portfolio = new Portfolio("Brokerage");
        portfolio.setReferenceAccount(account);
        client.addPortfolio(portfolio);

        var security = new Security("Example", "US0000000001", "EXM", null);
        security.setWkn("ABC123");
        security.setCurrencyCode("USD");
        client.addSecurity(security);

        var service = new PortfolioService(client);

        assertThat(service.getClientInfo().baseCurrency()).isEqualTo("USD");
        assertThat(service.getClientInfo().accountCount()).isOne();

        var accountInfo = service.getAccounts().getFirst();
        assertThat(accountInfo.id()).isEqualTo(account.getUUID());
        assertThat(accountInfo.currentBalance()).isEqualByComparingTo(new BigDecimal("123.45"));

        var portfolioInfo = service.getPortfolios().getFirst();
        assertThat(portfolioInfo.id()).isEqualTo(portfolio.getUUID());
        assertThat(portfolioInfo.referenceAccountId()).isEqualTo(account.getUUID());
        assertThat(portfolioInfo.referenceAccountName()).isEqualTo("Checking");

        var securityInfo = service.getSecurities().getFirst();
        assertThat(securityInfo.id()).isEqualTo(security.getUUID());
        assertThat(securityInfo.isin()).isEqualTo("US0000000001");
        assertThat(securityInfo.wkn()).isEqualTo("ABC123");
        assertThat(securityInfo.tickerSymbol()).isEqualTo("EXM");
    }
}
