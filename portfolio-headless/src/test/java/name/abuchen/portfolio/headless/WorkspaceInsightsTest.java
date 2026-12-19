package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;

import name.abuchen.portfolio.model.Classification;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Taxonomy;
import name.abuchen.portfolio.money.Values;

class WorkspaceInsightsTest
{
    @Test
    void quoteProblemsDistinguishStalenessFromAnObservedProviderFailure()
    {
        var client = BookingModelTest.client();
        var quotes = new ApiDtos.MarketDataSummary(ApiDtos.MarketDataFreshness.MISSING, 3, 0, 0, 1, List.of(
                        new ApiDtos.SecurityMarketDataStatus("missing", ApiDtos.MarketDataFreshness.MISSING, null, null, null, null),
                        new ApiDtos.SecurityMarketDataStatus("stale", ApiDtos.MarketDataFreshness.STALE_PROVIDER_UNAVAILABLE, LocalDate.now().minusDays(5), null, null, null),
                        new ApiDtos.SecurityMarketDataStatus("provider", ApiDtos.MarketDataFreshness.STALE_PROVIDER_UNAVAILABLE, LocalDate.now().minusDays(5), null, "YAHOO", "Provider returned HTTP 429")));
        var report = WorkspaceInsightsController.report(client, 0, quotes, Instant.now(), LocalDate.now(), List.of());
        assertThat(report.issues()).extracting(WorkspaceInsightsController.Issue::code)
                        .containsExactly("MISSING_PRICE", "STALE_PRICE", "PROVIDER_UNAVAILABLE");
    }

    @Test
    void reportsNegativeHoldingsZeroSharesClassificationGapsAndInvalidTargetsFromPp()
    {
        var client = BookingModelTest.client();
        BookingModel.apply(client, BookingModelTest.draft(client, "SELL", "100"), null);
        var security = client.getSecurities().getFirst();
        client.getPortfolios().getFirst().addTransaction(new PortfolioTransaction(LocalDateTime.of(2024, 1, 8, 12, 0),
                        "EUR", 10000, security, 0, PortfolioTransaction.Type.BUY, 0, 0));
        var taxonomy = new Taxonomy("Allocation");
        var root = new Classification(null, "root", "All assets");
        root.setWeight(Classification.ONE_HUNDRED_PERCENT);
        var child = new Classification(root, "child", "Stocks");
        child.setWeight(2500);
        root.addChild(child);
        taxonomy.setRootNode(root);
        client.addTaxonomy(taxonomy);
        var status = new ApiDtos.MarketDataSummary(ApiDtos.MarketDataFreshness.MISSING, 0, 0, 0, 0, List.of());
        var report = WorkspaceInsightsController.report(client, 7, status, Instant.parse("2024-02-01T12:00:00Z"),
                        LocalDate.of(2024, 2, 1), List.of());
        assertThat(report.issues()).extracting(WorkspaceInsightsController.Issue::code).contains("NEGATIVE_HOLDING",
                        "ZERO_SHARES", "UNCLASSIFIED", "TAXONOMY_WEIGHT");
        assertThat(report.issues().stream().filter(i -> i.code().equals("ZERO_SHARES")))
                        .allMatch(i -> i.transactionId() != null);
        assertThat(report.dataVersion()).isEqualTo(7);
    }

    @Test
    void fullyAssignedHoldingDoesNotBecomeUnclassifiedAndMissingFxIsVisible()
    {
        var client = BookingModelTest.client();
        client.getSecurities().getFirst().setCurrencyCode("ZZZ");
        var tx = new PortfolioTransaction(LocalDateTime.of(2024, 1, 1, 0, 0), "ZZZ", 10000,
                        client.getSecurities().getFirst(), Values.Share.factorize(2),
                        PortfolioTransaction.Type.DELIVERY_INBOUND, 0, 0);
        client.getPortfolios().getFirst().addTransaction(tx);
        client.getSecurities().getFirst().addPrice(new name.abuchen.portfolio.model.SecurityPrice(
                        LocalDate.of(2024, 1, 1), Values.Quote.factorize(50)));
        var taxonomy = new Taxonomy("Allocation");
        var root = new Classification(null, "root", "All assets");
        root.setWeight(Classification.ONE_HUNDRED_PERCENT);
        root.addAssignment(new Classification.Assignment(client.getSecurities().getFirst(),
                        Classification.ONE_HUNDRED_PERCENT));
        taxonomy.setRootNode(root);
        client.addTaxonomy(taxonomy);
        var status = new ApiDtos.MarketDataSummary(ApiDtos.MarketDataFreshness.FRESH, 0, 0, 0, 0, List.of());
        var report = WorkspaceInsightsController.report(client, 0, status, Instant.now(), LocalDate.now(), List.of());
        assertThat(report.issues()).extracting(WorkspaceInsightsController.Issue::code).contains("MISSING_FX")
                        .doesNotContain("UNCLASSIFIED");
    }
}
