package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

import org.junit.jupiter.api.Test;

import name.abuchen.portfolio.headless.ApiDtos.MoneyValue;
import name.abuchen.portfolio.headless.ApiDtos.RebalancePreview;
import name.abuchen.portfolio.headless.ApiDtos.RebalancePreviewRequest;
import name.abuchen.portfolio.math.Rebalancer.FixedSumRebalancer;
import name.abuchen.portfolio.math.Rebalancer.RebalancingConstraint;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Classification;
import name.abuchen.portfolio.model.Classification.Assignment;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.InvestmentVehicle;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.SecurityPrice;
import name.abuchen.portfolio.model.Taxonomy;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;

/**
 * Desktop-derived fixtures, upstream cde4fd6d0 TaxonomyModelTest (ONLY_A_CLIENT,
 * SIMPLE_TAXONOMY, testAmountToInvest*, ABC_IN_ROOT_TAXONOMY). More complex
 * cases compare against explicit PP constraints with hand-evaluated RHS values,
 * not a second implementation of the recursive constraint builder.
 */
class TaxonomyRebalancingTest
{
    @Test
    void simpleExactNetZeroMatchesDesktopOnlyAClient()
    {
        Fixture f = new Fixture();
        var a = f.security("A", 10000);
        var b = f.security("B", 0);
        f.child(f.root, "A", 5000).addAssignment(new Assignment(a));
        f.child(f.root, "B", 5000).addAssignment(new Assignment(b));
        var preview = f.preview(0);
        adjustment(preview, a, -5000, true, false);
        adjustment(preview, b, 5000, true, false);
        assertThat(preview.solverStatus().name()).isEqualTo("EXACT");
        assertThat(preview.compatibility().name()).isEqualTo("REQUIRES_REDUCTIONS");
        assertThat(preview.netAdjustment().amount()).isZero();
    }

    @Test
    void positiveInvestmentAndWithdrawalMatchUpstreamAmountTests()
    {
        Fixture f = new Fixture();
        var a = f.security("A", 10000);
        var b = f.security("B", 0);
        f.child(f.root, "A", 5000).addAssignment(new Assignment(a));
        f.child(f.root, "B", 5000).addAssignment(new Assignment(b));
        var preview = f.preview(10000);
        adjustment(preview, a, 0, true, false);
        adjustment(preview, b, 10000, true, false);
        assertThat(preview.compatibility().name()).isEqualTo("BUY_ONLY_COMPATIBLE");
        assertThat(preview.anyInexact()).isFalse();
        adjustment(f.preview(-10000), a, -10000, true, false);
        adjustment(f.preview(-10000), b, 0, true, false);
    }

    @Test
    void insufficientInvestmentRetainsNegativeAdjustmentsAndDiagnostics()
    {
        Fixture f = new Fixture();
        var a = f.security("A", 10000);
        var b = f.security("B", 0);
        f.child(f.root, "A", 5000).addAssignment(new Assignment(a));
        f.child(f.root, "B", 5000).addAssignment(new Assignment(b));
        var preview = f.preview(4000);
        adjustment(preview, a, -3000, true, false);
        adjustment(preview, b, 7000, true, false);
        assertThat(preview.totalPositiveAdjustments().amount()).isEqualByComparingTo("70");
        assertThat(preview.totalNegativeAdjustments().amount()).isEqualByComparingTo("-30");
        assertThat(preview.netAdjustment().amount()).isEqualByComparingTo("40");
        assertThat(preview.residual().amount()).isZero();
        assertThat(preview.containsNegativeAdjustments()).isTrue();
    }

    @Test
    void nestedClassificationsFollowRecursiveCashflowWeights()
    {
        Fixture f = new Fixture();
        var parent = f.child(f.root, "Parent", 5000);
        var a = f.security("A", 10000);
        var b = f.security("B", 0);
        var c = f.security("C", 0);
        f.child(parent, "A", 6000).addAssignment(new Assignment(a));
        f.child(parent, "B", 4000).addAssignment(new Assignment(b));
        f.child(f.root, "C", 5000).addAssignment(new Assignment(c));
        var preview = f.preview(10000);
        adjustment(preview, a, -4000, true, false);
        adjustment(preview, b, 4000, true, false);
        adjustment(preview, c, 10000, true, false);
    }

