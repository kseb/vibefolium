package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import name.abuchen.portfolio.headless.ApiDtos.QuoteUpdateResultStatus;
import name.abuchen.portfolio.headless.ApiDtos.QuoteSkipReason;
import name.abuchen.portfolio.headless.ApiDtos.QuoteUpdatePhaseStatus;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.LatestSecurityPrice;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.SecurityPrice;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.online.QuoteFeed;
import name.abuchen.portfolio.online.QuoteFeedData;
import name.abuchen.portfolio.online.impl.PortfolioPerformanceFeed;
import name.abuchen.portfolio.online.impl.YahooFinanceQuoteFeed;

class QuoteUpdateServiceTest
{
    @TempDir
    private Path tempDirectory;

    @Test
    void databaseWorkspacePersistsYahooUpdateThroughIncrementalPriceCommit()
    {
        var client = new Client();
        Security security = security(client, "YHOO", YahooFinanceQuoteFeed.ID); //$NON-NLS-1$
        UUID workspaceId = UUID.randomUUID();
        DatabaseCsvWorkspaceAccess workspaces = mock(DatabaseCsvWorkspaceAccess.class);
        when(workspaces.snapshot(workspaceId.toString()))
                        .thenReturn(new DatabaseCsvWorkspaceAccess.Snapshot(workspaceId, 7L, null, client));
        var monitoring = mock(QuoteMonitoring.class);
        var service = new QuoteUpdateService(workspaces,
                        id -> YahooFinanceQuoteFeed.ID.equals(id) ? new StubFeed(YahooFinanceQuoteFeed.ID, 42) : null,
                        monitoring);

        var result = service.updateAll(workspaceId.toString());

        assertThat(result.updated()).isOne();
        assertThat(security.getLatest().getValue()).isEqualTo(Values.Quote.factorize(42));
        verify(monitoring).attempted(workspaceId, security, QuoteMonitoring.Kind.LATEST, QuoteMonitoring.Source.MANUAL, null);
        verify(monitoring).attempted(workspaceId, security, QuoteMonitoring.Kind.HISTORICAL, QuoteMonitoring.Source.MANUAL, null);
        verify(workspaces).commitMarketData(eq(new DatabaseCsvWorkspaceAccess.Snapshot(workspaceId, 7L, null, client)),
                        anyCollection(), anyCollection(), any(), anyCollection(), anyString());
    }

