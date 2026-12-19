package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.eclipse.core.runtime.NullProgressMonitor;
import name.abuchen.portfolio.model.ClientFactory;
import name.abuchen.portfolio.model.PortfolioTransaction;

class BrowserTestFixturesTest
{
    @Test
    void generatedFixturesLoadThroughPpAndLargeFixtureContainsTwoThousandTrades(@TempDir Path directory) throws Exception
    {
        BrowserTestFixtures.write(directory);
        var loaded = ClientFactory.load(directory.resolve("large.xml").toFile(), null, new NullProgressMonitor());
        assertThat(loaded.getSecurities()).hasSize(25);
        assertThat(loaded.getPortfolios().getFirst().getTransactions()).hasSize(2000)
                        .anyMatch(t -> t.getType() == PortfolioTransaction.Type.SELL);
        assertThat(loaded.getTaxonomies()).hasSize(1);
        assertThat(new PortfolioService(loaded).getOverview().holdings()).isNotEmpty();
        assertThat(directory.resolve("statement.pdf")).exists();
        assertThat(directory.resolve("deposit.csv")).exists();
    }
}
