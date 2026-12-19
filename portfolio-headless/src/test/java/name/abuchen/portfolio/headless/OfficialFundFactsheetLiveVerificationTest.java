package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import com.fasterxml.jackson.databind.ObjectMapper;

/** Manual network-fixture verification; the downloaded file remains outside the repository. */
@EnabledIfSystemProperty(named = "portfolio.real.factsheet", matches = "true")
class OfficialFundFactsheetLiveVerificationTest
{
    @Test
    void parsesDownloadedOfficialFactsheet() throws Exception
    {
        String isin = System.getProperty("portfolio.real.factsheet.isin"); //$NON-NLS-1$
        String issuer = System.getProperty("portfolio.real.factsheet.issuer"); //$NON-NLS-1$
        byte[] pdf = Files.readAllBytes(Path.of(System.getProperty("portfolio.real.factsheet.file"))); //$NON-NLS-1$
        var snapshot = new OfficialFundFactsheetParser().parse("OFFICIAL_ISSUER", isin, "live", issuer, pdf); //$NON-NLS-1$ //$NON-NLS-2$
        System.out.printf("REAL_FACTSHEET isin=%s issuer=%s countries=%d sectors=%d metadata=%s%n", //$NON-NLS-1$
                        isin, issuer, snapshot.countryWeights().size(), snapshot.sectorWeights().size(),
                        snapshot.providerMetadata());
        assertThat(snapshot.countryWeights()).isNotEmpty();
        assertThat(snapshot.sectorWeights()).isNotEmpty();
    }

    @Test
    void resolvesAndFetchesOfficialProviderLive() throws Exception
    {
        String isin = System.getProperty("portfolio.real.factsheet.isin"); //$NON-NLS-1$
        String name = System.getProperty("portfolio.real.factsheet.name", "MSCI World ETF"); //$NON-NLS-1$ //$NON-NLS-2$
        var properties = new PortfolioProperties(null, null);
        var http = new BoundedHttpClient(properties);
        var instruments = new OpenFigiIsinResolver(http, new ObjectMapper(), properties);
        var provider = new OfficialFundFactsheetClassificationProvider(http, new OfficialFundFactsheetParser(),
                        instruments);
        var snapshot = provider.fetchClassification(new ClassificationSecurity(java.util.UUID.randomUUID(), name,
                        isin, null, null));
        System.out.printf("REAL_OFFICIAL_PROVIDER isin=%s provider=%s countries=%d sectors=%d metadata=%s%n", //$NON-NLS-1$
                        isin, snapshot.provider(), snapshot.countryWeights().size(), snapshot.sectorWeights().size(),
                        snapshot.providerMetadata());
        assertThat(snapshot.countryWeights()).isNotEmpty();
        assertThat(snapshot.sectorWeights()).isNotEmpty();
    }
}