    @Test
    void updatesConfiguredSecuritiesAndReportsFailuresAndSkips()
    {
        var client = new Client();
        var updated = security(client, "Updated", "OK"); //$NON-NLS-1$ //$NON-NLS-2$
        var failed = security(client, "Failed", "FAIL"); //$NON-NLS-1$ //$NON-NLS-2$
        var skipped = security(client, "Skipped", QuoteFeed.MANUAL); //$NON-NLS-1$
        PortfolioDocumentService documents = documents(Map.of("document", client)); //$NON-NLS-1$
        var service = new QuoteUpdateService(documents, id -> switch (id)
        {
            case "OK" -> new StubFeed("OK", 12); //$NON-NLS-1$ //$NON-NLS-2$
            case "FAIL" -> new FailingFeed("FAIL"); //$NON-NLS-1$ //$NON-NLS-2$
            default -> null;
        });

        var result = service.updateAll("document"); //$NON-NLS-1$

        assertThat(result.totalSecurities()).isEqualTo(3);
        assertThat(result.attempted()).isEqualTo(2);
        assertThat(result.updated()).isEqualTo(1);
        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.skipped()).isEqualTo(1);
        assertThat(updated.getLatest().getValue()).isEqualTo(Values.Quote.factorize(12));
        assertThat(failed.getLatest()).isNull();
        assertThat(skipped.getLatest()).isNull();
        verify(documents).markDirty("document", "MARKET_QUOTES"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    void preservesExistingPriceWhenProviderFails()
    {
        var client = new Client();
        var security = security(client, "Existing", "FAIL"); //$NON-NLS-1$ //$NON-NLS-2$
        security.addPrice(new SecurityPrice(LocalDate.parse("2024-01-01"), Values.Quote.factorize(9))); //$NON-NLS-1$
        PortfolioDocumentService documents = documents(Map.of("document", client)); //$NON-NLS-1$
        var service = new QuoteUpdateService(documents, //$NON-NLS-1$
                        ignored -> new FailingFeed("FAIL")); //$NON-NLS-1$

        var result = service.updateSecurity("document", security.getUUID()); //$NON-NLS-1$

        assertThat(result.status()).isEqualTo(QuoteUpdateResultStatus.FAILED);
        assertThat(result.previousPrice().amount()).isEqualByComparingTo("9.00000000"); //$NON-NLS-1$
        assertThat(result.newPrice().amount()).isEqualByComparingTo("9.00000000"); //$NON-NLS-1$
        assertThat(security.getPrices()).singleElement().extracting(SecurityPrice::getValue)
                        .isEqualTo(Values.Quote.factorize(9));
        verify(documents, never()).markDirty("document", "MARKET_QUOTES"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    void alwaysUsesYahooInsteadOfPortfolioPerformanceWithoutResolvingPpProvider()
    {
        var client = new Client();
        var security = security(client, "Fallback", PortfolioPerformanceFeed.ID); //$NON-NLS-1$
        security.setTickerSymbol("EXACT.DE"); //$NON-NLS-1$
        var yahoo = new RecordingFeed(YahooFinanceQuoteFeed.ID, 15);
        var service = new QuoteUpdateService(documents(Map.of("document", client)), id -> { //$NON-NLS-1$
            if (PortfolioPerformanceFeed.ID.equals(id))
                throw new AssertionError("PP provider must never be resolved headlessly"); //$NON-NLS-1$
            return YahooFinanceQuoteFeed.ID.equals(id) ? yahoo : null;
        });

        var result = service.updateSecurity("document", security.getUUID()); //$NON-NLS-1$

        assertThat(result.status()).isEqualTo(QuoteUpdateResultStatus.UPDATED);
        assertThat(result.configuredProvider()).isEqualTo(PortfolioPerformanceFeed.ID);
        assertThat(result.effectiveProvider()).isEqualTo(YahooFinanceQuoteFeed.ID);
        assertThat(result.fallbackUsed()).isTrue();
        assertThat(result.fallbackSucceeded()).isTrue();
        assertThat(result.historical().status()).isEqualTo(QuoteUpdatePhaseStatus.UPDATED);
        assertThat(result.latest().status()).isIn(QuoteUpdatePhaseStatus.UPDATED, QuoteUpdatePhaseStatus.UNCHANGED);
        assertThat(yahoo.requestedTickers).containsOnly("EXACT.DE"); //$NON-NLS-1$
        assertThat(security.getFeed()).isEqualTo(PortfolioPerformanceFeed.ID);
    }

    @Test
    void replacesPortfolioPerformanceBeforeAnyProviderFailureCanOccur()
    {
        var client = new Client();
        var security = security(client, "No arbitrary fallback", PortfolioPerformanceFeed.ID); //$NON-NLS-1$
        security.setTickerSymbol("EXACT.DE"); //$NON-NLS-1$
        var yahoo = new RecordingFeed(YahooFinanceQuoteFeed.ID, 15);
        var service = new QuoteUpdateService(documents(Map.of("document", client)), id -> { //$NON-NLS-1$
            if (PortfolioPerformanceFeed.ID.equals(id))
                throw new AssertionError("PP provider must never be resolved headlessly"); //$NON-NLS-1$
            return yahoo;
        });

        var result = service.updateSecurity("document", security.getUUID()); //$NON-NLS-1$

        assertThat(result.status()).isEqualTo(QuoteUpdateResultStatus.UPDATED);
        assertThat(result.fallbackUsed()).isTrue();
        assertThat(yahoo.requestedTickers).containsOnly("EXACT.DE"); //$NON-NLS-1$
    }

    @Test
    void alsoReplacesPortfolioPerformanceWhenConfiguredOnlyForLatestQuotes()
    {
        var client = new Client();
        var security = security(client, "Latest PP", "OTHER"); //$NON-NLS-1$ //$NON-NLS-2$
        security.setLatestFeed(PortfolioPerformanceFeed.ID);
        security.setTickerSymbol("EXACT.DE"); //$NON-NLS-1$
        var yahoo = new RecordingFeed(YahooFinanceQuoteFeed.ID, 15);
        var service = new QuoteUpdateService(documents(Map.of("document", client)), id -> switch (id) //$NON-NLS-1$
        {
            case "OTHER" -> new StubFeed("OTHER", 14); //$NON-NLS-1$ //$NON-NLS-2$
            case YahooFinanceQuoteFeed.ID -> yahoo;
            case PortfolioPerformanceFeed.ID -> throw new AssertionError("PP provider must not be resolved"); //$NON-NLS-1$
            default -> null;
        });

        var result = service.updateSecurity("document", security.getUUID()); //$NON-NLS-1$

        assertThat(result.configuredProvider()).isEqualTo("OTHER / " + PortfolioPerformanceFeed.ID); //$NON-NLS-1$
        assertThat(result.effectiveProvider()).isEqualTo("OTHER / " + YahooFinanceQuoteFeed.ID); //$NON-NLS-1$
        assertThat(result.fallbackUsed()).isTrue();
        assertThat(yahoo.requestedTickers).containsOnly("EXACT.DE"); //$NON-NLS-1$
        assertThat(security.getLatestFeed()).isEqualTo(PortfolioPerformanceFeed.ID);
    }

    @Test
    void countsSuccessfulFallbacksInDocumentSummary()
    {
        var client = new Client();
        var security = security(client, "Fallback summary", PortfolioPerformanceFeed.ID); //$NON-NLS-1$
        security.setTickerSymbol("EXACT.DE"); //$NON-NLS-1$
        var service = new QuoteUpdateService(documents(Map.of("document", client)), id -> //$NON-NLS-1$
                        YahooFinanceQuoteFeed.ID.equals(id) ? new StubFeed(YahooFinanceQuoteFeed.ID, 15) : null);

        var result = service.updateAll("document"); //$NON-NLS-1$

        assertThat(result.fallbackSucceeded()).isEqualTo(1);
        assertThat(result.fallbackFailed()).isZero();
    }

    @Test
    void reportsFailedYahooFallbackAndPreservesExistingPrices()
    {
        var client = new Client();
        var security = security(client, "Fallback failure", PortfolioPerformanceFeed.ID); //$NON-NLS-1$
        security.setTickerSymbol("FAIL.DE"); //$NON-NLS-1$
        security.addPrice(new SecurityPrice(LocalDate.parse("2024-01-01"), Values.Quote.factorize(9))); //$NON-NLS-1$
        var service = new QuoteUpdateService(documents(Map.of("document", client)), id -> //$NON-NLS-1$
                        YahooFinanceQuoteFeed.ID.equals(id) ? new FailingFeed(YahooFinanceQuoteFeed.ID) : null);

        var result = service.updateSecurity("document", security.getUUID()); //$NON-NLS-1$

        assertThat(result.status()).isEqualTo(QuoteUpdateResultStatus.FAILED);
        assertThat(result.fallbackUsed()).isTrue();
        assertThat(result.fallbackSucceeded()).isFalse();
        assertThat(result.previousPrice()).isEqualTo(result.newPrice());
        assertThat(security.getPrices()).singleElement().extracting(SecurityPrice::getValue)
                        .isEqualTo(Values.Quote.factorize(9));
    }

    @Test
    void doesNotMarkSuccessfulLatestQuoteAsFailedWhenHistoryFails()
    {
        var client = new Client();
        var security = security(client, "Partial", "PARTIAL"); //$NON-NLS-1$ //$NON-NLS-2$
        var service = new QuoteUpdateService(documents(Map.of("document", client)), ignored -> new LatestOnlyFeed()); //$NON-NLS-1$

        var result = service.updateSecurity("document", security.getUUID()); //$NON-NLS-1$

        assertThat(result.status()).isEqualTo(QuoteUpdateResultStatus.UPDATED);
        assertThat(result.historical().status()).isEqualTo(QuoteUpdatePhaseStatus.FAILED);
        assertThat(result.historical().reason()).isEqualTo("REMOTE_ERROR"); //$NON-NLS-1$
        assertThat(result.latest().status()).isEqualTo(QuoteUpdatePhaseStatus.UPDATED);
    }

    @Test
    void usesConfiguredYahooDirectlyWithoutCallingItAFallback()
    {
        var client = new Client();
        var security = security(client, "Yahoo", YahooFinanceQuoteFeed.ID); //$NON-NLS-1$
        security.setTickerSymbol("DIRECT.DE"); //$NON-NLS-1$
        var service = new QuoteUpdateService(documents(Map.of("document", client)), //$NON-NLS-1$
                        ignored -> new StubFeed(YahooFinanceQuoteFeed.ID, 12));

        var result = service.updateSecurity("document", security.getUUID()); //$NON-NLS-1$

        assertThat(result.status()).isEqualTo(QuoteUpdateResultStatus.UPDATED);
        assertThat(result.fallbackUsed()).isFalse();
        assertThat(result.configuredProvider()).isEqualTo(YahooFinanceQuoteFeed.ID);
        assertThat(result.effectiveProvider()).isEqualTo(YahooFinanceQuoteFeed.ID);
    }

    @Test
    void skipsYahooSecurityWithoutTickerWithoutCallingProvider()
    {
        var client = new Client();
        var security = security(client, "No ticker", YahooFinanceQuoteFeed.ID); //$NON-NLS-1$
        security.setTickerSymbol(null);
        var service = new QuoteUpdateService(documents(Map.of("document", client)), //$NON-NLS-1$
                        ignored -> { throw new AssertionError("provider must not be resolved"); }); //$NON-NLS-1$

        var result = service.updateSecurity("document", security.getUUID()); //$NON-NLS-1$

        assertThat(result.status()).isEqualTo(QuoteUpdateResultStatus.SKIPPED);
        assertThat(result.skipReason()).isEqualTo(QuoteSkipReason.NO_TICKER);
    }

    @Test
    void reportsMissingTickerWithoutResolvingPpOrYahooProvider()
    {
        var client = new Client();
        var security = security(client, "No fallback ticker", PortfolioPerformanceFeed.ID); //$NON-NLS-1$
        security.setTickerSymbol(null);
        var service = new QuoteUpdateService(documents(Map.of("document", client)), id -> { //$NON-NLS-1$
            throw new AssertionError("No provider must be resolved without a ticker"); //$NON-NLS-1$
        });

        var result = service.updateSecurity("document", security.getUUID()); //$NON-NLS-1$

        assertThat(result.status()).isEqualTo(QuoteUpdateResultStatus.SKIPPED);
        assertThat(result.fallbackUsed()).isFalse();
        assertThat(result.skipReason()).isEqualTo(QuoteSkipReason.NO_TICKER);
        assertThat(security.getFeed()).isEqualTo(PortfolioPerformanceFeed.ID);
    }

    @Test
    void updatedQuoteChangesExistingPortfolioValuation()
    {
        var client = new Client();
        var account = new Account("Cash"); //$NON-NLS-1$
        client.addAccount(account);
        var portfolio = new Portfolio("Brokerage"); //$NON-NLS-1$
        portfolio.setReferenceAccount(account);
        client.addPortfolio(portfolio);
        var security = security(client, "Valued ETF", "OK"); //$NON-NLS-1$ //$NON-NLS-2$
        security.addPrice(new SecurityPrice(LocalDate.parse("2024-01-31"), Values.Quote.factorize(10))); //$NON-NLS-1$
        portfolio.addTransaction(new PortfolioTransaction(LocalDateTime.parse("2024-01-01T00:00:00"), "EUR", //$NON-NLS-1$ //$NON-NLS-2$
                        Values.Amount.factorize(10), security, Values.Share.factorize(2),
                        PortfolioTransaction.Type.DELIVERY_INBOUND, 0, 0));
        var valuation = new PortfolioService(client);
        var service = new QuoteUpdateService(documents(Map.of("document", client)), //$NON-NLS-1$
                        id -> new StubFeed("OK", 12)); //$NON-NLS-1$

        assertThat(valuation.getOverview(LocalDate.parse("2024-02-01")).totalSecuritiesValue().amount()) //$NON-NLS-1$
                        .isEqualByComparingTo("20.00"); //$NON-NLS-1$
        service.updateSecurity("document", security.getUUID()); //$NON-NLS-1$
        assertThat(valuation.getOverview(LocalDate.parse("2024-02-01")).totalSecuritiesValue().amount()) //$NON-NLS-1$
                        .isEqualByComparingTo("24.00"); //$NON-NLS-1$
    }

    @Test
    void exposesProviderStatusWithoutSecrets()
    {
        var client = new Client();
        var configured = security(client, "Configured", "OK"); //$NON-NLS-1$ //$NON-NLS-2$
        configured.setTickerSymbol("MAIN"); //$NON-NLS-1$
        configured.setPropertyValue(name.abuchen.portfolio.model.SecurityProperty.Type.FEED,
                        QuoteFeed.TICKER_SYMBOL_LATEST, "LATEST"); //$NON-NLS-1$
        security(client, "Manual", QuoteFeed.MANUAL); //$NON-NLS-1$
        var service = new QuoteUpdateService(documents(Map.of("document", client)), //$NON-NLS-1$
                        id -> "OK".equals(id) ? new StubFeed("OK", 12) : null); //$NON-NLS-1$ //$NON-NLS-2$

        var status = service.getStatus("document"); //$NON-NLS-1$

        assertThat(status.configuredProviders()).isEqualTo(1);
        assertThat(status.withoutConfiguredProvider()).isEqualTo(1);
        assertThat(status.securities()).filteredOn(item -> item.securityId().equals(configured.getUUID()))
                        .singleElement().satisfies(item -> {
                            assertThat(item.providerName()).isEqualTo("Stub OK"); //$NON-NLS-1$
                            assertThat(item.tickerSymbol()).isEqualTo("LATEST"); //$NON-NLS-1$
                            assertThat(item.configurationStatus()).isEqualTo("CONFIGURED"); //$NON-NLS-1$
                        });
    }

    @Test
    void rejectsConcurrentUpdateForSameDocumentButKeepsDocumentsIndependent() throws Exception
    {
        var firstClient = new Client();
        security(firstClient, "Blocking", "BLOCK"); //$NON-NLS-1$ //$NON-NLS-2$
        var secondClient = new Client();
        security(secondClient, "Other", "OK"); //$NON-NLS-1$ //$NON-NLS-2$
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var service = new QuoteUpdateService(documents(Map.of("first", firstClient, "second", secondClient)), //$NON-NLS-1$ //$NON-NLS-2$
                        id -> "BLOCK".equals(id) ? new BlockingFeed(entered, release) : new StubFeed("OK", 12)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        try (var executor = Executors.newSingleThreadExecutor())
        {
            var running = executor.submit(() -> service.updateAll("first")); //$NON-NLS-1$
            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(service.getStatus("first").updateInProgress()).isTrue(); //$NON-NLS-1$
            assertThatThrownBy(() -> service.updateAll("first")) //$NON-NLS-1$
                            .isInstanceOf(QuoteUpdateInProgressException.class);
            assertThat(service.updateAll("second").updated()).isEqualTo(1); //$NON-NLS-1$
            release.countDown();
            assertThat(running.get(2, TimeUnit.SECONDS).updated()).isEqualTo(1);
        }
    }

    @Test
    void neverWritesSourceDocumentAndReloadDiscardsInMemoryQuotes() throws Exception
    {
        Path source = Path.of(getClass().getResource("/client69.xml").toURI()); //$NON-NLS-1$
        Path file = Files.copy(source, tempDirectory.resolve("real.xml")); //$NON-NLS-1$
        String beforeHash = hash(file);
        var documents = new PortfolioDocumentService(new PortfolioProperties(tempDirectory.toString(), null));
        String documentId = documents.listDocuments().getFirst().id();
        Security security = documents.getClient(documentId).getSecurities().getFirst();
        int originalPriceCount = security.getPrices().size();
        security.setFeed("OK"); //$NON-NLS-1$
        var service = new QuoteUpdateService(documents, id -> new StubFeed("OK", 12)); //$NON-NLS-1$ //$NON-NLS-2$

        assertThat(service.updateSecurity(documentId, security.getUUID()).status())
                        .isEqualTo(QuoteUpdateResultStatus.UPDATED);
        assertThat(hash(file)).isEqualTo(beforeHash);
        assertThat(documents.getDocument(documentId).dirty()).isTrue();

        var reloadedDocuments = new PortfolioDocumentService(new PortfolioProperties(tempDirectory.toString(), null));
        Security reloaded = reloadedDocuments.getClient(documentId).getSecurities().stream()
                        .filter(item -> item.getUUID().equals(security.getUUID())).findFirst().orElseThrow();
        assertThat(reloaded.getPrices()).hasSize(originalPriceCount);
        assertThat(reloaded.getFeed()).isNotEqualTo("OK"); //$NON-NLS-1$
        assertThat(hash(file)).isEqualTo(beforeHash);
    }

    private static PortfolioDocumentService documents(Map<String, Client> clients)
    {
        PortfolioDocumentService documents = mock(PortfolioDocumentService.class);
        clients.forEach((id, client) -> {
            when(documents.getClient(id)).thenReturn(client);
            when(documents.withClientLock(org.mockito.ArgumentMatchers.eq(id), org.mockito.ArgumentMatchers.any()))
                            .thenAnswer(invocation -> invocation.<java.util.function.Function<Client, ?>>getArgument(1)
                                            .apply(client));
        });
        return documents;
    }

    private static Security security(Client client, String name, String feed)
    {
        var security = new Security(name, null, name, null);
        security.setCurrencyCode("EUR"); //$NON-NLS-1$
        security.setFeed(feed);
        client.addSecurity(security);
        return security;
    }

    private static String hash(Path file) throws Exception
    {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))); //$NON-NLS-1$
    }

    private static class StubFeed implements QuoteFeed
    {
        private final String id;
        private final double price;

        StubFeed(String id, double price)
        {
            this.id = id;
            this.price = price;
        }

        @Override
        public String getId()
        {
            return id;
        }

        @Override
        public String getName()
        {
            return "Stub " + id; //$NON-NLS-1$
        }

        @Override
        public QuoteFeedData getHistoricalQuotes(Security security, boolean collectRawResponse)
        {
            var data = new QuoteFeedData();
            data.addPrice(new LatestSecurityPrice(LocalDate.parse("2024-02-01"), Values.Quote.factorize(price))); //$NON-NLS-1$
            return data;
        }

        @Override
        public Optional<LatestSecurityPrice> getLatestQuote(Security security)
        {
            return Optional.of(new LatestSecurityPrice(LocalDate.parse("2024-02-01"), //$NON-NLS-1$
                            Values.Quote.factorize(price)));
        }
    }

    private static final class FailingFeed extends StubFeed
    {
        FailingFeed(String id)
        {
            super(id, 0);
        }

        @Override
        public QuoteFeedData getHistoricalQuotes(Security security, boolean collectRawResponse)
        {
            return QuoteFeedData.withError(new IllegalStateException("provider unavailable")); //$NON-NLS-1$
        }

        @Override
        public Optional<LatestSecurityPrice> getLatestQuote(Security security)
        {
            throw new IllegalStateException("provider unavailable"); //$NON-NLS-1$
        }
    }

    private static final class LatestOnlyFeed extends StubFeed
    {
        LatestOnlyFeed()
        {
            super("PARTIAL", 12); //$NON-NLS-1$
        }

        @Override
        public QuoteFeedData getHistoricalQuotes(Security security, boolean collectRawResponse)
        {
            return QuoteFeedData.withError(new IOException("historical endpoint unavailable")); //$NON-NLS-1$
        }
    }

    private static final class RecordingFeed extends StubFeed
    {
        private final java.util.List<String> requestedTickers = new java.util.ArrayList<>();

        RecordingFeed(String id, double price)
        {
            super(id, price);
        }

        @Override
        public QuoteFeedData getHistoricalQuotes(Security security, boolean collectRawResponse)
        {
            requestedTickers.add(security.getTickerSymbol());
            return super.getHistoricalQuotes(security, collectRawResponse);
        }

        @Override
        public Optional<LatestSecurityPrice> getLatestQuote(Security security)
        {
            requestedTickers.add(security.getTickerSymbol());
            return super.getLatestQuote(security);
        }
    }

    private static final class BlockingFeed extends StubFeed
    {
        private final CountDownLatch entered;
        private final CountDownLatch release;

        BlockingFeed(CountDownLatch entered, CountDownLatch release)
        {
            super("BLOCK", 12); //$NON-NLS-1$
            this.entered = entered;
            this.release = release;
        }

        @Override
        public QuoteFeedData getHistoricalQuotes(Security security, boolean collectRawResponse)
        {
            entered.countDown();
            try
            {
                if (!release.await(2, TimeUnit.SECONDS))
                    throw new IllegalStateException("timed out"); //$NON-NLS-1$
            }
            catch (InterruptedException exception)
            {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(exception);
            }
            return super.getHistoricalQuotes(security, collectRawResponse);
        }
    }
}
