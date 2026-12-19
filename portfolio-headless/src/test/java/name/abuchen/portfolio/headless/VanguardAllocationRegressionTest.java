package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

class VanguardAllocationRegressionTest
{
    static final String TEST_ISIN = "XS0000000009";

    static ObjectNode product() throws Exception
    {
        try (var stream = VanguardAllocationRegressionTest.class.getResourceAsStream("/classification/vanguard-synthetic-market-allocation.json"))
        {
            return (ObjectNode) new ObjectMapper().readTree(stream).path("data").path("funds").path(0);
        }
    }

    static ClassificationSnapshot snapshot() throws Exception
    {
        return new VanguardSecurityClassificationProvider(null, null, null).parseAllocation(TEST_ISIN, product());
    }

    @Test
    void parallelVanguardCountrySchemesAreNotAddedAndRegionConservesCountryTotal() throws Exception
    {
        var product = product();
        assertThat(product.path("marketAllocation").size()).isEqualTo(5);
        var snapshot = snapshot();
        assertThat(snapshot.countryWeights()).hasSize(4);
        assertThat(snapshot.countryWeights().values().stream().reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo("100");
        assertThat(snapshot.providerMetadata()).containsEntry("holdingStatCode", "FTCTYATPCS");
        var normalized = new ClassificationNormalization().normalize(snapshot);
        for (var key : java.util.List.of(AutomaticTaxonomy.COUNTRY, AutomaticTaxonomy.REGION))
            assertThat(normalized.assignments().get(key).values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(10000);
        assertThat(normalized.assignments().get(AutomaticTaxonomy.COUNTRY)).containsKeys("South Korea", "Hong Kong", "Czechia");
        assertThat(normalized.warnings(AutomaticTaxonomy.COUNTRY)).isEmpty();
        System.out.println("CORRECTED VANGUARD REGION: " + new java.util.TreeMap<>(normalized.assignments().get(AutomaticTaxonomy.REGION)));
    }

    @Test
    void selectsLatestDateAndDeduplicatesIdenticalRowsButRejectsConflictingDuplicates() throws Exception
    {
        var product = product();
        ArrayNode rows = (ArrayNode) product.path("marketAllocation");
        var same = (ObjectNode) rows.get(0).deepCopy();
        rows.add(same.deepCopy());
        rows.add(same.deepCopy().put("date", "2025-01-01").put("fundMktPercent", 99));
        var provider = new VanguardSecurityClassificationProvider(null, null, null);
        assertThat(provider.parseAllocation(TEST_ISIN, product).countryWeights()).isEqualTo(snapshot().countryWeights());
        rows.add(same.put("fundMktPercent", 99));
        assertThatThrownBy(() -> provider.parseAllocation(TEST_ISIN, product)).hasMessageContaining("Conflicting");
    }

    @Test
    void doesNotFillMissingFundWeightsWithBenchmarkData() throws Exception
    {
        var product = product();
        for (var row : product.path("marketAllocation")) ((ObjectNode) row).putNull("fundMktPercent");
        assertThatThrownBy(() -> new VanguardSecurityClassificationProvider(null, null, null)
                        .parseAllocation(TEST_ISIN, product)).hasMessageContaining("no fund country allocation");
    }

    @Test
    void rejectsMaterialProviderOverflowInsteadOfProportionallyLimitingIt() throws Exception
    {
        var original = snapshot();
        var bad = new ClassificationSnapshot(original.provider(), original.providerKey(), original.providerVersion(),
                        original.asOfDate(), original.assetClass(), Map.of("US", new BigDecimal("120"), "JP", new BigDecimal("80")),
                        Map.of(), null, Map.of());
        assertThatThrownBy(() -> new ClassificationNormalization().normalize(bad)).hasMessageContaining("200%").hasMessageContaining("rejected");
    }

    @Test
    void permittedRoundingToleranceStillReconcilesExactlyAndDeterministically() throws Exception
    {
        var original = snapshot();
        var rounded = new ClassificationSnapshot(original.provider(), original.providerKey(), original.providerVersion(),
                        original.asOfDate(), original.assetClass(), Map.of("US", new BigDecimal("33.335"),
                                        "JP", new BigDecimal("33.335"), "DE", new BigDecimal("33.335")), Map.of(), null, Map.of());
        var normalized = new ClassificationNormalization().normalize(rounded);
        assertThat(normalized.assignments().get(AutomaticTaxonomy.REGION).values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(10000);
        assertThat(new ClassificationNormalization().normalize(rounded)).isEqualTo(normalized);
    }
}
