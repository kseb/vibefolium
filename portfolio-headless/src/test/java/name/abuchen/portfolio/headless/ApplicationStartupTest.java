package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Import(OidcTestConfiguration.class)
class ApplicationStartupTest extends PostgresIntegrationTest
{
    @Autowired
    private WorkspaceRepository workspaces;

    @Autowired
    private UserAccountRepository users;

    @Test
    void startsFromZeroWithoutPortfolioFiles()
    {
        UserAccount user = users.provision("https://startup.test", "fresh", "fresh@example.test", "Fresh User"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertThat(workspaces.findAllByOwner(user.id())).isEmpty();
    }
}
