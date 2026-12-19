package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;

import org.junit.jupiter.api.Test;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Classification;
import name.abuchen.portfolio.model.Classification.Assignment;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.SecurityPrice;
import name.abuchen.portfolio.model.Taxonomy;
import name.abuchen.portfolio.money.CurrencyConverter;
import name.abuchen.portfolio.money.CurrencyConverterImpl;
import name.abuchen.portfolio.money.ExchangeRate;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.snapshot.ClientSnapshot;

/**
 * Golden values derived from upstream cde4fd6d0 TaxonomyModel.visitActuals(),
 * addUnassigned(), hasWeightError() and RecalculateTargetsAttachedModel.recalculate().
 * Like upstream TaxonomyModelTest, fixtures use actual PP Client/Assignment and
 * snapshot positions. No expectations are taken from GroupByTaxonomy or the old
 * TaxonomyService; no desktop/UI dependency is introduced for these tests.
 */
class TaxonomyAllocationParityTest
{
    static final LocalDate DATE = LocalDate.of(2024, 1, 31);

    @Test
    void simpleTopLevelAndNestedTargets()
    {
        Fixture f = new Fixture();
        Classification stocks = f.child(f.root, "Stocks", 6000);
        Classification cash = f.child(f.root, "Cash", 4000);
        Classification tech = f.child(stocks, "Technology", 10000);
        tech.addAssignment(new Assignment(f.security("A", 5000)));
        cash.addAssignment(new Assignment(f.account("EUR", 15000)));
        var result = f.calculate();
        amounts(result.root, 20000, 20000);
        amounts(result.nodes.get("Stocks"), 5000, 12000);
        amounts(result.nodes.get("Technology"), 5000, 12000);
        amounts(result.nodes.get("Cash"), 15000, 8000);
        assertThat(result.unassignedValue.getAmount()).isZero();
        assertThat(result.warnings).isEmpty();
    }

    @Test
    void rootAssignmentsAreClassifiedAndReserveActualValueBeforeChildTargets()
    {
        Fixture f = new Fixture();
        f.root.addAssignment(new Assignment(f.security("Root security", 3000)));
        f.root.addAssignment(new Assignment(f.account("EUR", 2000)));
        Classification child = f.child(f.root, "Child", 10000);
        child.addAssignment(new Assignment(f.security("Child security", 5000)));
        var result = f.calculate();
        amounts(result.root, 10000, 10000);
        amounts(result.nodes.get("Child"), 5000, 5000);
        assertThat(result.unassignedValue.getAmount()).isZero();
        var detail = f.service().getTaxonomy(f.taxonomy.getId(), DATE);
        assertThat(detail.classifiedValue().amount()).isEqualByComparingTo("100.00");
        assertThat(detail.root().targetValue().amount()).isEqualByComparingTo("100.00");
        assertThat(f.service().getClassification(f.taxonomy.getId(), "root", DATE).contributions())
                        .hasSize(3).filteredOn(c -> !c.nested()).hasSize(2);
    }

    @Test
    void internalDirectSecurityAndCashAssignmentsReduceChildTargets()
    {
        Fixture f = new Fixture();
        Classification parent = f.child(f.root, "Parent", 8000);
        Classification other = f.child(f.root, "Other", 2000);
        Classification left = f.child(parent, "Left", 6000);
        Classification right = f.child(parent, "Right", 4000);
        parent.addAssignment(new Assignment(f.security("Direct security", 1000)));
        parent.addAssignment(new Assignment(f.account("EUR", 1000)));
        left.addAssignment(new Assignment(f.security("Left security", 3000)));
        right.addAssignment(new Assignment(f.security("Right security", 1000)));
        other.addAssignment(new Assignment(f.security("Other security", 4000)));
        var result = f.calculate();
        amounts(result.nodes.get("Parent"), 6000, 8000);
        // PP distributes 8000 - 2000 direct actuals, not all 8000.
        amounts(result.nodes.get("Left"), 3000, 3600);
        amounts(result.nodes.get("Right"), 1000, 2400);
        amounts(result.nodes.get("Other"), 4000, 2000);
    }

    @Test
    void splitAssignmentsRoundPerAssignmentAndAggregateBeforeTargets()
    {
        Fixture f = new Fixture();
        Security security = f.security("A", 101);
        Classification europe = f.child(f.root, "Europe", 5000);
        Classification america = f.child(f.root, "America", 5000);
        europe.addAssignment(new Assignment(security, 6000));
        america.addAssignment(new Assignment(security, 4000));
        var result = f.calculate();
        amounts(result.nodes.get("Europe"), 61, 51);
        amounts(result.nodes.get("America"), 40, 51);
        amounts(result.root, 101, 101);
        var detail = f.service().getTaxonomy(f.taxonomy.getId(), DATE);
        assertThat(detail.root().children().getFirst().deviationValue().amount()).isEqualByComparingTo("0.10");
        assertThat(detail.root().children().get(1).deviationValue().amount()).isEqualByComparingTo("-0.11");
    }

