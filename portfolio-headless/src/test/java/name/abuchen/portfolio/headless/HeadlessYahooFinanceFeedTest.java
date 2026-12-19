package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.LocalDate;

import org.junit.jupiter.api.Test;

import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.money.Values;

class HeadlessYahooFinanceFeedTest
{
    private static final String RESPONSE = """
                    {"chart":{"result":[{"meta":{"currency":"EUR","exchangeTimezoneName":"Europe/Berlin"},
                    "timestamp":[1786057200,1786143600],"indicators":{"quote":[{
                    "close":[12.3456,13.5],"high":[12.5,13.75],"low":[12.0,13.0],"volume":[100,200]
                    }]}}],"error":null}}
                    """;

    @Test
    void currentAndHistoricalResponsesUsePortfolioPerformanceParserAndScaling() throws Exception
    {
        YahooFinanceSessionClient session = new YahooFinanceSessionClient((URI ignored) -> {
            return new YahooFinanceSessionClient.Response(200, RESPONSE);
        });
        var feed = new HeadlessYahooFinanceFeed(session);
        Security security = new Security("Test", null, "TEST.DE", null); //$NON-NLS-1$ //$NON-NLS-2$
        security.setCurrencyCode("EUR"); //$NON-NLS-1$

        var latest = feed.latest(security);
        var history = feed.historical(security, LocalDate.of(2026, 8, 6), LocalDate.of(2026, 8, 8));

        assertThat(latest.getValue()).isEqualTo(Values.Quote.factorize(13.5));
        assertThat(history).hasSize(2);
        assertThat(history.getFirst().getValue()).isEqualTo(Values.Quote.factorize(12.3456));
    }

    @Test
    void confirmsTheListingAndNormalizesLondonPricesQuotedInPence() throws Exception
    {
        String response = RESPONSE.replace("\"currency\":\"EUR\"", """
                        "currency":"GBp","symbol":"WORLD.L","longName":"World Fund","fullExchangeName":"London"
                        """);
        var feed = new HeadlessYahooFinanceFeed(new YahooFinanceSessionClient(
                        ignored -> new YahooFinanceSessionClient.Response(200, response)));
        var from = LocalDate.of(2026, 8, 6);
        var to = from.plusDays(2);
        var result = feed.historicalListing("WORLD.L", from, to);

        assertThat(result.listing()).isEqualTo(new MarketDataProviderGateway.Listing("WORLD.L", "World Fund",
                        "London", "GBP"));
        assertThat(result.prices().getLast().getValue()).isEqualTo(Values.Quote.factorize(0.135));
        assertThatThrownBy(() -> feed.historicalListing("OTHER.L", from, to))
                        .hasMessageContaining("did not confirm");
    }
}