    @Test
    void splitAssignmentsUseOneVariablePerVehicleAcrossEquations()
    {
        Fixture f = new Fixture();
        var a = f.security("A", 10000);
        var b = f.security("B", 0);
        f.child(f.root, "Europe", 5000).addAssignment(new Assignment(a, 6000));
        var america = f.child(f.root, "America", 5000);
        america.addAssignment(new Assignment(a, 4000));
        america.addAssignment(new Assignment(b));
        compareWithPp(f.preview(0), 0,
                        new RebalancingConstraint(Map.of(a, .6), Money.of("EUR", -1000)),
                        new RebalancingConstraint(Map.of(a, .4, b, 1d), Money.of("EUR", 1000)));
        adjustment(f.preview(2000), a, 0, true, false);
        adjustment(f.preview(2000), b, 2000, true, false);
    }

    @Test
    void rootAssignmentsAndAmbiguityUsePpMinimumNormSolution()
    {
        Fixture f = new Fixture();
        var a = f.security("Same name", 10000);
        var b = f.security("Same name", 0);
        f.root.addAssignment(new Assignment(a));
        f.root.addAssignment(new Assignment(b));
        var preview = f.preview(10000);
        adjustment(preview, a, 5000, true, true);
        adjustment(preview, b, 5000, true, true);
        assertThat(preview.anyAmbiguous()).isTrue();
        assertThat(preview.solverStatus().name()).isEqualTo("AMBIGUOUS");
        assertThat(preview.adjustments()).hasSize(2); // Display names never identify results.
    }

    @Test
    void rootAndInternalAssignmentsPropagateIntoDescendantConstraints()
    {
        for (boolean atRoot : new boolean[] { true, false })
        {
            Fixture f = new Fixture();
            var parent = atRoot ? f.root : f.child(f.root, "Parent", 10000);
            var cash = f.account("Cash", 5000);
            var a = f.security("A", 10000);
            parent.addAssignment(new Assignment(cash));
            f.child(parent, "Child", 10000).addAssignment(new Assignment(a));
            var preview = f.preview(10000);
            compareWithPp(preview, 10000,
                            new RebalancingConstraint(Map.of(cash, 1d, a, 1d), Money.of("EUR", 10000)));
            assertThat(preview.adjustments()).anySatisfy(row -> assertThat(row.type()).isEqualTo("ACCOUNT"));
            assertThat(preview.currentTotalValue().amount()).isEqualByComparingTo("150");
        }
    }

    @Test
    void existingAssignedCashIsValuedBeforeExternalInvestment()
    {
        Fixture f = new Fixture();
        var cash = f.account("Cash", 10000);
        var a = f.security("A", 0);
        f.child(f.root, "Cash", 5000).addAssignment(new Assignment(cash));
        f.child(f.root, "A", 5000).addAssignment(new Assignment(a));
        var preview = f.preview(4000);
        adjustment(preview, cash, -3000, true, false);
        adjustment(preview, a, 7000, true, false);
        assertThat(preview.currentTotalValue().amount()).isEqualByComparingTo("100");
    }

    @Test
    void excludedLeafRemainsValuedButGetsNoAdjustment()
    {
        Fixture f = new Fixture();
        var excluded = f.security("Excluded", 10000);
        var a = f.security("A", 0);
        f.child(f.root, "Excluded", 5000).addAssignment(new Assignment(excluded));
        f.child(f.root, "A", 5000).addAssignment(new Assignment(a));
        f.taxonomy.setUsedForRebalancing(excluded, false);
        var preview = f.preview(1000);
        assertThat(preview.adjustments()).hasSize(1);
        adjustment(preview, a, 1000, false, false);
        assertThat(preview.currentTotalValue().amount()).isEqualByComparingTo("100");
    }

