package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.List;

import org.junit.jupiter.api.Test;

import name.abuchen.portfolio.headless.ApiDtos.MoneyValue;
import name.abuchen.portfolio.headless.ApiDtos.RebalancePreview;
import name.abuchen.portfolio.headless.ApiDtos.RebalancePreviewRequest;
import name.abuchen.portfolio.money.CurrencyConverterImpl;
import name.abuchen.portfolio.snapshot.ClientSnapshot;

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

class NewMoneyAllocationTest
{
    @Test
    void exactBudgetCanReachTargetsAndUpdatesTargetBase()
    {
        Fixture f = new Fixture();
        var a = f.security("A", 10000);
        var b = f.security("B", 0);
        f.child(f.root, "A", 5000).addAssignment(new Assignment(a));
        f.child(f.root, "B", 5000).addAssignment(new Assignment(b));
        var p = f.preview(10000);
        budget(p, 10000);
        purchase(p, b, 10000);
        assertThat(p.optimization().exactTargetReachable()).isTrue();
        assertThat(p.optimization().errorAfter()).isZero();
        assertThat(p.optimization().improvement()).isPositive();
        assertThat(p.optimization().projectedPortfolioValue().amount()).isEqualByComparingTo("200");
        var effect = p.optimization().classifications().stream().filter(c -> c.id().equals("B")).findFirst().orElseThrow();
        assertThat(effect.targetBefore().amount()).isEqualByComparingTo("50");
        assertThat(effect.targetAfter().amount()).isEqualByComparingTo("100");
        assertThat(effect.percentageAfter()).isEqualByComparingTo("0.5");
    }

    @Test
    void insufficientInvestmentIsSuccessfulButDoesNotClaimTargetsReached()
    {
        Fixture f = new Fixture();
        var a = f.security("A", 10000);
        var b = f.security("B", 0);
        f.child(f.root, "A", 5000).addAssignment(new Assignment(a));
        f.child(f.root, "B", 5000).addAssignment(new Assignment(b));
        var p = f.preview(4000);
        budget(p, 4000); purchase(p, b, 4000);
        assertThat(p.optimization().exactTargetReachable()).isFalse();
        assertThat(p.optimization().improvement()).isPositive();
    }

    @Test
    void pathological2000EuroBudgetWithManyAmbiguousSecuritiesNeverCreatesOffsettingTrades()
    {
        Fixture f = new Fixture();
        var us = f.child(f.root, "US", 5000);
        var eu = f.child(f.root, "Europe", 5000);
        us.addAssignment(new Assignment(f.security("Overweight", 90000000)));
        for (int i = 0; i < 40; i++) eu.addAssignment(new Assignment(f.security("Interchangeable " + i, 10000)));
        var p = f.preview(200000);
        budget(p, 200000);
        assertThat(p.adjustments()).hasSize(1);
        assertThat(p.optimization().exactTargetReachable()).isFalse();
        assertThat(p.optimization().improvement()).isPositive();
        var again = f.preview(200000);
        assertThat(again.adjustments()).isEqualTo(p.adjustments());
    }

    @Test
    void twoThousandEurosIntoTwoHundredThousandEuroPortfolioWithManySplitHoldings()
    {
        Fixture f = new Fixture();
        var left = f.child(f.root, "Left", 5000);
        var right = f.child(f.root, "Right", 5000);
        for (int i = 0; i < 50; i++)
        {
            var security = f.security("Split " + i, 400000);
            int weight = 5000 + (i % 5) * 1000;
            left.addAssignment(new Assignment(security, weight));
            right.addAssignment(new Assignment(security, 10000 - weight));
        }
        var preview = f.preview(200000);
        budget(preview, 200000);
        assertThat(preview.currentTotalValue().amount()).isEqualByComparingTo("200000");
        assertThat(preview.optimization().improvement()).isPositive();
        assertThat(f.preview(200000).adjustments()).isEqualTo(preview.adjustments());
    }

