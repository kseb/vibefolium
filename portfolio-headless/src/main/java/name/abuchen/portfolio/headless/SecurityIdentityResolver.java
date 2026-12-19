package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES;

import java.util.UUID;

import org.jooq.DSLContext;
import org.springframework.stereotype.Service;

import name.abuchen.portfolio.headless.db.tables.records.SecuritiesRecord;

/** Maps web/database identifiers to the original PP identity within an owned workspace. */
@Service
class SecurityIdentityResolver
{
    private final DSLContext database;
    private final WorkspaceService workspaces;

    SecurityIdentityResolver(DSLContext database, WorkspaceService workspaces)
    {
        this.database = database;
        this.workspaces = workspaces;
    }

    SecuritiesRecord resolve(UUID workspaceId, String securityId)
    {
        workspaces.getEntityForCurrentUser(workspaceId);
        var row = database.selectFrom(SECURITIES).where(SECURITIES.WORKSPACE_ID.eq(workspaceId))
                        .and(SECURITIES.PP_EXTERNAL_ID.eq(securityId)
                                        .or(SECURITIES.ID.cast(String.class).eq(securityId))).fetchOne();
        if (row == null)
            throw new ResourceNotFoundException("Security not found: " + securityId);
        return row;
    }
}
