package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.MethodOrderer.OrderAnnotation;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Import(OidcTestConfiguration.class)
@TestMethodOrder(OrderAnnotation.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
class WorkspaceRestartIntegrationTest extends PostgresIntegrationTest
{
    private static UUID ownerId;
    private static UUID emptyWorkspaceId;
    private static UUID importedWorkspaceId;

    @Autowired private UserAccountRepository users;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private DatabasePortfolioRepository portfolios;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private DatabaseClientReconstructionService reconstruction;

    @Test
    @Order(1)
    @DirtiesContext(methodMode = DirtiesContext.MethodMode.AFTER_METHOD)
    void createsEmptyAndImportedWorkspacesBeforeApplicationRestart() throws Exception
    {
        var client = name.abuchen.portfolio.model.ClientFactory.load(getClass().getResourceAsStream("/client69.xml")); //$NON-NLS-1$
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            ownerId = users.provision("https://restart.test", "owner", "owner@example.test", "Owner").id(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            emptyWorkspaceId = workspaces.createDatabase(ownerId, "Empty", "EUR").id(); //$NON-NLS-1$ //$NON-NLS-2$
            importedWorkspaceId = workspaces.createDatabase(ownerId, "Imported", client.getBaseCurrency()).id(); //$NON-NLS-1$
            portfolios.importClient(importedWorkspaceId, client);
        });
    }

    @Test
    @Order(2)
    void reopensBothWorkspacesFromPostgresqlAfterSpringApplicationRestart()
    {
        assertThat(workspaces.findAllByOwner(ownerId).stream().map(Workspace::id))
                        .containsExactlyInAnyOrder(emptyWorkspaceId, importedWorkspaceId);
        Workspace empty = workspaces.findByOwnerAndId(ownerId, emptyWorkspaceId).orElseThrow();
        Workspace imported = workspaces.findByOwnerAndId(ownerId, importedWorkspaceId).orElseThrow();
        assertThat(reconstruction.reconstruct(empty.id(), empty.dataVersion()).getAccounts()).isEmpty();
        assertThat(reconstruction.reconstruct(imported.id(), imported.dataVersion()).getAccounts()).isNotEmpty();
    }
}
