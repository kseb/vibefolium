package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

class ClassificationNormalizationTest
{
    private final ClassificationNormalization normalization = new ClassificationNormalization();

    @Test
    void normalizesEquityCountryRegionAndSector()
    {
        var value = normalization.normalize(snapshot("stock", Map.of("USA", amount("100")), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        Map.of("Technology", amount("100")))); //$NON-NLS-1$ //$NON-NLS-2$
        assertThat(value.assignments().get(AutomaticTaxonomy.ASSET_CLASS)).containsEntry("Equity", 10_000); //$NON-NLS-1$
        assertThat(value.assignments().get(AutomaticTaxonomy.COUNTRY)).containsEntry("United States", 10_000); //$NON-NLS-1$
        assertThat(value.assignments().get(AutomaticTaxonomy.REGION)).containsEntry("North America", 10_000); //$NON-NLS-1$
        assertThat(value.assignments().get(AutomaticTaxonomy.SECTOR)).containsEntry("Information Technology", 10_000); //$NON-NLS-1$
    }

    @Test
    void aggregatesEtfRegionsPreservesExactPpPrecisionAndLeavesRealRemainder()
    {
        var value = normalization.normalize(snapshot("Equity", //$NON-NLS-1$
                        Map.of("US", amount("70"), "Japan", amount("10"), "Germany", amount("5"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                                        "Other", amount("12")), //$NON-NLS-1$ //$NON-NLS-2$
                        Map.of("Financial Services", amount("32.345"), "Industrials", amount("27.655")))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertThat(value.assignments().get(AutomaticTaxonomy.COUNTRY)).containsEntry("United States", 7000) //$NON-NLS-1$
                        .containsEntry("Japan", 1000).containsEntry("Germany", 500).containsEntry("Other", 1200); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertThat(value.assignments().get(AutomaticTaxonomy.REGION)).containsEntry("North America", 7000) //$NON-NLS-1$
                        .containsEntry("Asia Pacific", 1000).containsEntry("Europe", 500).containsEntry("Other", 1200); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertThat(value.assignments().get(AutomaticTaxonomy.SECTOR)).containsEntry("Financials", 3235) //$NON-NLS-1$
                        .containsEntry("Industrials", 2766); //$NON-NLS-1$
        assertThat(value.warnings(AutomaticTaxonomy.COUNTRY))
                        .anyMatch(message -> message.contains("unclassified")); //$NON-NLS-1$
    }

    @Test
    void preservesExplicitOtherButLeavesUnknownCountryUnclassified()
    {
        var value = normalization.normalize(snapshot("Equity", //$NON-NLS-1$
                        Map.of("Other", amount("10"), "Unrecognized Provider Label", amount("5")), Map.of())); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertThat(value.assignments().get(AutomaticTaxonomy.COUNTRY)).containsOnlyKeys("Other"); //$NON-NLS-1$
        assertThat(value.assignments().get(AutomaticTaxonomy.REGION)).containsOnlyKeys("Other"); //$NON-NLS-1$
        assertThat(value.warnings(AutomaticTaxonomy.COUNTRY)).anyMatch(message -> message.contains("Unrecognized")); //$NON-NLS-1$
    }

    @Test
    void acceptsIsoAndCommonIssuerCountryAliasesAndDerivesTheirRegions()
    {
        var value = normalization.normalize(snapshot("Equity", Map.of( //$NON-NLS-1$
                        "Türkiye", amount("20"), "Korea, Republic of", amount("20"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                        "Romania", amount("20"), "Viet Nam", amount("20")), Map.of())); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        assertThat(value.assignments().get(AutomaticTaxonomy.COUNTRY)).containsKeys("Turkey", "South Korea", //$NON-NLS-1$ //$NON-NLS-2$
                        "Romania", "Vietnam"); //$NON-NLS-1$ //$NON-NLS-2$
        assertThat(value.assignments().get(AutomaticTaxonomy.REGION)).containsEntry("Europe", 4000) //$NON-NLS-1$
                        .containsEntry("Asia Pacific", 4000); //$NON-NLS-1$
    }

    @Test
    void parsesOfficialIsharesHoldingsWithoutUsingFundDomicile()
                    throws Exception
    {
        String csv = "Fund Holdings as of,13-Aug-2026\n" //$NON-NLS-1$
                        + "Fund Domicile,Ireland\n\n" //$NON-NLS-1$
                        + "Ticker,Name,Sector,Asset Class,Weight (%),ISIN,Location\n" //$NON-NLS-1$
                        + "AAPL,Apple,Information Technology,Equity,70.00,US0378331005,United States\n" //$NON-NLS-1$
                        + "7203,Toyota,Consumer Discretionary,Equity,10.00,JP3633400001,Japan\n" //$NON-NLS-1$
                        + "-,Cash,Cash and/or Derivatives,Cash,2.00,-,Ireland\n" //$NON-NLS-1$
                        + "The content contained herein is owned or licensed by BlackRock\n"; //$NON-NLS-1$
        var provider = new IsharesSecurityClassificationProvider(null);
        var snapshot = provider.parse("US4642863926", //$NON-NLS-1$
                        new IsharesSecurityClassificationProvider.Fund("239696", "URTH", true), csv); //$NON-NLS-1$ //$NON-NLS-2$
        assertThat(snapshot.countryWeights()).containsEntry("United States", amount("70.00")) //$NON-NLS-1$ //$NON-NLS-2$
                        .containsEntry("Japan", amount("10.00")); //$NON-NLS-1$ //$NON-NLS-2$
        assertThat(snapshot.countryWeights()).doesNotContainKey("Fund Domicile"); //$NON-NLS-1$
    }

    @Test
    void resolvesAnyExactIsharesIsinFromTheOfficialCatalogInsteadOfAStaticList() throws Exception
    {
        var provider = new IsharesSecurityClassificationProvider(null);
        var catalog = provider.parseCatalog(new ObjectMapper().readTree("""
                        {"data":{"tableData":{"columns":[
                          {"name":"isin"},{"name":"localExchangeTicker"},
                          {"name":"productPageUrl"},{"name":"fundName"}],
                          "data":[["IE00BNOVEL01","NEW1",
                            "/it/investitori-professionali/it/prodotti/345678/a-new-ishares-etf",
                            "A New iShares ETF"]]}}}
                        """), false);

        assertThat(catalog).containsOnlyKeys("IE00BNOVEL01"); //$NON-NLS-1$
        assertThat(catalog.get("IE00BNOVEL01").productId()).isEqualTo("345678"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    void parsesStructuredYahooEtfAllocationsAndCryptoAssetClass() throws Exception
    {
        var json = new ObjectMapper();
        var provider = new YahooSecurityClassificationProvider(new PortfolioProperties(null, null, null), json);
        var etf = provider.parse("WORLD", json.readTree("""
                        {"quoteSummary":{"result":[{
                          "quoteType":{"quoteType":"ETF"},
                          "fundProfile":{"categoryName":"Global Large-Stock Blend"},
                          "topHoldings":{
                            "stockPosition":{"raw":0.98},
                            "sectorWeightings":[
                              {"technology":{"raw":0.30}},
                              {"financial_services":{"raw":0.20}},
                              {"realestate":{"raw":0.05}}
                            ]
                          }
                        }],"error":null}}
                        """));
        var normalized = normalization.normalize(etf);
        assertThat(normalized.assignments().get(AutomaticTaxonomy.ASSET_CLASS)).containsEntry("Equity", 10_000); //$NON-NLS-1$
        assertThat(normalized.assignments().get(AutomaticTaxonomy.SECTOR))
                        .containsEntry("Information Technology", 3000).containsEntry("Financials", 2000) //$NON-NLS-1$ //$NON-NLS-2$
                        .containsEntry("Real Estate", 500); //$NON-NLS-1$

        var crypto = provider.parse("BTC-EUR", json.readTree("""
                        {"quoteSummary":{"result":[{"quoteType":{"quoteType":"CRYPTOCURRENCY"}}],"error":null}}
                        """));
        assertThat(normalization.normalize(crypto).assignments().get(AutomaticTaxonomy.ASSET_CLASS))
                        .containsEntry("Crypto", 10_000); //$NON-NLS-1$
        assertThat(provider.requestTicker(new ClassificationSecurity(java.util.UUID.randomUUID(), "Bitcoin", null, //$NON-NLS-1$
                        "BTC", null))).isEqualTo("BTC-EUR"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    void parsesStructuredYahooEquityMetadataAndRejectsAmbiguousMatches() throws Exception
    {
        var json = new ObjectMapper();
        var provider = new YahooSecurityClassificationProvider(new PortfolioProperties(null, null, null), json);
        var snapshot = provider.parse("NVDA", json.readTree("""
                        {"quoteSummary":{"result":[{"assetProfile":{"country":"United States","sector":"Technology","industry":"Semiconductors"},"quoteType":{"quoteType":"EQUITY"}}],"error":null}}
                        """));
        assertThat(snapshot.assetClass()).isEqualTo("Equity"); //$NON-NLS-1$
        assertThat(snapshot.countryWeights()).containsEntry("United States", amount("100")); //$NON-NLS-1$ //$NON-NLS-2$
        assertThat(snapshot.sectorWeights()).containsEntry("Technology", amount("100")); //$NON-NLS-1$ //$NON-NLS-2$
        assertThat(snapshot.industry()).isEqualTo("Semiconductors"); //$NON-NLS-1$

        var ambiguous = json.readTree("""
                        {"quoteSummary":{"result":[{},{}],"error":null}}
                        """);
        assertThat(org.assertj.core.api.Assertions.catchThrowable(() -> provider.parse("ABC", ambiguous))) //$NON-NLS-1$
                        .isInstanceOf(ClassificationProviderException.class)
                        .extracting(error -> ((ClassificationProviderException) error).kind())
                        .isEqualTo(ClassificationProviderException.Kind.AMBIGUOUS);
    }

    private static ClassificationSnapshot snapshot(String asset, Map<String, BigDecimal> countries,
                    Map<String, BigDecimal> sectors)
    {
        return new ClassificationSnapshot("TEST", "key", "v1", LocalDate.of(2026, 8, 13), asset, countries, sectors, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        null, Map.of());
    }

    private static BigDecimal amount(String value) { return new BigDecimal(value); }
}
