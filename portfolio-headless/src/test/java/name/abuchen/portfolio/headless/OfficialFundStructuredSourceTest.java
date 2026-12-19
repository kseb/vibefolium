package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.anyMap;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

class OfficialFundStructuredSourceTest
{
    @Test
    void usesExactDwsBenchmarkAllocationsAndScalesFractionsToPercent() throws Exception
    {
        var http = mock(BoundedHttpClient.class);
        when(http.getOrNull(any())).thenReturn("""
                        {"pdpResult":{"pageFrame":{"productHeader":{"identifier":[
                          {"key":"ISIN","value":"IE00BL25JL35"}]}},"pageSections":{"indexPortfolio":{
                          "charts":{"cards":[
                            {"title":"Country allocation","data":[
                              {"allocationName":"United States","weighting":0.72},
                              {"allocationName":"Japan","weighting":0.08},
                              {"allocationName":"Others","weighting":0.20}]},
                            {"title":"Sector weighting","data":[
                              {"allocationName":"Information Technology","weighting":0.31},
                              {"allocationName":"Financials","weighting":0.19}]}
                          ]}}}}}
                        """.getBytes(StandardCharsets.UTF_8));
        var provider = new OfficialFundFactsheetClassificationProvider(http, new OfficialFundFactsheetParser(), null,
                        new ObjectMapper());

        var snapshot = provider.fetchClassification(new ClassificationSecurity(UUID.randomUUID(),
                        "Xtrackers MSCI World Quality UCITS ETF", "IE00BL25JL35", "XDEQ.DE", null)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertThat(snapshot.countryWeights()).containsEntry("United States", new java.math.BigDecimal("72")) //$NON-NLS-1$ //$NON-NLS-2$
                        .containsEntry("Japan", new java.math.BigDecimal("8")); //$NON-NLS-1$ //$NON-NLS-2$
        assertThat(snapshot.sectorWeights()).containsEntry("Information Technology", //$NON-NLS-1$
                        new java.math.BigDecimal("31")); //$NON-NLS-1$
        assertThat(snapshot.providerMetadata()).containsEntry("exposure", "BENCHMARK"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    void rejectsDwsResponseWhoseExactIsinDoesNotMatch() throws Exception
    {
        var http = mock(BoundedHttpClient.class);
        when(http.getOrNull(any())).thenReturn("""
                        {"pdpResult":{"pageFrame":{"productHeader":{"identifier":[
                          {"key":"ISIN","value":"IE00DIFFERENT"}]}}}}
                        """.getBytes(StandardCharsets.UTF_8));
        when(http.get(any())).thenThrow(new java.io.IOException("must not accept a different product")); //$NON-NLS-1$
        when(http.getWithTrustAnchor(any(), any())).thenThrow(
                        new java.io.IOException("must not accept a different product")); //$NON-NLS-1$
        var provider = new OfficialFundFactsheetClassificationProvider(http, new OfficialFundFactsheetParser(), null,
                        new ObjectMapper());

        var error = org.assertj.core.api.Assertions.catchThrowable(() -> provider.fetchClassification(
                        new ClassificationSecurity(UUID.randomUUID(), "Xtrackers ETF", "IE00BL25JL35", null, null))); //$NON-NLS-1$ //$NON-NLS-2$

        assertThat(error).isInstanceOf(ClassificationProviderException.class);
    }

    @Test
    void resolvesAnyVanguardIsinThroughTheOfficialCatalogAndCountryApi() throws Exception
    {
        var http = mock(BoundedHttpClient.class);
        when(http.get(any())).thenReturn("{\"portIds\":\"9505\"}".getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
        when(http.postJson(any(), any(), anyMap())).thenAnswer(invocation -> {
            String request = new String(invocation.getArgument(1), StandardCharsets.UTF_8);
            String response = request.contains("marketAllocation") ? """
                            {"data":{"funds":[{"profile":{"portId":"9505","fundFullName":"Vanguard World",
                            "identifiers":[{"altIdCode":"ISIN","altIdValue":"IE00B3RBWM25"}]},
                            "marketAllocation":[
                              {"date":"2026-07-31","holdingStatCode":"FTCTYATPCS","countryName":"United States","fundMktPercent":62.5},
                              {"date":"2026-07-31","holdingStatCode":"FTCTYATPCS","countryName":"Japan","fundMktPercent":6.2}]}]}}
                            """ : """
                            {"data":{"funds":[{"profile":{"portId":"9505","fundFullName":"Vanguard World",
                            "identifiers":[{"altIdCode":"ISIN","altIdValue":"IE00B3RBWM25"}]}}]}}
                            """;
            return response.getBytes(StandardCharsets.UTF_8);
        });
        var provider = new VanguardSecurityClassificationProvider(http, new ObjectMapper(), null);

        var snapshot = provider.fetchClassification(new ClassificationSecurity(UUID.randomUUID(),
                        "Vanguard FTSE All-World UCITS ETF", "IE00B3RBWM25", "VGWL.DE", null)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertThat(snapshot.countryWeights()).containsEntry("United States", //$NON-NLS-1$
                        new java.math.BigDecimal("62.5")).containsEntry("Japan", //$NON-NLS-1$ //$NON-NLS-2$
                                        new java.math.BigDecimal("6.2")); //$NON-NLS-1$
        assertThat(snapshot.providerMetadata()).containsEntry("resolvedBy", "exact-ISIN"); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