    @Test
    void nestedTargetsIncludeDirectInternalAndRootAssignmentsInPpRecursion()
    {
        Fixture f = new Fixture();
        var rootCash = f.account("Root cash", 2000);
        var internalCash = f.account("Internal cash", 3000);
        var a = f.security("A", 10000);
        var b = f.security("B", 0);
        f.root.addAssignment(new Assignment(rootCash));
        var parent = f.child(f.root, "Parent", 10000);
        parent.addAssignment(new Assignment(internalCash));
        f.child(parent, "A", 5000).addAssignment(new Assignment(a));
        f.child(parent, "B", 5000).addAssignment(new Assignment(b));
        var p = f.preview(10000);
        budget(p, 10000); purchase(p, b, 10000);
        assertThat(p.optimization().exactTargetReachable()).isTrue();
        var effects = p.optimization().classifications();
        assertThat(effects).filteredOn(c -> c.id().equals("Parent")).singleElement().satisfies(c -> {
            assertThat(c.targetAfter().amount()).isEqualByComparingTo("230");
            assertThat(c.percentageAfter()).isEqualByComparingTo("0.92");
        });
        assertThat(effects).filteredOn(c -> c.id().equals("B")).singleElement()
                        .satisfies(c -> assertThat(c.targetAfter().amount()).isEqualByComparingTo("100"));
    }

    @Test
    void ppEffectsMatchProjectionForNestedRootInternalAndOverlappingSplitAssignments()
    {
        Fixture f = new Fixture();
        var a = f.security("Split", 10000);
        var b = f.account("Cash", 2000);
        f.root.addAssignment(new Assignment(a, 1000));
        var parent = f.child(f.root, "Parent", 10000);
        parent.addAssignment(new Assignment(a, 2000));
        var left = f.child(parent, "Left", 6000);
        var right = f.child(parent, "Right", 4000);
        left.addAssignment(new Assignment(a, 5000));
        right.addAssignment(new Assignment(a, 2000));
        left.addAssignment(new Assignment(b, 3000));
        right.addAssignment(new Assignment(b, 4000)); // 30% remains unassigned.
        var snapshot = ClientSnapshot.create(f.client, new CurrencyConverterImpl(new ExchangeRateProviderFactory(f.client), "EUR"), LocalDate.now());
        var before = new TaxonomyAllocation(f.client, f.taxonomy, snapshot);
        var coefficients = before.purchaseEffects(List.of(a, b));
        assertThat(coefficients.exposure()[0]).containsExactly(10000, 7000);
        // A's direct root/internal exposure is removed before child targets.
        assertThat(coefficients.deviation()[2][0]).isCloseTo(.08, org.assertj.core.data.Offset.offset(1e-12));
        assertThat(coefficients.deviation()[2][1]).isCloseTo(-.12, org.assertj.core.data.Offset.offset(1e-12));
        for (int i = 0; i < 2; i++)
        {
            var after = new TaxonomyAllocation(f.client, f.taxonomy, snapshot,
                            Map.of(List.of(a, b).get(i), Money.of("EUR", 10000)));
            int row = 0;
            for (var node : before.nodes.values())
            {
                var next = after.nodes.get(node.classification.getId());
                long change = next.actual.subtract(next.target).getAmount() - node.actual.subtract(node.target).getAmount();
                assertThat((double) change).isCloseTo(coefficients.deviation()[row++][i] * 10000,
                                org.assertj.core.data.Offset.offset(1e-8));
            }
        }
        budget(f.preview(10001), 10001);
    }

    @Test
    void splitAndOverlappingProfilesAreOptimizedJointly()
    {
        Fixture f = new Fixture();
        var a = f.security("60/40", 10000);
        var b = f.security("20/80", 0);
        var left = f.child(f.root, "Left", 5000);
        var right = f.child(f.root, "Right", 5000);
        left.addAssignment(new Assignment(a, 6000)); right.addAssignment(new Assignment(a, 4000));
        left.addAssignment(new Assignment(b, 2000)); right.addAssignment(new Assignment(b, 8000));
        var p = f.preview(10000);
        budget(p, 10000); purchase(p, b, 5000); purchase(p, a, 5000);
        assertThat(p.optimization().exactTargetReachable()).isTrue();
    }

