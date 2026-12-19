package name.abuchen.portfolio.headless;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import name.abuchen.portfolio.model.LatestSecurityPrice;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.money.Values;

/** Explicit test-classpath launcher. Never packaged in the production application. */
public final class BrowserTestApplication
{
    public static void main(String[] args) throws Exception
    {
        if (args.length != 1)
            throw new IllegalArgumentException("Expected the isolated test output directory");
        Path output = Path.of(args[0]).toAbsolutePath();
        Files.createDirectories(output);
        BrowserTestFixtures.write(output);
        var application = new SpringApplication(PortfolioHeadless.class, TestServices.class);
        // Command-line arguments have priority over environment variables and application.properties.
        application.setDefaultProperties(Map.of("spring.main.banner-mode", "off"));
        application.run(
                        "--server.address=127.0.0.1", "--server.port=18080",
                        "--server.servlet.session.cookie.name=PORTFOLIO_E2E_SESSION",
                        "--spring.datasource.url=jdbc:postgresql://127.0.0.1:15432/portfolio_e2e",
                        "--spring.datasource.username=portfolio_e2e", "--spring.datasource.password=local-e2e-only",
                        "--spring.flyway.enabled=true", "--spring.datasource.hikari.connection-init-sql=SELECT 1",
                        "--portfolio.data-directory=" + output.resolve("config"),
                        "--portfolio.market-data.refresh-enabled=false", "--portfolio.classification.enabled=false",
                        "--portfolio.classification.refresh-enabled=false",
                        "--portfolio.access.pocket-id-api-key=local-directory-test-only",
                        "--spring.security.oauth2.client.provider.pocket-id.issuer-uri=http://localhost:11411",
                        "--spring.security.oauth2.client.registration.pocket-id.client-id=portfolio-e2e",
                        "--spring.security.oauth2.client.registration.pocket-id.client-secret=local-test-only",
                        "--spring.security.oauth2.client.registration.pocket-id.redirect-uri=http://127.0.0.1:14200/login/oauth2/code/pocket-id",
                        "--spring.security.oauth2.client.registration.pocket-id.scope=openid,profile,email");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestServices
    {
        @Bean
        @Primary
        MarketDataProviderGateway syntheticMarketData()
        {
            return new MarketDataProviderGateway()
            {
                @Override
                public CurrentQuote current(Security security, MarketDataDemandReason reason)
                {
                    return new CurrentQuote(quote(LocalDate.now()), "SYNTHETIC_E2E");
                }

                @Override
                public HistoricalQuotes historical(Security security, LocalDate from, LocalDate to,
                                MarketDataDemandReason reason)
                {
                    List<LatestSecurityPrice> prices = new ArrayList<>();
                    for (LocalDate date = from; !date.isAfter(to); date = date.plusDays(1))
                        prices.add(quote(date));
                    return new HistoricalQuotes(prices, "SYNTHETIC_E2E");
                }

                @Override
                public List<Listing> searchListings(String query)
                {
                    return List.of(new Listing("E2E-WORLD.DE", "Example World ETF", "Xetra", "EUR"),
                                    new Listing("E2E-WORLD.L", "Example World ETF", "London", "GBP"));
                }

                @Override
                public ListingHistory historicalListing(String symbol, LocalDate from, LocalDate to)
                {
                    var listing = new Listing(symbol, symbol.equals("EUNL.DE") ? "iShares Core MSCI World UCITS ETF (Acc)"
                                    : "Example World ETF", symbol.endsWith(".L") ? "London" : "Xetra",
                                    symbol.endsWith(".L") ? "GBP" : "EUR");
                    return new ListingHistory(listing, historical(null, from, to, null).prices(), "SYNTHETIC_E2E");
                }
            };
        }
    }

    // Synthetic market input, not a portfolio valuation or return calculation.
    static LatestSecurityPrice quote(LocalDate date)
    {
        return new LatestSecurityPrice(date, Values.Quote.factorize(100 + date.getDayOfYear() % 20));
    }
}