    @Test
    void excludedAncestorCannotLeakIntoEquationsUnlikeUpstreamEdgeCase()
    {
        for (boolean atRoot : new boolean[] { true, false })
        {
            Fixture f = new Fixture();
            var parent = atRoot ? f.root : f.child(f.root, "Parent", 10000);
            var excluded = f.account("Excluded", 5000);
            var a = f.security("A", 10000);
            parent.addAssignment(new Assignment(excluded));
            f.child(parent, "Child", 10000).addAssignment(new Assignment(a));
            f.taxonomy.setUsedForRebalancing(excluded, false);
            var preview = f.preview(1000);
            assertThat(preview.adjustments()).hasSize(1);
            adjustment(preview, a, 1000, true, false);
        }
    }

    @Test
    void emptyClassificationMarksRemainingAdjustmentsInexact()
    {
        Fixture f = new Fixture();
        var a = f.security("A", 10000);
        f.child(f.root, "A", 5000).addAssignment(new Assignment(a));
        f.child(f.root, "Empty", 5000);
        var preview = f.preview(1000);
        adjustment(preview, a, 1000, false, false);
        assertThat(preview.solverStatus().name()).isEqualTo("INEXACT");
    }

    @Test
    void inconsistentTargetsUseFixedSumLeastSquaresWithoutHidingInexactness()
    {
        Fixture f = new Fixture();
        var a = f.security("A", 10000);
        f.child(f.root, "Left", 7500).addAssignment(new Assignment(a, 5000));
        f.child(f.root, "Right", 2500).addAssignment(new Assignment(a, 5000));
        var preview = f.preview(1000);
        compareWithPp(preview, 1000,
                        new RebalancingConstraint(Map.of(a, .5), Money.of("EUR", 3250)),
                        new RebalancingConstraint(Map.of(a, .5), Money.of("EUR", -2250)));
        adjustment(preview, a, 1000, false, false);
        assertThat(preview.anyInexact()).isTrue();
    }

    @Test
    void unassignedExposureIsNotAnInvestmentVariableOrTargetBase()
    {
        Fixture f = new Fixture();
        var a = f.security("A", 10000);
        var b = f.security("B", 0);
        f.account("Unassigned cash", 8000);
        f.child(f.root, "A", 5000).addAssignment(new Assignment(a));
        f.child(f.root, "B", 5000).addAssignment(new Assignment(b));
        var preview = f.preview(0);
        assertThat(preview.adjustments()).hasSize(2);
        adjustment(preview, a, -5000, true, false);
        adjustment(preview, b, 5000, true, false);
        assertThat(preview.unassignedValue().amount()).isEqualByComparingTo("80");
    }

    @Test
    void independentPpMoneyRoundingIsExposedAsResidual()
    {
        Fixture f = new Fixture();
        var a = f.security("A", 0);
        var b = f.security("B", 0);
        f.child(f.root, "A", 5000).addAssignment(new Assignment(a));
        f.child(f.root, "B", 5000).addAssignment(new Assignment(b));
        var preview = f.preview(1);
        adjustment(preview, a, 1, true, false);
        adjustment(preview, b, 1, true, false);
        assertThat(preview.netAdjustment().amount()).isEqualByComparingTo("0.02");
        assertThat(preview.residual().amount()).isEqualByComparingTo("-0.01");
        assertThat(preview.compatibility().name()).isEqualTo("BUY_ONLY_COMPATIBLE");
    }

    @Test
    void noEligibleVehiclesReturnsEmptyResultAndEntireResidual()
    {
        Fixture f = new Fixture();
        var a = f.security("A", 10000);
        f.root.addAssignment(new Assignment(a));
        f.taxonomy.setUsedForRebalancing(a, false);
        var preview = f.preview(1000);
        assertThat(preview.adjustments()).isEmpty();
        assertThat(preview.solverStatus().name()).isEqualTo("NO_ADJUSTMENTS");
        assertThat(preview.residual().amount()).isEqualByComparingTo("10");
        assertThat(preview.compatibility().name()).isEqualTo("BUY_ONLY_COMPATIBLE");
    }

