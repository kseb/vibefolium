package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.EconomicEvents.ECONOMIC_EVENTS;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

import org.jooq.DSLContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class TransactionDeletionService
{
    private static final int MAX_BATCH_SIZE = 200;

    record Request(List<String> transactionIds) {}

    record Result(int deleted, long dataVersion) {}

    private final DSLContext database;
    private final WorkspaceService workspaces;
    private final WorkspaceRevisionService revisions;

    TransactionDeletionService(DSLContext database, WorkspaceService workspaces, WorkspaceRevisionService revisions)
    {
        this.database = database;
        this.workspaces = workspaces;
        this.revisions = revisions;
    }

    @Transactional
    Result delete(UUID workspaceId, Request request)
    {
        workspaces.getEntityForCurrentUser(workspaceId);
        revisions.lock(workspaceId);
        int deleted = deleteEvents(workspaceId, request);
        return new Result(deleted, revisions.advance(workspaceId));
    }

    /** Execute a deletion within an authorized, revision-locked batch. */
    int deleteEvents(UUID workspaceId, Request request)
    {
        List<UUID> eventIds = eventIds(request);
        var existing = database.select(ECONOMIC_EVENTS.ID).from(ECONOMIC_EVENTS)
                        .where(ECONOMIC_EVENTS.WORKSPACE_ID.eq(workspaceId)).and(ECONOMIC_EVENTS.ID.in(eventIds))
                        .fetchSet(ECONOMIC_EVENTS.ID);
        if (existing.size() != eventIds.size())
            throw new ResourceNotFoundException("One or more transactions were not found"); //$NON-NLS-1$

        return database.deleteFrom(ECONOMIC_EVENTS).where(ECONOMIC_EVENTS.WORKSPACE_ID.eq(workspaceId))
                        .and(ECONOMIC_EVENTS.ID.in(eventIds)).execute();
    }

    private static List<UUID> eventIds(Request request)
    {
        if (request == null || request.transactionIds() == null || request.transactionIds().isEmpty())
            throw new IllegalArgumentException("Select at least one transaction to delete"); //$NON-NLS-1$
        if (request.transactionIds().size() > MAX_BATCH_SIZE)
            throw new IllegalArgumentException("At most " + MAX_BATCH_SIZE + " transactions can be deleted at once"); //$NON-NLS-1$ //$NON-NLS-2$

        var result = new LinkedHashSet<UUID>();
        for (String id : request.transactionIds())
        {
            try
            {
                result.add(UUID.fromString(id));
            }
            catch (RuntimeException exception)
            {
                throw new IllegalArgumentException("Invalid transaction id: " + id); //$NON-NLS-1$
            }
        }
        if (result.size() != request.transactionIds().size())
            throw new IllegalArgumentException("Transaction ids must not be repeated"); //$NON-NLS-1$
        return List.copyOf(result);
    }
}
