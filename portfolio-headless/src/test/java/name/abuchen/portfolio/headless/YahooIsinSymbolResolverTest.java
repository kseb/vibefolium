package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

class YahooIsinSymbolResolverTest
{
    private final ObjectMapper json = new ObjectMapper();
    private final YahooIsinSymbolResolver resolver = new YahooIsinSymbolResolver(null, json);

    @Test
    void resolvesBydIsinToPrimaryYahooListingBeforeRegionalListings() throws Exception
    {
        var security = new ClassificationSecurity(UUID.randomUUID(), "BYD", "CNE100000296", "BY6.DU", null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        var response = json.readTree("""
                        {"quotes":[
                          {"symbol":"BY6.DU","quoteType":"EQUITY","exchange":"DUS","longname":"BYD Company Limited"},
                          {"symbol":"1211.HK","quoteType":"EQUITY","exchange":"HKG","longname":"BYD Company Limited"},
                          {"symbol":"BYDDY","quoteType":"EQUITY","exchange":"PNK","longname":"BYD Company Limited"},
                          {"symbol":"BYDDF","quoteType":"EQUITY","exchange":"PNK","longname":"Unrelated Holdings"}
                        ]}
                        """);

        assertThat(resolver.parse(security, response)).containsExactly("1211.HK", "BYDDY", "BY6.DU"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    void rejectsInvalidIsinAndUnrelatedSearchResults() throws Exception
    {
        assertThat(YahooIsinSymbolResolver.validIsin("CNE100000296")).isTrue(); //$NON-NLS-1$
        assertThat(YahooIsinSymbolResolver.validIsin("CNE100000297")).isFalse(); //$NON-NLS-1$
        var security = new ClassificationSecurity(UUID.randomUUID(), "BYD", "CNE100000296", null, null); //$NON-NLS-1$ //$NON-NLS-2$
        var unrelated = json.readTree("""
                        {"quotes":[{"symbol":"1211.HK","quoteType":"EQUITY","exchange":"HKG","longname":"Unrelated Holdings"}]}
                        """);

        assertThat(catchThrowable(() -> resolver.parse(security, unrelated)))
                        .isInstanceOf(ClassificationProviderException.class)
                        .extracting(error -> ((ClassificationProviderException) error).kind())
                        .isEqualTo(ClassificationProviderException.Kind.UNSUPPORTED);
    }

    @Test
    void doesNotResolveDerivativeIsins()
    {
        assertThat(resolver.supports(new ClassificationSecurity(UUID.randomUUID(), "Call 120 $", //$NON-NLS-1$
                        "DE000TT0GUB8", null, null))).isFalse(); //$NON-NLS-1$
    }

    @Test
    void usesExactOpenFigiMappingWhenYahooDoesNotSearchByIsin() throws Exception
    {
        var http = mock(BoundedHttpClient.class);
        var openFigi = mock(OpenFigiIsinResolver.class);
        var security = new ClassificationSecurity(UUID.randomUUID(), "Cannabist", "CA13765Y1034", //$NON-NLS-1$ //$NON-NLS-2$
                        "VW5.DU", null); //$NON-NLS-1$
        when(openFigi.resolve(security)).thenReturn(java.util.List.of(
                        new OpenFigiIsinResolver.Mapping("CBSTQ", "CANNABIST COMPANY HOLDINGS INC", "US", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                                        "Common Stock"))); //$NON-NLS-1$
        when(http.get(any())).thenReturn("{\"quotes\":[]}".getBytes(java.nio.charset.StandardCharsets.UTF_8), //$NON-NLS-1$
                        "{\"quotes\":[{\"symbol\":\"CBSTQ\",\"quoteType\":\"EQUITY\",\"exchange\":\"PNK\",\"longname\":\"The Cannabist Company Holdings Inc.\"}]}" //$NON-NLS-1$
                                        .getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        "{\"quotes\":[]}".getBytes(java.nio.charset.StandardCharsets.UTF_8)); //$NON-NLS-1$
        var value = new YahooIsinSymbolResolver(http, json, openFigi).resolve(security);

        assertThat(value).containsExactly("CBSTQ"); //$NON-NLS-1$
    }
}
