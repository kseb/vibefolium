package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;

import name.abuchen.portfolio.headless.ApiDtos.CandidatePolicy;
import name.abuchen.portfolio.headless.ApiDtos.NewMoneyStatus;
import name.abuchen.portfolio.headless.ApiDtos.RebalanceMode;
import name.abuchen.portfolio.headless.ApiDtos.RebalancePreview;
import name.abuchen.portfolio.headless.ApiDtos.RebalancePreviewRequest;
import name.abuchen.portfolio.headless.ApiDtos.TaxonomyPriority;
import name.abuchen.portfolio.model.Classification.Assignment;

class NewMoneyCandidatePolicyTest
{
    @Test
    void broadFilterPrecedesQpAndPreservesTheObjectiveCentProjectionAndSparseEquivalence()
    {
        var f = new MultiTaxonomyNewMoneyAllocationTest.Fixture(); f.conflict();
        f.a.setName("MSCI World ETF"); f.b.setName("MSCI Europe ETF");
        var expected = f.preview(10001, f.select(AutomaticTaxonomy.REGION, TaxonomyPriority.HIGH),
                        f.select(AutomaticTaxonomy.SECTOR, TaxonomyPriority.LOW));
        // Stock would perfectly match region and sector. The broad result must be
        // identical to the solve before this QP column was even available.
        var stock = f.security("Example Retail (ADR)", 0);
        for (var t : List.of(f.region, f.sector))
        {
            t.getRoot().getChildren().get(1).addAssignment(new Assignment(stock, t == f.sector ? 5000 : 10000));
            if (t == f.sector) t.getRoot().getChildren().getFirst().addAssignment(new Assignment(stock, 5000));
            t.setUsedForRebalancing(stock, true);
        }
        var broad = preview(f, CandidatePolicy.BROAD_ETFS, 10001);
        assertThat(broad.adjustments()).isEqualTo(expected.adjustments());
        assertThat(broad.optimization().combined()).isEqualTo(expected.optimization().combined());
        assertThat(broad.optimization().taxonomies()).isEqualTo(expected.optimization().taxonomies());
        budget(broad, "100.01");
        assertThat(broad.optimization().candidateUniverse().eligibleCount()).isEqualTo(2);
        assertThat(broad.optimization().candidateUniverse().exclusions()).anySatisfy(e -> {
            assertThat(e.investmentVehicleId()).isEqualTo(stock.getUUID()); assertThat(e.reason()).isEqualTo("INDIVIDUAL_EQUITY");
        });
        var all = preview(f, CandidatePolicy.ALL_SECURITIES, 10001);
        assertThat(all.adjustments()).anyMatch(a -> a.investmentVehicleId().equals(stock.getUUID()));
        var duplicate = f.security("MSCI Europe UCITS ETF", 0);
        for (var t : List.of(f.region, f.sector))
        {
            t.getRoot().getChildren().get(1).addAssignment(new Assignment(duplicate, 10000));
            t.setUsedForRebalancing(duplicate, true);
        }
        var sparse = preview(f, CandidatePolicy.BROAD_ETFS, 10001);
        budget(sparse, "100.01");
        assertThat(sparse.optimization().combined()).isEqualTo(broad.optimization().combined());
        assertThat(sparse.adjustments().stream().filter(a -> List.of(f.b.getUUID(), duplicate.getUUID()).contains(a.investmentVehicleId())).count()).isEqualTo(1);
    }

    @Test
    void missingExposureReturnsPartialUsefulBroadSolutionAndNeverFallsBackToStock()
    {
        var f = new MultiTaxonomyNewMoneyAllocationTest.Fixture(); f.conflict();
        f.a.setName("Example Retail (ADR)"); f.b.setName("MSCI Europe ETF");
        // Region right is addressable; sector left is missing. The region priority
        // still makes the full-budget purchase globally useful.
        f.sector.getRoot().getChildren().getFirst().setWeight(9000);
        f.sector.getRoot().getChildren().get(1).setWeight(1000);
        var result = preview(f, CandidatePolicy.BROAD_ETFS, 10001);
        budget(result, "100.01");
        assertThat(result.adjustments()).allMatch(a -> a.investmentVehicleId().equals(f.b.getUUID()));
        assertThat(result.optimization().missingEligibleInstruments()).anySatisfy(m -> {
            assertThat(m.taxonomy()).isEqualTo("SECTOR");
            assertThat(m.classificationId()).isEqualTo(f.sector.getRoot().getChildren().getFirst().getId());
            assertThat(m.reason()).contains("broad ETF");
        });
        assertThat(preview(f, CandidatePolicy.BROAD_ETFS, 10001)).isEqualTo(result);
        f.b.setName("Cyber Security ETF");
        var empty = preview(f, CandidatePolicy.BROAD_ETFS, 10001);
        assertThat(empty.optimization().status()).isEqualTo(NewMoneyStatus.NO_ELIGIBLE_VEHICLES);
        assertThat(empty.adjustments()).isEmpty();
        assertThat(empty.optimization().missingEligibleInstruments()).isNotEmpty();
        assertThat(preview(f, CandidatePolicy.ETFS, 10001).adjustments()).allMatch(a -> a.investmentVehicleId().equals(f.b.getUUID()));
    }