    @Test
    void validatesCurrencyPrecisionRangeRequiredAmountAndTaxonomy()
    {
        Fixture f = new Fixture();
        var service = f.service();
        assertThatThrownBy(() -> service.rebalancePreview(f.taxonomy.getId(), request("USD", "1")))
                        .hasMessageContaining("workspace currency EUR");
        for (String amount : new String[] { "0.001", "1000000000000000000000" })
            assertThatThrownBy(() -> service.rebalancePreview(f.taxonomy.getId(), request("EUR", amount)))
                            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("precision and range");
        assertThatThrownBy(() -> service.rebalancePreview(f.taxonomy.getId(), null)).hasMessageContaining("required");
        assertThatThrownBy(() -> service.rebalancePreview(f.taxonomy.getId(), new RebalancePreviewRequest(null)))
                        .hasMessageContaining("required");
        assertThatThrownBy(() -> service.rebalancePreview("missing", request("EUR", "1")))
                        .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void rejectsUndefinedZeroWeightRecursionInsteadOfPassingNanToSolver()
    {
        Fixture f = new Fixture();
        f.child(f.root, "A", 0).addAssignment(new Assignment(f.security("A", 0)));
        assertThatThrownBy(() -> f.preview(1000)).isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining("sum to zero");
    }

    private static void compareWithPp(RebalancePreview preview, long amount, RebalancingConstraint... constraints)
    {
        FixedSumRebalancer expected = new FixedSumRebalancer(Money.of("EUR", amount));
        for (var constraint : constraints) expected.addConstraint(constraint);
        var solution = expected.solve();
        assertThat(preview.adjustments()).hasSize(solution.getInvestmentVehicles().size());
        for (var vehicle : solution.getInvestmentVehicles())
            adjustment(preview, vehicle, solution.getMoney(vehicle).getAmount(), solution.isExact(vehicle), solution.isAmbigous(vehicle));
    }

    private static void adjustment(RebalancePreview preview, InvestmentVehicle vehicle, long cents, boolean exact, boolean ambiguous)
    {
        assertThat(preview.adjustments()).filteredOn(row -> row.investmentVehicleId().equals(vehicle.getUUID()))
                        .singleElement().satisfies(row -> {
                            assertThat(row.adjustment().amount()).isEqualByComparingTo(BigDecimal.valueOf(cents, 2));
                            assertThat(row.exact()).isEqualTo(exact);
                            assertThat(row.ambiguous()).isEqualTo(ambiguous);
                        });
    }

    private static RebalancePreviewRequest request(String currency, String amount)
    {
        return new RebalancePreviewRequest(new MoneyValue(new BigDecimal(amount), currency));
    }

    private static final class Fixture
    {
        final Client client = new Client();
        final Taxonomy taxonomy = new Taxonomy("Allocation");
        final Classification root = new Classification(null, "root", "Root");
        final Portfolio portfolio = new Portfolio("Portfolio");
        Fixture()
        {
            client.setBaseCurrency("EUR");
            client.addPortfolio(portfolio);
            taxonomy.setRootNode(root);
            client.addTaxonomy(taxonomy);
        }
        Classification child(Classification parent, String name, int weight)
        {
            var child = new Classification(parent, name, name);
            child.setWeight(weight);
            parent.addChild(child);
            return child;
        }
        Security security(String name, long cents)
        {
            var security = new Security(name, "EUR");
            client.addSecurity(security);
            if (cents != 0)
            {
                security.addPrice(new SecurityPrice(LocalDate.now(), cents * (Values.Quote.factor() / Values.Amount.factor())));
                portfolio.addTransaction(new PortfolioTransaction(LocalDate.now().atStartOfDay(), "EUR", cents, security,
                                Values.Share.factorize(1), PortfolioTransaction.Type.DELIVERY_INBOUND, 0, 0));
            }
            return security;
        }
        Account account(String name, long cents)
        {
            var account = new Account(name);
            account.setCurrencyCode("EUR");
            account.addTransaction(new AccountTransaction(LocalDate.now().atStartOfDay(), "EUR", cents, null,
                            AccountTransaction.Type.DEPOSIT));
            client.addAccount(account);
            return account;
        }
        TaxonomyService service() { return new TaxonomyService(client, new ExchangeRateProviderFactory(client)); }
        RebalancePreview preview(long cents)
        {
            return service().rebalancePreview(taxonomy.getId(), new RebalancePreviewRequest(
                            new MoneyValue(BigDecimal.valueOf(cents, 2), "EUR")));
        }
    }
}
