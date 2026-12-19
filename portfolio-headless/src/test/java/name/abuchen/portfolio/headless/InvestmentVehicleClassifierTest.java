package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.SecurityProperty;

class InvestmentVehicleClassifierTest
{
    @ParameterizedTest
    @CsvSource({
        "Example Retail (ADR),INDIVIDUAL_EQUITY", "World Corporation,INDIVIDUAL_EQUITY",
        "Call 120 $,DERIVATIVE", "Long 171.44 EUR,DERIVATIVE", "Index Warrant,DERIVATIVE",
        "MSCI World UCITS ETF 2x Leveraged,DERIVATIVE", "S&P 500 Short ETF,DERIVATIVE",
        "Global Semiconductor ETF,SECTOR_ETF", "MSCI World Information Technology UCITS ETF,SECTOR_ETF",
        "Cyber Security ETF,THEMATIC_ETF", "Automation & Robotics UCITS ETF,THEMATIC_ETF",
        "Healthcare Innovation ETF,THEMATIC_ETF", "Global Clean Energy ETF,THEMATIC_ETF",
        "iShares Core MSCI World UCITS ETF,BROAD_MARKET_ETF", "Vanguard FTSE All-World UCITS ETF,BROAD_MARKET_ETF",
        "MSCI ACWI UCITS ETF,BROAD_MARKET_ETF", "MSCI All Country World UCITS ETF,BROAD_MARKET_ETF",
        "MSCI Europe UCITS ETF,REGIONAL_BROAD_ETF", "STOXX Europe 600 ETF,REGIONAL_BROAD_ETF",
        "MSCI Emerging Markets IMI ETF,REGIONAL_BROAD_ETF", "S&P 500 UCITS ETF,COUNTRY_BROAD_ETF",
        "MSCI Japan ETF,COUNTRY_BROAD_ETF", "MSCI China ETF,COUNTRY_BROAD_ETF",
        "MSCI World Quality ETF,OTHER_ETF", "MSCI World Minimum Volatility ETF,OTHER_ETF",
        "Biotech MSCI World ETF,OTHER_ETF", "MSCI World Mystery Strategy ETF,OTHER_ETF", "MSCI World Unrecognized ETF,OTHER_ETF", "World ETF,OTHER_ETF", "Mystery ETF,OTHER_ETF", "World Bond ETN,OTHER",
        "MSCI World Mining ETF,SECTOR_ETF", "MSCI World Covered Call ETF,OTHER_ETF"
    })
    void conservativeClassification(String name, InvestmentVehicleClassifier.Type expected)
    {
        var type = new InvestmentVehicleClassifier(new Client()).classify(new Security(name, "EUR"));
        assertThat(type).isEqualTo(expected);
        assertThat(NewMoneyCandidateUniverse.allows(ApiDtos.CandidatePolicy.BROAD_ETFS, type))
                        .isEqualTo(expected.name().contains("BROAD") || expected == InvestmentVehicleClassifier.Type.BROAD_MARKET_ETF);
        assertThat(NewMoneyCandidateUniverse.allows(ApiDtos.CandidatePolicy.ETFS, type)).isEqualTo(expected.name().endsWith("ETF"));
        assertThat(NewMoneyCandidateUniverse.allows(ApiDtos.CandidatePolicy.ALL_SECURITIES, type)).isTrue();
    }

    @Test
    void storedFundProvenanceEstablishesIdentityAndCanonicalSectorConcentrationVetoesBreadth()
    {
        var f = new MultiTaxonomyNewMoneyAllocationTest.Fixture();
        f.a.setName("Core MSCI World USD (Acc)");
        var taxonomy = f.dimension(AutomaticTaxonomy.SECTOR, 5000, 7000, 0);
        var technology = taxonomy.getRoot().getChildren().getFirst();
        technology.setName("Information Technology");
        var assignment = technology.getAssignments().stream().filter(a -> a.getInvestmentVehicle() == f.a).findFirst().orElseThrow();
        assignment.setData(ClassificationMetadata.SOURCE_TYPE, "AUTO");
        assignment.setData(ClassificationMetadata.EXPOSURE_BASIS, "FUND_HOLDINGS");
        var classifier = new InvestmentVehicleClassifier(f.client);
        assertThat(classifier.classify(f.a)).isEqualTo(InvestmentVehicleClassifier.Type.SECTOR_ETF);
        assignment.setWeight(3000);
        assertThat(classifier.classify(f.a)).isEqualTo(InvestmentVehicleClassifier.Type.BROAD_MARKET_ETF);
        // Targets are irrelevant to instrument breadth.
        technology.setWeight(10000);
        assertThat(classifier.classify(f.a)).isEqualTo(InvestmentVehicleClassifier.Type.BROAD_MARKET_ETF);
        assignment.setData(ClassificationMetadata.SOURCE_TYPE, "MANUAL");
        assertThat(classifier.classify(f.a)).isEqualTo(InvestmentVehicleClassifier.Type.OTHER);
    }

    @ParameterizedTest
    @CsvSource({
        "Global Clean Energy USD (Dist),,ETF,THEMATIC_ETF",
        "MSCI World USD (Acc),,ETF,BROAD_MARKET_ETF",
        "MSCI World Information Technology USD (Acc),,ETF,SECTOR_ETF",
        "MSCI World USD (Acc),EQUITY,STOCK,INDIVIDUAL_EQUITY",
        "MSCI World USD (Acc),MUTUALFUND,FUND,BROAD_MARKET_ETF",
        "MSCI World USD (Acc),ETN,ETC_OR_ETN,OTHER",
        "World USD (Acc),,UNKNOWN,OTHER",
        "MSCI World QQQ (Acc),,UNKNOWN,OTHER",
        "MSCI World USD,,UNKNOWN,OTHER",
        "Unidentified instrument,,UNKNOWN,OTHER"
    })
    @SuppressWarnings("nls")
    void distinguishesLegalFormFromEquityExposureInTheDisplay(String name, String quoteType,
                    InvestmentVehicleClassifier.Kind kind, InvestmentVehicleClassifier.Type profile)
    {
        var fixture = new MultiTaxonomyNewMoneyAllocationTest.Fixture();
        fixture.a.setName(name);
        if (quoteType != null)
            fixture.a.setPropertyValue(SecurityProperty.Type.FEED, "quoteType", quoteType);
        var assets = fixture.dimension(AutomaticTaxonomy.ASSET_CLASS, 0, 10000, 0);
        assets.getRoot().getChildren().getFirst().setName("Equity");

        var classifier = new InvestmentVehicleClassifier(fixture.client);
        assertThat(classifier.kind(fixture.a)).isEqualTo(kind);
        assertThat(classifier.profile(fixture.a)).isEqualTo(profile);
    }

    @Test
    void explicitEquityMetadataOverridesFundLookingNameAndBenchmarkMetadataSupportsUnnamedFund()
    {
        var security = new Security("MSCI World ETF", "EUR");
        security.setPropertyValue(SecurityProperty.Type.FEED, "quoteType", "EQUITY");
        assertThat(new InvestmentVehicleClassifier(new Client()).classify(security)).isEqualTo(InvestmentVehicleClassifier.Type.INDIVIDUAL_EQUITY);
        security.setName("Fund A");
        security.setPropertyValue(SecurityProperty.Type.FEED, "quoteType", "ETF");
        security.setPropertyValue(SecurityProperty.Type.FEED, "benchmark", "STOXX Europe 600");
        assertThat(new InvestmentVehicleClassifier(new Client()).classify(security)).isEqualTo(InvestmentVehicleClassifier.Type.REGIONAL_BROAD_ETF);
    }
}