    @Test
    void closedHistoricalBroadEtfRequiresExistingExplicitOptInAndFullRebalanceIgnoresPolicy()
    {
        var f = new MultiTaxonomyNewMoneyAllocationTest.Fixture(); f.conflict();
        f.a.setName("MSCI World ETF"); f.b.setName("MSCI Europe ETF");
        var historical = f.security("MSCI Japan ETF", 0);
        f.region.getRoot().getChildren().get(1).addAssignment(new Assignment(historical));
        var result = preview(f, CandidatePolicy.BROAD_ETFS, 10000);
        assertThat(result.optimization().candidateUniverse().exclusions()).anySatisfy(e -> {
            assertThat(e.investmentVehicleId()).isEqualTo(historical.getUUID()); assertThat(e.reason()).isEqualTo("CLOSED_HISTORICAL_SECURITY");
        });
        f.region.setUsedForRebalancing(historical, true);
        assertThat(preview(f, CandidatePolicy.BROAD_ETFS, 10000).optimization().candidateUniverse().eligibleCount()).isEqualTo(3);
        var full = f.service().rebalancePreview(f.region.getId(), new RebalancePreviewRequest(f.money(10000), RebalanceMode.FULL_REBALANCE,
                        null, CandidatePolicy.ALL_SECURITIES));
        assertThat(f.service().rebalancePreview(f.region.getId(), new RebalancePreviewRequest(f.money(10000), RebalanceMode.FULL_REBALANCE,
                        null, CandidatePolicy.BROAD_ETFS))).isEqualTo(full);
    }

    @Test
    void lowButPositiveExposureThatCannotImproveADeficitIsDiagnosedWithoutChangingCandidateEligibility()
    {
        var f = new MultiTaxonomyNewMoneyAllocationTest.Fixture();
        f.a.setName("MSCI World ETF"); f.b.setName("MSCI Europe ETF");
        f.region = f.dimension(AutomaticTaxonomy.REGION, 8000, 9000, 9000);
        f.sector = f.dimension(AutomaticTaxonomy.SECTOR, 5000, 5000, 5000);
        var result = preview(f, CandidatePolicy.BROAD_ETFS, 10000);
        assertThat(result.optimization().candidateUniverse().eligibleCount()).isEqualTo(2);
        assertThat(result.optimization().missingEligibleInstruments()).singleElement().satisfies(m -> {
            assertThat(m.taxonomy()).isEqualTo("REGION");
            assertThat(m.currentWeight()).isEqualByComparingTo("0.2");
            assertThat(m.targetWeight()).isEqualByComparingTo("0.5");
        });
        var unassigned = f.security("MSCI Japan ETF", 1000);
        assertThat(preview(f, CandidatePolicy.BROAD_ETFS, 10000).optimization().candidateUniverse().exclusions())
                        .anySatisfy(e -> {
                            assertThat(e.investmentVehicleId()).isEqualTo(unassigned.getUUID());
                            assertThat(e.reason()).isEqualTo("NO_USABLE_EXPOSURE");
                        });
    }

    @Test
    @SuppressWarnings("nls")
    void displayOnlyFundNameEvidenceDoesNotEnterEitherEtfCandidatePool()
    {
        var fixture = new MultiTaxonomyNewMoneyAllocationTest.Fixture();
        fixture.conflict();
        fixture.a.setName("MSCI World USD (Acc)");
        fixture.b.setName("MSCI Europe ETF");
        var assets = fixture.dimension(AutomaticTaxonomy.ASSET_CLASS, 0, 10000, 0);
        assets.getRoot().getChildren().getFirst().setName("Equity");

        for (var policy : List.of(CandidatePolicy.BROAD_ETFS, CandidatePolicy.ETFS))
        {
            var result = preview(fixture, policy, 10000);
            assertThat(result.optimization().candidateUniverse().eligibleCount()).isEqualTo(1);
            assertThat(result.optimization().candidateUniverse().exclusions()).anySatisfy(exclusion -> {
                assertThat(exclusion.investmentVehicleId()).isEqualTo(fixture.a.getUUID());
                assertThat(exclusion.reason()).isEqualTo("INDIVIDUAL_EQUITY");
            });
            assertThat(result.adjustments()).noneMatch(adjustment -> adjustment.investmentVehicleId().equals(fixture.a.getUUID()));
        }
    }

    @Test
    void apiDefaultsToBroadIncludingSingleTaxonomyRequests() throws Exception
    {
        var request = new com.fasterxml.jackson.databind.ObjectMapper().readValue(
                        "{\"mode\":\"INVEST_NEW_MONEY\",\"amount\":{\"currency\":\"EUR\",\"amount\":100}}", RebalancePreviewRequest.class);
        assertThat(request.candidatePolicy()).isEqualTo(CandidatePolicy.BROAD_ETFS);
        var f = new MultiTaxonomyNewMoneyAllocationTest.Fixture(); f.conflict();
        f.a.setName("Example Retail (ADR)"); f.b.setName("MSCI Europe ETF");
        var result = f.service().rebalancePreview(f.region.getId(), request);
        budget(result, "100");
        assertThat(result.adjustments()).allMatch(a -> a.investmentVehicleId().equals(f.b.getUUID()));
        assertThat(result.optimization().candidateUniverse().policy()).isEqualTo(CandidatePolicy.BROAD_ETFS);
    }

    private RebalancePreview preview(MultiTaxonomyNewMoneyAllocationTest.Fixture f, CandidatePolicy policy, long cents)
    {
        return f.service().rebalancePreview(f.region.getId(), new RebalancePreviewRequest(f.money(cents), RebalanceMode.INVEST_NEW_MONEY,
                        List.of(f.select(AutomaticTaxonomy.REGION, TaxonomyPriority.HIGH), f.select(AutomaticTaxonomy.SECTOR, TaxonomyPriority.LOW)), policy));
    }
    private void budget(RebalancePreview result, String amount)
    {
        assertThat(result.optimization().status()).withFailMessage("%s", result.warnings()).isEqualTo(NewMoneyStatus.OPTIMIZED);
        assertThat(result.adjustments().stream().map(a -> a.adjustment().amount()).reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo(amount);
        assertThat(result.residual().amount()).isZero();
    }
}