    @Test
    void duplicateAssignmentsInOneCategoryAreNotMergedBeforeRounding()
    {
        Fixture f = new Fixture();
        Security security = f.security("One cent", 1);
        Classification category = f.child(f.root, "Category", 10000);
        category.addAssignment(new Assignment(security, 5000));
        category.addAssignment(new Assignment(security, 5000));
        var result = f.calculate();
        // Desktop rounds each half cent up. GroupByTaxonomy would merge first.
        amounts(result.root, 2, 2);
        amounts(result.nodes.get("Category"), 2, 2);
        var detail = f.service().getTaxonomy(f.taxonomy.getId(), DATE);
        assertThat(detail.totalValue().amount()).isEqualByComparingTo("0.01");
        assertThat(detail.classifiedValue().amount()).isEqualByComparingTo("0.02");
        assertThat(detail.root().percentage()).isEqualByComparingTo("2");
        assertThat(f.service().getClassification(f.taxonomy.getId(), "Category", DATE).contributions())
                        .hasSize(2).allSatisfy(c -> assertThat(c.contributionValue().amount()).isEqualByComparingTo("0.01"));
    }

    @Test
    void unassignedRemainderIsRoundedIndependentlyAndExcludedFromTargets()
    {
        Fixture f = new Fixture();
        Classification child = f.child(f.root, "Child", 10000);
        child.addAssignment(new Assignment(f.security("A", 1), 5000));
        f.account("EUR", 1000); // Cash stays unassigned unless explicitly assigned.
        var result = f.calculate();
        amounts(result.root, 1, 1);
        amounts(result.nodes.get("Child"), 1, 1);
        assertThat(result.unassignedValue.getAmount()).isEqualTo(1001);
        var detail = f.service().getTaxonomy(f.taxonomy.getId(), DATE);
        assertThat(detail.totalValue().amount()).isEqualByComparingTo("10.01");
        assertThat(detail.classifiedValue().amount()).isEqualByComparingTo("0.01");
        assertThat(detail.unassignedValue().amount()).isEqualByComparingTo("10.01");
        assertThat(f.service().getClassification(f.taxonomy.getId(), Classification.UNASSIGNED_ID, DATE)
                        .contributions()).hasSize(2);
        assertThat(result.warnings).isEmpty(); // Partial exposure is valid in PP.
    }

    @Test
    void nestedTargetsPropagateRoundedParentTargets()
    {
        Fixture f = new Fixture();
        f.root.addAssignment(new Assignment(f.security("Direct", 1)));
        Classification parent = f.child(f.root, "Parent", 5000);
        f.child(f.root, "Other", 5000);
        Classification leaf = f.child(parent, "Leaf", 5000);
        f.child(parent, "Sibling", 5000);
        leaf.addAssignment(new Assignment(f.security("A", 5)));
        var result = f.calculate();
        amounts(result.root, 6, 6);
        amounts(result.nodes.get("Parent"), 5, 3); // (6 - 1) / 2 rounds to 3
        amounts(result.nodes.get("Leaf"), 5, 2);   // 3 / 2 rounds to 2
    }

    @Test
    void invalidChildWeightsWarnWithoutNormalizing()
    {
        for (int secondWeight : new int[] { 2000, 6000 })
        {
            Fixture f = new Fixture();
            Classification a = f.child(f.root, "A", 6000);
            f.child(f.root, "B", secondWeight);
            a.addAssignment(new Assignment(f.security("A", 10000)));
            var result = f.calculate();
            amounts(result.nodes.get("A"), 10000, 6000);
            amounts(result.nodes.get("B"), 0, secondWeight);
            assertThat(f.service().getTaxonomy(f.taxonomy.getId(), DATE).warnings())
                            .contains("Child target weights must total 100% for root");
        }
    }

    @Test
    void overassignedVehicleWarnsAndKeepsDesktopActuals()
    {
        Fixture f = new Fixture();
        Security a = f.security("A", 10000);
        Classification left = f.child(f.root, "Left", 5000);
        Classification right = f.child(f.root, "Right", 5000);
        left.addAssignment(new Assignment(a, 8000));
        right.addAssignment(new Assignment(a, 6000));
        var result = f.calculate();
        amounts(result.root, 14000, 14000);
        amounts(result.nodes.get("Left"), 8000, 7000);
        assertThat(result.unassignedValue.getAmount()).isZero();
        assertThat(result.warnings).contains("Assignment weights exceed 100% for A");
    }

    @Test
    void negativeWeightsAreDiagnosedWithoutClampingDesktopResults()
    {
        Fixture f = new Fixture();
        Classification child = f.child(f.root, "Child", -1000);
        child.addAssignment(new Assignment(f.account("EUR", 10000), -1000));
        var result = f.calculate();
        amounts(result.root, -1000, -1000);
        amounts(result.nodes.get("Child"), -1000, 100);
        assertThat(result.unassignedValue.getAmount()).isEqualTo(11000);
        assertThat(result.warnings).contains("Target weight outside 0–100% for Child",
                        "Assignment weight outside 0–100% for EUR cash",
                        "Child target weights must total 100% for root");
    }