    @Test
    void assignedCashIsEligibleButExistingAndUnassignedCashAreNotNewBudget()
    {
        Fixture f = new Fixture();
        var a = f.security("A", 10000);
        var cash = f.account("Assigned cash", 1000);
        f.account("Unassigned cash", 8000);
        f.child(f.root, "A", 5000).addAssignment(new Assignment(a));
        f.child(f.root, "Cash", 5000).addAssignment(new Assignment(cash));
        var p = f.preview(4000);
        budget(p, 4000); purchase(p, cash, 4000);
        assertThat(p.currentTotalValue().amount()).isEqualByComparingTo("190");
        assertThat(p.optimization().projectedPortfolioValue().amount()).isEqualByComparingTo("230");
        assertThat(p.optimization().projectedUnassignedValue().amount()).isEqualByComparingTo("80");
        assertThat(p.adjustments().getFirst().type()).isEqualTo("ACCOUNT");
    }

    @Test
    void exclusionsApplyAtRootInternalAndLeafWhileTheirActualsStillCount()
    {
        Fixture f = new Fixture();
        var excludedRoot = f.account("Root", 2000);
        var excludedInternal = f.account("Internal", 3000);
        var excludedLeaf = f.security("Leaf", 10000);
        f.root.addAssignment(new Assignment(excludedRoot));
        var parent = f.child(f.root, "Parent", 10000);
        parent.addAssignment(new Assignment(excludedInternal));
        f.child(parent, "A", 5000).addAssignment(new Assignment(excludedLeaf));
        var b = f.security("B", 0);
        f.child(parent, "B", 5000).addAssignment(new Assignment(b));
        for (var v : List.of(excludedRoot, excludedInternal, excludedLeaf)) f.taxonomy.setUsedForRebalancing(v, false);
        var p = f.preview(1000);
        budget(p, 1000); purchase(p, b, 1000);
        assertThat(p.adjustments()).hasSize(1);
        assertThat(p.currentTotalValue().amount()).isEqualByComparingTo("150");
    }

    @Test
    void centsAreVisibleAndSpendExactlyEvenFromAnEmptyPortfolio()
    {
        for (long amount : new long[] { 1, 2, 101, 200001 })
        {
            Fixture f = new Fixture();
            f.child(f.root, "A", 3333).addAssignment(new Assignment(f.security("A", 0)));
            f.child(f.root, "B", 6667).addAssignment(new Assignment(f.security("B", 0)));
            var p = f.preview(amount);
            budget(p, amount);
            assertThat(p.optimization().errorBefore()).isNull();
            assertThat(p.optimization().exactTargetReachable()).isTrue();
            assertThat(f.preview(amount).adjustments()).isEqualTo(p.adjustments());
        }
    }

    @Test
    void fractionalAssignmentsAreRevaluedOnWholePostPurchaseValueWithPpRounding()
    {
        Fixture f = new Fixture();
        var a = f.security("Partial", 1);
        f.child(f.root, "A", 10000).addAssignment(new Assignment(a, 5000));
        var p = f.preview(1);
        budget(p, 1);
        // Round((1+1)*50%)=1, not round(1*50%)+round(1*50%)=2.
        assertThat(p.optimization().classifications()).allSatisfy(c -> {
            assertThat(c.actualAfter().amount()).isEqualByComparingTo("0.01");
            assertThat(c.targetAfter().amount()).isEqualByComparingTo("0.01");
        });
        assertThat(p.optimization().projectedUnassignedValue().amount()).isEqualByComparingTo("0.01");
    }

    @Test
    void noEligibleAndInvalidWeightsReturnClearUnsupportedPreview()
    {
        Fixture f = new Fixture();
        f.account("Unassigned", 1000);
        var p = f.preview(100);
        assertThat(p.optimization().status()).isEqualTo(ApiDtos.NewMoneyStatus.NO_ELIGIBLE_VEHICLES);
        assertThat(p.adjustments()).isEmpty();
        assertThat(p.residual().amount()).isEqualByComparingTo("1");
        assertThat(p.optimization().exactTargetReachable()).isFalse();
        f.child(f.root, "Invalid", 9000).addAssignment(new Assignment(f.security("A", 1000)));
        p = f.preview(100);
        assertThat(p.optimization().status()).isEqualTo(ApiDtos.NewMoneyStatus.INVALID_ALLOCATION);
        assertThat(p.warnings()).anyMatch(w -> w.contains("100%"));
    }

