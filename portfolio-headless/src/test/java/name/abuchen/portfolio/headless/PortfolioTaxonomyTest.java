package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.LocalDateTime;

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
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.money.Values;

class PortfolioTaxonomyTest
{
    private static final LocalDate DATE = LocalDate.parse("2024-01-31");

    @Test
    void listsMultipleTaxonomiesAndReportsTreeMetadata()
    {
        Fixture fixture = fixture();
        Taxonomy second = taxonomy("Regions", "regions-root");
        fixture.client.addTaxonomy(second);

        var taxonomies = fixture.service.getTaxonomies();

        assertThat(taxonomies).extracting(ApiDtos.TaxonomyInfo::name).containsExactly("Asset allocation", "Regions");
        assertThat(taxonomies.getFirst().classificationCount()).isEqualTo(4);
        assertThat(taxonomies.getFirst().hasAssignments()).isTrue();
        assertThat(taxonomies.get(1).hasAssignments()).isFalse();
    }

    @Test
    void preservesNestedHierarchyAndDesktopTargetValues()
    {
        Fixture fixture = fixture();
        var detail = fixture.taxonomyService.getTaxonomy(fixture.taxonomy.getId(), DATE);

        assertThat(detail.totalValue().amount()).isEqualByComparingTo("200.00");
        assertThat(detail.classifiedValue().amount()).isEqualByComparingTo("150.00");
        assertThat(detail.unassignedValue().amount()).isEqualByComparingTo("50.00");
        assertThat(detail.root().children()).hasSize(2);
        var stocks = detail.root().children().getFirst();
        assertThat(stocks.name()).isEqualTo("Stocks");
        assertThat(stocks.currentValue().amount()).isEqualByComparingTo("50.00");
        assertThat(stocks.percentage()).isEqualByComparingTo("0.25");
        assertThat(stocks.targetPercentage()).isEqualByComparingTo("0.45");
        assertThat(stocks.targetValue().amount()).isEqualByComparingTo("90.00");
        assertThat(stocks.deviationValue().amount()).isEqualByComparingTo("-40.00");
        assertThat(stocks.deviationPercentage()).isEqualByComparingTo("-0.20");
        assertThat(stocks.children()).singleElement().satisfies(technology -> {
            assertThat(technology.name()).isEqualTo("Technology");
            assertThat(technology.currentValue().amount()).isEqualByComparingTo("50.00");
        });
        assertThat(detail.root().children().get(1).currentValue().amount()).isEqualByComparingTo("100.00");
    }

    @Test
    void exposesWeightedSecurityAccountAndUnassignedContributions()
    {
        Fixture fixture = fixture();

        var technology = fixture.taxonomyService.getClassification(fixture.taxonomy.getId(), "technology", DATE);
        assertThat(technology.contributions()).singleElement().satisfies(contribution -> {
            assertThat(contribution.type()).isEqualTo("SECURITY");
            assertThat(contribution.assignmentWeight()).isEqualByComparingTo("0.5");
            assertThat(contribution.contributionValue().amount()).isEqualByComparingTo("50.00");
        });

        var cash = fixture.taxonomyService.getClassification(fixture.taxonomy.getId(), "cash", DATE);
        assertThat(cash.contributions()).singleElement().satisfies(contribution -> {
            assertThat(contribution.type()).isEqualTo("ACCOUNT");
            assertThat(contribution.assignmentWeight()).isEqualByComparingTo("1.0");
            assertThat(contribution.contributionValue().amount()).isEqualByComparingTo("100.00");
        });

        var unassigned = fixture.taxonomyService.getClassification(fixture.taxonomy.getId(),
                        Classification.UNASSIGNED_ID, DATE);
        assertThat(unassigned.unassigned()).isTrue();
        assertThat(unassigned.currentValue().amount()).isEqualByComparingTo("50.00");
        assertThat(unassigned.contributions()).singleElement()
                        .extracting(ApiDtos.ClassificationContribution::assignmentWeight)
                        .isEqualTo(new java.math.BigDecimal("0.5"));
    }

    @Test
    void rejectsUnknownTaxonomyAndClassification()
    {
        Fixture fixture = fixture();

        assertThatThrownBy(() -> fixture.service.getTaxonomy("missing"))
                        .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> fixture.service.getClassification(fixture.taxonomy.getId(), "missing"))
                        .isInstanceOf(ResourceNotFoundException.class);
    }

    private static Fixture fixture()
    {
        Client client = new Client();
        Account account = new Account("Cash account");
        account.setCurrencyCode("EUR");
        account.addTransaction(new AccountTransaction(DATE.minusDays(2).atStartOfDay(), "EUR",
                        Values.Amount.factorize(100), null, AccountTransaction.Type.DEPOSIT));
        client.addAccount(account);

        Security security = new Security("Example security", null, "EXM", null);
        security.setCurrencyCode("EUR");
        security.addPrice(new SecurityPrice(DATE.minusDays(1), Values.Quote.factorize(10)));
        client.addSecurity(security);

        Portfolio portfolio = new Portfolio("Brokerage");
        portfolio.setReferenceAccount(account);
        portfolio.addTransaction(new PortfolioTransaction(LocalDateTime.of(2024, 1, 1, 0, 0), "EUR",
                        Values.Amount.factorize(100), security, Values.Share.factorize(10),
                        PortfolioTransaction.Type.DELIVERY_INBOUND, 0, 0));
        client.addPortfolio(portfolio);

        Taxonomy taxonomy = taxonomy("Asset allocation", "root");
        Classification stocks = classification(taxonomy.getRoot(), "stocks", "Stocks", 60);
        Classification cash = classification(taxonomy.getRoot(), "cash", "Cash", 40);
        Classification technology = classification(stocks, "technology", "Technology", 100);
        technology.addAssignment(new Assignment(security, Classification.ONE_HUNDRED_PERCENT / 2));
        cash.addAssignment(new Assignment(account));
        client.addTaxonomy(taxonomy);

        var service = new PortfolioService(client);
        return new Fixture(client, taxonomy, service,
                        new TaxonomyService(client, new ExchangeRateProviderFactory(client)));
    }

    private static Taxonomy taxonomy(String name, String rootId)
    {
        Taxonomy taxonomy = new Taxonomy(name);
        taxonomy.setRootNode(new Classification(null, rootId, name));
        return taxonomy;
    }

    private static Classification classification(Classification parent, String id, String name, int percentage)
    {
        Classification classification = new Classification(parent, id, name);
        classification.setWeight(percentage * Values.Weight.factor());
        parent.addChild(classification);
        return classification;
    }

    private record Fixture(Client client, Taxonomy taxonomy, PortfolioService service, TaxonomyService taxonomyService)
    {
    }
}
