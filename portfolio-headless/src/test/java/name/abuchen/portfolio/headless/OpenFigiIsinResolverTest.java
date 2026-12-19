package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

class OpenFigiIsinResolverTest
{
    private final ObjectMapper json = new ObjectMapper();
    private final OpenFigiIsinResolver resolver = new OpenFigiIsinResolver(null, json,
                    new PortfolioProperties(null, null, null));

    @Test
    void acceptsOnlyEquityAndFundMappingsAndExcludesDerivatives() throws Exception
    {
        var mappings = resolver.parse(json.readTree("""
                        [{"data":[
                          {"ticker":"CBSTQ","name":"CANNABIST COMPANY HOLDINGS INC","exchCode":"US","securityType":"Common Stock","marketSector":"Equity","securityType2":"Common Stock"},
                          {"ticker":"LCUW","name":"LYXOR CORE MSCI WORLD DR","exchCode":"LN","securityType":"ETP","marketSector":"Equity","securityType2":"Mutual Fund"},
                          {"ticker":"ABC 12 C100","name":"Call ABC","exchCode":"US","securityType":"Equity Option","marketSector":"Equity","securityType2":"Option"},
                          {"ticker":"CORP","name":"Example Bond","exchCode":"US","securityType":"Corporate Bond","marketSector":"Corp","securityType2":"Bond"}
                        ]}]
                        """));

        assertThat(mappings).extracting(OpenFigiIsinResolver.Mapping::ticker)
                        .containsExactly("CBSTQ", "LCUW"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    void treatsNoIdentifierWarningAsSafeUnsupportedResult() throws Exception
    {
        assertThat(resolver.parse(json.readTree("[{\"warning\":\"No identifier found.\"}]"))).isEmpty(); //$NON-NLS-1$
    }

    @Test
    void rejectsMalformedAndProviderErrorResponses() throws Exception
    {
        assertThat(catchThrowable(() -> resolver.parse(json.readTree("{}")))) //$NON-NLS-1$
                        .isInstanceOf(ClassificationProviderException.class);
        assertThat(catchThrowable(() -> resolver.parse(json.readTree("[{\"error\":\"invalid job\"}]")))) //$NON-NLS-1$
                        .isInstanceOf(ClassificationProviderException.class)
                        .extracting(error -> ((ClassificationProviderException) error).kind())
                        .isEqualTo(ClassificationProviderException.Kind.REMOTE_ERROR);
    }

    @Test
    void optionalApiKeyIsSentButDisabledProviderMakesNoRequest() throws Exception
    {
        var headers = new java.util.concurrent.atomic.AtomicReference<java.util.Map<String, String>>();
        var settings = new PortfolioProperties.Classification(true, null, null, null, null, null, "secret-key", null); //$NON-NLS-1$
        var properties = new PortfolioProperties(null, null, settings);
        BoundedHttpClient http = new BoundedHttpClient(properties)
        {
            @Override byte[] postJson(java.net.URI uri, byte[] body, java.util.Map<String, String> requestHeaders)
            {
                headers.set(requestHeaders);
                return "[{\"data\":[{\"ticker\":\"AAPL\",\"name\":\"Apple Inc\",\"exchCode\":\"US\",\"marketSector\":\"Equity\",\"securityType2\":\"Common Stock\"}]}]".getBytes(java.nio.charset.StandardCharsets.UTF_8); //$NON-NLS-1$
            }
        };
        var configured = new OpenFigiIsinResolver(http, json, properties);
        configured.resolve(new ClassificationSecurity(java.util.UUID.randomUUID(), "Apple Inc", "US0378331005", null, null)); //$NON-NLS-1$ //$NON-NLS-2$
        assertThat(headers.get()).containsEntry("X-OPENFIGI-APIKEY", "secret-key"); //$NON-NLS-1$ //$NON-NLS-2$

        var providers = new PortfolioProperties.Providers(null, new PortfolioProperties.Provider(false), null,
                        null, null, null);
        var disabledProperties = new PortfolioProperties(null, null,
                        new PortfolioProperties.Classification(true, null, null, null, null, null, "secret-key", providers)); //$NON-NLS-1$
        headers.set(null);
        assertThat(new OpenFigiIsinResolver(http, json, disabledProperties).resolve(
                        new ClassificationSecurity(java.util.UUID.randomUUID(), "Apple Inc", "US0378331005", null, null))) //$NON-NLS-1$ //$NON-NLS-2$
                                        .isEmpty();
        assertThat(headers.get()).isNull();
    }
}