    @Test
    void excludedAndZeroWeightAssignmentsDoNotCreateEligibleVehicles()
    {
        Fixture f = new Fixture();
        var a = f.security("Excluded", 10000);
        f.root.addAssignment(new Assignment(a)); f.taxonomy.setUsedForRebalancing(a, false);
        f.root.addAssignment(new Assignment(f.security("Zero", 0), 0));
        assertThat(f.preview(100).optimization().status()).isEqualTo(ApiDtos.NewMoneyStatus.NO_ELIGIBLE_VEHICLES);
    }

    @Test
    void rootOnlyIdenticalProfilesPreferLargestHoldingThenStableIdNotNameOrOrder()
    {
        Fixture f = new Fixture();
        var a = f.security("Z largest", 10000);
        f.root.addAssignment(new Assignment(a));
        for (int i = 0; i < 20; i++) f.root.addAssignment(new Assignment(f.security("A smaller", 100)));
        var p = f.preview(1);
        budget(p, 1); purchase(p, a, 1);
        assertThat(p.adjustments()).hasSize(1);
    }

    @Test
    void foreignValuationAndPostPurchaseSplitRoundingUseThePpSnapshot()
    {
        Fixture f = new Fixture();
        var dollars = new Account("Dollar cash");
        dollars.setCurrencyCode("USD");
        dollars.addTransaction(new AccountTransaction(LocalDate.now().atStartOfDay(), "USD", 5, null,
                        AccountTransaction.Type.DEPOSIT));
        f.client.addAccount(dollars);
        f.child(f.root, "A", 5000).addAssignment(new Assignment(dollars, 5000));
        f.child(f.root, "B", 5000).addAssignment(new Assignment(dollars, 5000));
        var converter = new name.abuchen.portfolio.money.CurrencyConverter()
        {
            public String getTermCurrency() { return "EUR"; }
            public name.abuchen.portfolio.money.ExchangeRate getRate(LocalDate date, String currency)
            { return new name.abuchen.portfolio.money.ExchangeRate(date, new BigDecimal("0.5")); }
            public name.abuchen.portfolio.money.CurrencyConverter with(String currency) { return this; }
        };
        var snapshot = ClientSnapshot.create(f.client, converter, LocalDate.now());
        var allocation = new TaxonomyAllocation(f.client, f.taxonomy, snapshot);
        var p = new NewMoneyAllocation(f.client, f.taxonomy, snapshot, allocation, List.of()).preview(Money.of("EUR", 1));
        budget(p, 1);
        assertThat(p.currentTotalValue().amount()).isEqualByComparingTo("0.02");
        assertThat(p.optimization().projectedPortfolioValue().amount()).isEqualByComparingTo("0.03");
        // PP rounds the two 50% contributions of EUR 0.03 separately to 0.02.
        assertThat(p.optimization().classifications()).filteredOn(c -> c.parentId() != null)
                        .allSatisfy(c -> assertThat(c.actualAfter().amount()).isEqualByComparingTo("0.02"));
    }

    @Test
    void invalidNewMoneyAmountRejectedWhileLegacyFullModeRemainsSigned()
    {
        Fixture f = new Fixture();
        assertThatThrownBy(() -> f.preview(0)).hasMessageContaining("positive");
        assertThatThrownBy(() -> f.preview(-1)).hasMessageContaining("positive");
        assertThatThrownBy(() -> f.preview(Long.MAX_VALUE)).hasMessageContaining("range");
    }

    @Test
    void trulyClosedHistoricalSecurityIsNotAPurchaseCandidateButAValidHoldingIs()
    {
        Fixture f = new Fixture();
        var held = f.security("Held", 10000);
        var closed = f.security("Historical", 10000);
        // Remove the fixture's deliberate opt-in to exercise PP's default true.
        f.root.setData("rebalancing-included:" + closed.getUUID(), null);
        f.portfolio.addTransaction(new PortfolioTransaction(LocalDate.now().atStartOfDay(), "EUR", 10000, closed,
                        Values.Share.factorize(1), PortfolioTransaction.Type.SELL, 0, 0));
        f.root.addAssignment(new Assignment(held)); f.root.addAssignment(new Assignment(closed));
        var preview = f.preview(200000);
        budget(preview, 200000);
        assertThat(preview.adjustments()).hasSize(1);
        purchase(preview, held, 200000);
    }

