package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.LatestSecurityPrice;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.money.Values;

class MarketDataReadIsolationTest
{
    private final UUID id = UUID.randomUUID();
    private final Client client = client();
    private final DatabasePortfolioRepository portfolios = mock(DatabasePortfolioRepository.class);
    private final MarketDataProviderGateway providers = mock(MarketDataProviderGateway.class);
    private final ArrayDeque<Runnable> jobs = new ArrayDeque<>();

    private MarketDataDemandService service()
    {
        var owned = new Workspace(id, UUID.randomUUID(), "Test", "USD", "DATABASE", null, 1, 1, null);
        var workspaces = mock(WorkspaceService.class);
        when(workspaces.getEntityForCurrentUser(id)).thenReturn(owned);
        var repository = mock(WorkspaceRepository.class);
        when(repository.findById(id)).thenReturn(Optional.of(owned));
        var reconstruction = mock(DatabaseClientReconstructionService.class);
        when(reconstruction.reconstructCurrent(id))
                        .thenReturn(new DatabaseClientReconstructionService.VersionedClient(1, client));
        when(portfolios.latestPriceObservations(id)).thenReturn(Map.of());
        var access = new DatabaseCsvWorkspaceAccess(workspaces, reconstruction, portfolios, null, null, repository);
        return new MarketDataDemandService(access, providers,
                        new MarketDataProperties(Duration.ofHours(2), Duration.ofHours(1), 2, Duration.ZERO,
                                        Duration.ofMinutes(1), Duration.ofMinutes(30)),
                        Clock.fixed(Instant.parse("2026-08-14T15:00:00Z"), ZoneOffset.UTC), jobs::add,
                        mock(QuoteMonitoring.class));
    }

    @Test
    void currentQuoteMutationStillUsesPpDuplicateAndCannotChangeTheSharedReadModel() throws Exception
    {
        when(providers.current(any(), any())).thenReturn(new MarketDataProviderGateway.CurrentQuote(
                        new LatestSecurityPrice(LocalDate.of(2026, 8, 14), Values.Quote.factorize(12)), "TEST"));
        var service = service();
        service.ensureCurrent(id);
        assertThat(client.getSecurities().getFirst().getLatest()).isNull();
        assertThat(client.getSecurities().getFirst().getPrices()).isEmpty();
        verify(portfolios).upsertLatestPrices(eq(id), eq(1L), argThat(updates -> updates.size() == 1),
                        any(), any(), eq("TEST"));
    }

    @Test
    void historicalBackgroundMutationNeverTouchesTheSharedReadModel() throws Exception
    {
        when(providers.historical(any(), any(), any(), any())).thenReturn(new MarketDataProviderGateway.HistoricalQuotes(
                        List.of(new LatestSecurityPrice(LocalDate.of(2025, 1, 1), Values.Quote.factorize(10)),
                                        new LatestSecurityPrice(LocalDate.of(2026, 8, 14), Values.Quote.factorize(12))), "TEST"));
        var service = service();
        assertThat(service.requestHistorical(id, LocalDate.of(2025, 1, 1), LocalDate.of(2026, 8, 14), null)).isTrue();
        verifyNoInteractions(providers);
        verify(portfolios, never()).classificationToken(any());
        jobs.remove().run();
        assertThat(client.getSecurities().getFirst().getPrices()).isEmpty();
        verify(portfolios).upsertHistoricalPrices(eq(id), eq(1L), argThat(updates -> updates.size() == 2), eq("TEST"));
        // A rejected revision must not suppress a retry against the unchanged source.
        assertThat(service.requestHistorical(id, LocalDate.of(2025, 1, 1), LocalDate.of(2026, 8, 14), null)).isTrue();
    }

    private static Client client()
    {
        var client = new Client();
        client.setBaseCurrency("USD");
        var account = new Account("Cash");
        account.setCurrencyCode("USD");
        client.addAccount(account);
        var portfolio = new Portfolio("Broker");
        portfolio.setReferenceAccount(account);
        client.addPortfolio(portfolio);
        var security = new Security("Test", "USD");
        security.setTickerSymbol("TEST");
        client.addSecurity(security);
        portfolio.addTransaction(new PortfolioTransaction(LocalDate.of(2025, 1, 1).atStartOfDay(), "USD",
                        Values.Amount.factorize(10), security, Values.Share.factorize(1),
                        PortfolioTransaction.Type.DELIVERY_INBOUND, 0, 0));
        return client;
    }
}
