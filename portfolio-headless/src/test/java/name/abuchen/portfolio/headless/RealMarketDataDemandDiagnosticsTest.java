package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.LatestSecurityPrice;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.money.Values;

class RealMarketDataDemandDiagnosticsTest
{
    @Test
    @EnabledIfSystemProperty(named = "portfolio.real-market-data-file", matches = ".+")
    void reportsRepresentativeDemandAgainstDisposableRealPortfolio() throws Exception
    {
        File source = new File(System.getProperty("portfolio.real-market-data-file")); //$NON-NLS-1$
        assertThat(source).isFile();
        Client client = name.abuchen.portfolio.model.ClientFactory.load(source, null, new NullProgressMonitor());
        UUID workspaceId = UUID.randomUUID();
        MutableClock clock = new MutableClock(Instant.parse("2026-08-14T08:00:00Z")); //$NON-NLS-1$
        var workspaces = new DiagnosticWorkspaces(workspaceId, client);
        var provider = new DiagnosticProvider(clock);
        var properties = new MarketDataProperties(Duration.ofHours(2), Duration.ofHours(1), 2, Duration.ZERO,
                        Duration.ofMinutes(1), Duration.ofMinutes(30));
        var service = new MarketDataDemandService(workspaces, provider, properties, clock, Runnable::run,
                        new QuoteMonitoring(new io.micrometer.core.instrument.simple.SimpleMeterRegistry(), clock));

        service.ensureCurrent(workspaceId); // Overview
        clock.advance(Duration.ofMinutes(30));
        service.ensureCurrent(workspaceId); // Overview +30m
        clock.advance(Duration.ofMinutes(60));
        service.ensureCurrent(workspaceId); // Overview +90m
        clock.advance(Duration.ofMinutes(31));
        service.ensureCurrent(workspaceId); // Overview >2h
        // Transactions intentionally does not call market data.

        LocalDate today = LocalDate.now(clock);
        String openedSecurity = client.getSecurities().stream().filter(security -> !security.getTransactions(client).isEmpty())
                        .findFirst().orElseThrow().getUUID();
        service.ensureHistorical(workspaceId, today.minusYears(1), today,
                        MarketDataDemandReason.SECURITY_CHART_RANGE_MISSING, Set.of(openedSecurity));
        service.ensureHistorical(workspaceId, LocalDate.of(today.getYear(), 1, 1).minusDays(1), today,
                        MarketDataDemandReason.HISTORICAL_RANGE_MISSING);
        service.ensureHistorical(workspaceId, today.minusYears(1), today,
                        MarketDataDemandReason.HISTORICAL_RANGE_MISSING);
        LocalDate earliest = client.getAllTransactions().stream()
                        .map(pair -> pair.getTransaction().getDateTime().toLocalDate()).min(LocalDate::compareTo)
                        .orElse(today.minusYears(1));
        service.ensureHistorical(workspaceId, earliest, today, MarketDataDemandReason.HISTORICAL_RANGE_MISSING);

        var diagnostics = service.diagnostics();
        System.out.printf("REAL_MARKET_DATA_DIAGNOSTICS yahoo=%d reasons=%s avoided=%d coalesced=%d " //$NON-NLS-1$
                        + "nonHeldSkipped=%d held=%d securities=%d%n", diagnostics.yahooCalls(), //$NON-NLS-1$
                        diagnostics.callsByReason(), diagnostics.freshRequestsAvoided(),
                        diagnostics.coalescedRequests(), diagnostics.nonHeldSecuritiesSkipped(),
                        workspaces.lastRelevantCount, client.getSecurities().size());

        assertThat(provider.calls).isEqualTo(diagnostics.yahooCalls());
        assertThat(diagnostics.freshRequestsAvoided()).isPositive();
        assertThat(diagnostics.nonHeldSecuritiesSkipped()).isPositive();
    }

    private static final class MutableClock extends Clock
    {
        private Instant instant;
        MutableClock(Instant instant) { this.instant = instant; }
        void advance(Duration duration) { instant = instant.plus(duration); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return instant; }
    }

    private static final class DiagnosticProvider implements MarketDataProviderGateway
    {
        private final Clock clock;
        private long calls;
        DiagnosticProvider(Clock clock) { this.clock = clock; }

        @Override
        public CurrentQuote current(Security security, MarketDataDemandReason reason)
        {
            calls++;
            long value = security.getSecurityPrice(LocalDate.now(clock)).getValue();
            if (value <= 0)
                value = Values.Quote.factorize(1);
            return new CurrentQuote(new LatestSecurityPrice(LocalDate.now(clock), value), "YAHOO"); //$NON-NLS-1$
        }

        @Override
        public HistoricalQuotes historical(Security security, LocalDate from, LocalDate to,
                        MarketDataDemandReason reason)
        {
            calls++;
            long value = security.getSecurityPrice(to).getValue();
            if (value <= 0)
                value = Values.Quote.factorize(1);
            return new HistoricalQuotes(List.of(new LatestSecurityPrice(from, value),
                            new LatestSecurityPrice(to, value)), "YAHOO"); //$NON-NLS-1$
        }
    }

    private static final class DiagnosticWorkspaces extends DatabaseCsvWorkspaceAccess
    {
        private final Snapshot snapshot;
        private Map<String, DatabasePortfolioRepository.PriceObservation> observations = new HashMap<>();
        private int lastRelevantCount;

        DiagnosticWorkspaces(UUID workspaceId, Client client)
        {
            super(null, null, null, null, null);
            snapshot = new Snapshot(workspaceId, 1, null, client);
            client.getSecurities().forEach(security -> {
                var price = security.getSecurityPrice(LocalDate.parse("2026-08-14")); //$NON-NLS-1$
                if (price.getValue() > 0)
                    observations.put(security.getUUID(), new DatabasePortfolioRepository.PriceObservation(
                                    security.getUUID(), price.getDate(), null, null, "HISTORICAL")); //$NON-NLS-1$
            });
        }

        @Override Map<String, QuoteRefreshPause> quoteRefreshPauses(UUID workspaceId) { return Map.of(); }

        @Override Snapshot snapshot(String workspaceId) { return snapshot; }
        @Override Snapshot inspectMarketData(UUID workspaceId) { return snapshot; }
        @Override Snapshot inspectMarketDataForBackground(UUID workspaceId) { return snapshot; }
        @Override Snapshot snapshotForBackground(UUID workspaceId) { return snapshot; }
        @Override Map<String, DatabasePortfolioRepository.PriceObservation> latestPriceObservations(Snapshot ignored)
        { return Map.copyOf(observations); }
        @Override boolean commitLatestMarketData(Snapshot ignored,
                        java.util.Collection<DatabasePortfolioRepository.LatestPriceUpdate> updates,
                        java.util.Collection<String> ids, Instant observedAt, String provider)
        {
            lastRelevantCount = Math.max(lastRelevantCount, ids.size());
            for (String id : ids)
            {
                Security security = ignored.client().getSecurities().stream().filter(item -> item.getUUID().equals(id))
                                .findFirst().orElseThrow();
                observations.put(id, new DatabasePortfolioRepository.PriceObservation(id,
                                security.getSecurityPrice(observedAt.atZone(ZoneOffset.UTC).toLocalDate()).getDate(),
                                observedAt, provider, "LATEST")); //$NON-NLS-1$
            }
            return !updates.isEmpty();
        }
        @Override boolean commitHistoricalMarketData(Snapshot ignored,
                        java.util.Collection<DatabasePortfolioRepository.HistoricalPriceUpdate> updates,
                        String provider)
        {
            return !updates.isEmpty();
        }
    }
}