    @Test
    void zeroShareSellKeepsPpHoldingAndProducesActionableBlockingDiagnostic()
    {
        Fixture f = new Fixture();
        var open = f.security("Asset with missing quote", 10000);
        open.removeAllPrices();
        f.root.addAssignment(new Assignment(open));
        f.portfolio.addTransaction(new PortfolioTransaction(LocalDate.now().atStartOfDay().plusHours(1), "EUR", 0, open,
                        0, PortfolioTransaction.Type.SELL, 0, 0));
        var snapshot = ClientSnapshot.create(f.client, new CurrencyConverterImpl(new ExchangeRateProviderFactory(f.client), "EUR"), LocalDate.now());
        assertThat(snapshot.getPositionsByVehicle().get(open).getPosition().getShares()).isEqualTo(Values.Share.factorize(1));
        var preview = f.preview(100);
        assertThat(preview.optimization().status()).isEqualTo(ApiDtos.NewMoneyStatus.INVALID_ALLOCATION);
        assertThat(preview.adjustments()).isEmpty();
        assertThat(preview.warnings()).anySatisfy(w -> assertThat(w).contains("calculated holding is 1 units", "Latest SELL", "zero shares"));
        // Excluding it from purchases cannot conceal invalid current valuation.
        f.taxonomy.setUsedForRebalancing(open, false);
        assertThat(f.preview(100).optimization().status()).isEqualTo(ApiDtos.NewMoneyStatus.INVALID_ALLOCATION);
    }

    @Test
    void assignedUnheldSecurityRequiresExplicitOptInAndRetiredSecurityRemainsIneligible()
    {
        Fixture f = new Fixture();
        var unheld = f.security("Unheld", 0);
        f.root.addAssignment(new Assignment(unheld));
        f.root.setData("rebalancing-included:" + unheld.getUUID(), null);
        assertThat(f.preview(100).optimization().status()).isEqualTo(ApiDtos.NewMoneyStatus.NO_ELIGIBLE_VEHICLES);
        f.taxonomy.setUsedForRebalancing(unheld, true);
        budget(f.preview(100), 100);
        unheld.setRetired(true);
        assertThat(f.preview(100).optimization().status()).isEqualTo(ApiDtos.NewMoneyStatus.NO_ELIGIBLE_VEHICLES);
    }

    private static void budget(RebalancePreview p, long cents)
    {
        assertThat(p.mode()).isEqualTo(ApiDtos.RebalanceMode.INVEST_NEW_MONEY);
        assertThat(p.optimization().status()).withFailMessage("%s", p.warnings()).isEqualTo(ApiDtos.NewMoneyStatus.OPTIMIZED);
        assertThat(p.adjustments()).allSatisfy(a -> assertThat(a.adjustment().amount()).isPositive());
        assertThat(p.adjustments().stream().map(a -> a.adjustment().amount()).reduce(BigDecimal.ZERO, BigDecimal::add))
                        .isEqualByComparingTo(BigDecimal.valueOf(cents, 2));
        assertThat(p.optimization().totalAllocated().amount()).isEqualByComparingTo(BigDecimal.valueOf(cents, 2));
        assertThat(p.residual().amount()).isZero();
        assertThat(p.totalNegativeAdjustments().amount()).isZero();
        assertThat(p.containsNegativeAdjustments()).isFalse();
        assertThat(p.adjustments()).allSatisfy(a -> { assertThat(a.exact()).isNull(); assertThat(a.ambiguous()).isNull(); });
    }
    private static void purchase(RebalancePreview p, InvestmentVehicle vehicle, long cents)
    {
        assertThat(p.adjustments()).filteredOn(a -> a.investmentVehicleId().equals(vehicle.getUUID())).singleElement()
                        .satisfies(a -> assertThat(a.adjustment().amount()).isEqualByComparingTo(BigDecimal.valueOf(cents, 2)));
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
            // Fixtures deliberately opt in unheld purchase candidates. PP's default
            // flag alone must not make historical closed positions candidates.
            taxonomy.setUsedForRebalancing(security, true);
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
                            new MoneyValue(BigDecimal.valueOf(cents, 2), "EUR"), ApiDtos.RebalanceMode.INVEST_NEW_MONEY, null, ApiDtos.CandidatePolicy.ALL_SECURITIES));
        }
    }
}
