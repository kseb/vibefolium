package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.jooq.DSLContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Transaction boundary for the revision of a database-backed workspace.
 * <p>
 * {@code dataVersion} is the authoritative version of all state represented in
 * a reconstructed Portfolio Performance client: accounts, portfolios,
 * securities and properties, prices, economic events and their legs/units, and
 * taxonomies, classifications and assignments. Operational metadata that is
 * not reconstructed into the client does not advance this revision.
 * <p>
 * Multiple PP-visible changes in one database transaction advance the revision
 * exactly once. Cache invalidation is deliberately deferred until that
 * transaction has committed.
 */
@Service
class WorkspaceRevisionService
{
    private final DSLContext database;
    private final DatabaseClientReconstructionService reconstruction;

    WorkspaceRevisionService(DSLContext database, DatabaseClientReconstructionService reconstruction)
    {
        this.database = database;
        this.reconstruction = reconstruction;
    }

    void validateExpected(UUID workspaceId, long expectedRevision)
    {
        var advanced = transactionState();
        Long transactionRevision = advanced == null ? null : advanced.get(workspaceId);
        if (transactionRevision != null)
        {
            if (transactionRevision != expectedRevision && transactionRevision != expectedRevision + 1)
                throw conflict();
            return;
        }

        if (lock(workspaceId) != expectedRevision)
            throw conflict();
    }

    long lock(UUID workspaceId)
    {
        requireTransaction();
        var workspace = database.selectFrom(WORKSPACES).where(WORKSPACES.ID.eq(workspaceId)).forUpdate().fetchOne();
        if (workspace == null)
            throw new ResourceNotFoundException("Database workspace not found: " + workspaceId); //$NON-NLS-1$
        return workspace.getDataVersion();
    }

    long advance(UUID workspaceId)
    {
        return advance(workspaceId, null);
    }

    long advance(UUID workspaceId, long expectedRevision)
    {
        return advance(workspaceId, Long.valueOf(expectedRevision));
    }

    private long advance(UUID workspaceId, Long expectedRevision)
    {
        requireTransaction();
        Map<UUID, Long> advanced = state();
        Long existing = advanced.get(workspaceId);
        if (existing != null)
        {
            if (expectedRevision != null && existing != expectedRevision + 1)
                throw conflict();
            return existing;
        }

        var workspace = database.selectFrom(WORKSPACES).where(WORKSPACES.ID.eq(workspaceId)).forUpdate().fetchOne();
        if (workspace == null)
            throw new ResourceNotFoundException("Database workspace not found: " + workspaceId); //$NON-NLS-1$
        long current = workspace.getDataVersion();
        if (expectedRevision != null && current != expectedRevision)
            throw conflict();
        long next = current + 1;
        int updated = database.update(WORKSPACES).set(WORKSPACES.DATA_VERSION, next)
                        .set(WORKSPACES.VERSION, WORKSPACES.VERSION.plus(1L))
                        .set(WORKSPACES.UPDATED_AT, OffsetDateTime.now(ZoneOffset.UTC))
                        .where(WORKSPACES.ID.eq(workspaceId)).and(WORKSPACES.DATA_VERSION.eq(current)).execute();
        if (updated != 1)
            throw conflict();
        advanced.put(workspaceId, next);
        return next;
    }

    @SuppressWarnings("unchecked")
    private Map<UUID, Long> transactionState()
    {
        return (Map<UUID, Long>) TransactionSynchronizationManager.getResource(this);
    }

    private Map<UUID, Long> state()
    {
        Map<UUID, Long> existing = transactionState();
        if (existing != null)
            return existing;

        var created = new LinkedHashMap<UUID, Long>();
        TransactionSynchronizationManager.bindResource(this, created);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization()
        {
            @Override
            public void afterCommit()
            {
                created.keySet().forEach(reconstruction::invalidate);
            }

            @Override
            public void afterCompletion(int status)
            {
                TransactionSynchronizationManager.unbindResourceIfPossible(WorkspaceRevisionService.this);
            }
        });
        return created;
    }

    private static void requireTransaction()
    {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                        || !TransactionSynchronizationManager.isSynchronizationActive())
            throw new IllegalStateException("Workspace revision changes require an active transaction"); //$NON-NLS-1$
    }

    private static WorkspaceRevisionConflictException conflict()
    {
        return new WorkspaceRevisionConflictException(
                        "The workspace changed during persistence; no changes were stored"); //$NON-NLS-1$
    }
}