    @Test
    void invalidRootWeightIsAppliedAndExposedInsteadOfForcedToOneHundredPercent()
    {
        Fixture f = new Fixture();
        f.root.setWeight(5000);
        f.root.addAssignment(new Assignment(f.security("A", 10000)));
        var detail = f.service().getTaxonomy(f.taxonomy.getId(), DATE);
        assertThat(detail.root().configuredWeight()).isEqualByComparingTo("0.5");
        assertThat(detail.root().targetValue().amount()).isEqualByComparingTo("50.00");
        assertThat(detail.warnings()).contains("Taxonomy root target weight must be 100%");
    }

    @Test
    void malformedTreesFailBeforeRecursionAndParentMismatchWarns()
    {
        Fixture f = new Fixture();
        Classification child = f.child(f.root, "Child", 10000);
        child.setParent(null);
        assertThat(f.calculate().warnings).contains("Inconsistent classification parent for Child");
        child.getChildren().add(f.root);
        assertThatThrownBy(f::calculate).isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining("Inconsistent taxonomy structure");
    }

    @Test
    void zeroSnapshotDenominatorsRemainUnavailable()
    {
        Fixture f = new Fixture();
        var root = f.service().getTaxonomy(f.taxonomy.getId(), DATE).root();
        assertThat(root.currentValue().amount()).isZero();
        assertThat(root.targetValue().amount()).isZero();
        assertThat(root.percentage()).isNull();
        assertThat(root.targetPercentage()).isNull();
        assertThat(root.deviationPercentage()).isNull();
    }

    @Test
    void foreignCashConvertsBeforeAssignmentRoundingUsingPpConverter()
    {
        Fixture f = new Fixture();
        Account dollars = f.account("USD", 5);
        Classification a = f.child(f.root, "A", 5000);
        Classification b = f.child(f.root, "B", 5000);
        a.addAssignment(new Assignment(dollars, 5000));
        b.addAssignment(new Assignment(dollars, 5000));
        CurrencyConverter converter = new CurrencyConverter()
        {
            public String getTermCurrency() { return "EUR"; }
            public ExchangeRate getRate(LocalDate date, String currency)
            {
                return new ExchangeRate(date, new BigDecimal("0.5"));
            }
            public CurrencyConverter with(String currency) { return this; }
        };
        // PP CurrencyConverter rounds USD 0.05 * 0.5 HALF_DOWN to EUR 0.02,
        // then desktop visitActuals rounds each 50% assignment to EUR 0.01.
        var result = new TaxonomyAllocation(f.client, f.taxonomy, ClientSnapshot.create(f.client, converter, DATE));
        amounts(result.root, 2, 2);
        amounts(result.nodes.get("A"), 1, 1);
        amounts(result.nodes.get("B"), 1, 1);
    }

    private static void amounts(TaxonomyAllocation.Node node, long actual, long target)
    {
        assertThat(node.actual.getAmount()).as(node.classification.getName() + " actual").isEqualTo(actual);
        assertThat(node.target.getAmount()).as(node.classification.getName() + " target").isEqualTo(target);
    }

    private static final class Fixture
    {
        final Client client = new Client();
        final Taxonomy taxonomy = new Taxonomy("Allocation");
        final Classification root = new Classification(null, "root", "root");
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
            Classification child = new Classification(parent, name, name);
            child.setWeight(weight);
            parent.addChild(child);
            return child;
        }

        Security security(String name, long cents)
        {
            Security security = new Security(name, "EUR");
            security.addPrice(new SecurityPrice(DATE, cents * (Values.Quote.factor() / Values.Amount.factor())));
            client.addSecurity(security);
            portfolio.addTransaction(new PortfolioTransaction(DATE.atStartOfDay(), "EUR", cents, security,
                            Values.Share.factorize(1), PortfolioTransaction.Type.DELIVERY_INBOUND, 0, 0));
            return security;
        }

        Account account(String currency, long cents)
        {
            Account account = new Account(currency + " cash");
            account.setCurrencyCode(currency);
            account.addTransaction(new AccountTransaction(DATE.atStartOfDay(), currency, cents, null,
                            AccountTransaction.Type.DEPOSIT));
            client.addAccount(account);
            return account;
        }

        TaxonomyService service()
        {
            return new TaxonomyService(client, new ExchangeRateProviderFactory(client));
        }

        TaxonomyAllocation calculate()
        {
            var converter = new CurrencyConverterImpl(new ExchangeRateProviderFactory(client), "EUR");
            return new TaxonomyAllocation(client, taxonomy, ClientSnapshot.create(client, converter, DATE));
        }
    }
}
