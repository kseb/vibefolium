package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

class OfficialFundFactsheetParserTest
{
    private final OfficialFundFactsheetParser parser = new OfficialFundFactsheetParser();

    @Test
    void parsesExactIsinAndBenchmarkExposureForSyntheticFund() throws Exception
    {
        var result = parser.parseText("OFFICIAL_ISSUER", "LU1681043599", "v1", "AMUNDI", """
                        AMUNDI MSCI WORLD - ISIN code : LU1681043599
                        FACTSHEET 31/07/2026 Replication type : Synthetical
                        Geographical breakdown (Source: Index provider) Benchmark Sector breakdown
                        United States 71.94 % Information Technology 29.10 %
                        Japan 5.65 % Financials 16.89 %
                        United Kingdom 3.75 % Industrials 11.23 %
                        """);

        assertThat(result.countryWeights()).containsEntry("United States", new BigDecimal("71.94"))
                        .containsEntry("Japan", new BigDecimal("5.65"));
        assertThat(result.sectorWeights()).containsEntry("Information Technology", new BigDecimal("29.10"))
                        .containsEntry("Financials", new BigDecimal("16.89"));
        assertThat(result.providerMetadata()).containsEntry("exposure", "BENCHMARK")
                        .containsEntry("issuer", "AMUNDI");
    }

    @Test
    void acceptsOfficialIssuerLayoutsWithoutDependingOnOneBrand() throws Exception
    {
        for (String issuer : new String[] { "ISHARES_BLACKROCK", "DWS_XTRACKERS", "VANGUARD", "UBS", "L_AND_G", "VANECK" })
        {
            var result = parser.parseText("OFFICIAL_ISSUER", "IE00BL25JL35", "v1", issuer, """
                            Factsheet ISIN IE00BL25JL35
                            Country allocation
                            United States 64.25%
                            Japan 6.10%
                            Sector allocation
                            Technology 31.00%
                            Health Care 10.50%
                            """);
            assertThat(result.countryWeights()).containsEntry("United States", new BigDecimal("64.25"));
            assertThat(result.sectorWeights()).containsEntry("Technology", new BigDecimal("31.00"));
            assertThat(result.providerMetadata()).containsEntry("issuer", issuer);
        }
    }

    @Test
    void rejectsFactsheetForDifferentIsin()
    {
        assertThatThrownBy(() -> parser.parseText("OFFICIAL_ISSUER", "IE00BL25JL35", "v1", "DWS", """
                        Factsheet ISIN IE00DIFFERENT
                        Country allocation
                        United States 100%
                        """))
                        .isInstanceOf(ClassificationProviderException.class)
                        .hasMessageContaining("requested ISIN");
    }
}
