package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import name.abuchen.portfolio.headless.ExternalBenchmarkService.Status;
import name.abuchen.portfolio.headless.MarketDataProviderGateway.Listing;
import name.abuchen.portfolio.headless.MarketDataProviderGateway.ListingHistory;
import name.abuchen.portfolio.model.LatestSecurityPrice;

@SpringBootTest
@Import(OidcTestConfiguration.class)
class ExternalBenchmarkIntegrationTest extends PostgresIntegrationTest
{
    @Autowired private ExternalBenchmarkRepository repository;

    private static final LocalDate FROM = LocalDate.of(2020, 1, 1);
    private static final LocalDate LISTED = LocalDate.of(2021, 2, 1);
    private static final LocalDate END = LocalDate.of(2025, 12, 31);
    private final MarketDataProviderGateway provider = mock(MarketDataProviderGateway.class);
    private final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
    private final Clock clock = Clock.fixed(Instant.parse("2026-01-15T12:00:00Z"), ZoneOffset.UTC);

    @Test
    void coalescesRequestsAndPersistsCoverageEvenWhenTheListingStartsLater() throws Exception
    {
        String symbol = "CACHE-TEST.DE";
        var listing = new Listing(symbol, "External Fund", "Xetra", "EUR");
        when(provider.historicalListing(symbol, FROM, END)).thenReturn(new ListingHistory(listing,
                        List.of(new LatestSecurityPrice(LISTED, 100L), new LatestSecurityPrice(END, 200L)), "test"));
        var service = service();
        assertThat(service.request(symbol, FROM, END).refreshing()).isTrue();
        assertThat(service.request(symbol, FROM.plusMonths(1), END).refreshing()).isTrue();
        assertThat(jobs).hasSize(1);
        jobs.remove().run();

        // A new service has no in-memory knowledge of coverage or the prices.
        var cached = service().request(symbol, FROM, END);
        assertThat(cached.marketData().firstQuoteDate()).isEqualTo(LISTED);
        assertThat(cached.marketData().status()).isEqualTo(Status.READY);
        assertThat(cached.security().getPrices()).hasSize(2);
        var beforeListing = service().request(symbol, FROM, LISTED.minusDays(1));
        assertThat(beforeListing.marketData().status()).isEqualTo(Status.NO_HISTORY);
        assertThat(beforeListing.marketData().firstQuoteDate()).isEqualTo(LISTED);
        assertThat(jobs).isEmpty();
        verify(provider, times(1)).historicalListing(symbol, FROM, END);

        var next = END.plusDays(2);
        when(provider.historicalListing(symbol, END.plusDays(1), next)).thenReturn(new ListingHistory(listing,
                        List.of(new LatestSecurityPrice(next, 250L)), "test"));
        assertThat(service.request(symbol, FROM, next).refreshing()).isTrue();
        jobs.remove().run();
        var extended = service.request(symbol, FROM, next);
        assertThat(extended.revision()).isGreaterThan(cached.revision());
        assertThat(extended.security().getPrices()).hasSize(3);
        assertThat(jobs).isEmpty();
    }

    @Test
    void exposesAnUnavailableProviderAndStopsRetryingOnEveryPoll() throws Exception
    {
        String symbol = "OFFLINE-TEST.DE";
        when(provider.historicalListing(symbol, FROM, END)).thenThrow(new IOException("Provider offline"));
        var service = service();
        assertThat(service.request(symbol, FROM, END).refreshing()).isTrue();
        jobs.remove().run();
        var unavailable = service.request(symbol, FROM, END);
        assertThat(unavailable.marketData().status()).isEqualTo(Status.UNAVAILABLE);
        assertThat(unavailable.security().getPrices()).isEmpty();
        assertThat(jobs).isEmpty();
        assertThat(repository.coverage(symbol)).isNull();
    }

    private ExternalBenchmarkService service()
    {
        return new ExternalBenchmarkService(repository, provider, Duration.ofHours(2), clock, jobs::add);
    }
}
