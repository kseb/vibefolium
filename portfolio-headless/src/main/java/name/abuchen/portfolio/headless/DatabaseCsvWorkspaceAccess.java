package name.abuchen.portfolio.headless;

import java.io.IOException;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientFactory;

/**
 * DATABASE-only boundary used by CSV preview sessions. Every session receives
 * an isolated PP model; confirmation appends only entities that are not yet
 * represented by their PP external IDs in PostgreSQL.
 */
@Service
class DatabaseCsvWorkspaceAccess
{
    record Snapshot(UUID workspaceId, long dataVersion, String classificationToken, Client client)
    {
    }

    private final WorkspaceService workspaces;
    private final DatabaseClientReconstructionService reconstruction;
    private final DatabasePortfolioRepository portfolios;
    private final AutomaticTaxonomyService automaticTaxonomies;
    private final ClassificationPersistenceService classifications;
    private final WorkspaceRepository workspaceRepository;

    @Autowired
    DatabaseCsvWorkspaceAccess(WorkspaceService workspaces, DatabaseClientReconstructionService reconstruction,
                    DatabasePortfolioRepository portfolios, AutomaticTaxonomyService automaticTaxonomies,
                    ClassificationPersistenceService classifications, WorkspaceRepository workspaceRepository)
    {
        this.workspaces = workspaces;
        this.reconstruction = reconstruction;
        this.portfolios = portfolios;
        this.automaticTaxonomies = automaticTaxonomies;
        this.classifications = classifications;
        this.workspaceRepository = workspaceRepository;
    }

    DatabaseCsvWorkspaceAccess(WorkspaceService workspaces, DatabaseClientReconstructionService reconstruction,
                    DatabasePortfolioRepository portfolios, AutomaticTaxonomyService automaticTaxonomies,
                    ClassificationPersistenceService classifications)
    {
        this(workspaces, reconstruction, portfolios, automaticTaxonomies, classifications, null);
    }

    Snapshot snapshotForBackground(UUID workspaceId)
    {
        workspaceRepository.findById(workspaceId)
                        .orElseThrow(() -> new ResourceNotFoundException("Database workspace not found: " + workspaceId)); //$NON-NLS-1$
        try
        {
            var current = reconstruction.reconstructCurrent(workspaceId);
            return new Snapshot(workspaceId, current.dataVersion(), portfolios.classificationToken(workspaceId),
                            ClientFactory.duplicate(current.client()));
        }
        catch (IOException e)
        {
            throw new IllegalStateException("Unable to create isolated market-data working model", e); //$NON-NLS-1$
        }
    }

    Collection<UUID> databaseWorkspaceIds()
    {
        return workspaceRepository.findAllDatabaseIds();
    }

    Snapshot snapshot(String workspaceId)
    {
        UUID id = parse(workspaceId);
        workspaces.getEntityForCurrentUser(id);
        try
        {
            var current = reconstruction.reconstructCurrent(id);
            return new Snapshot(id, current.dataVersion(), portfolios.classificationToken(id),
                            ClientFactory.duplicate(current.client()));
        }
        catch (IOException e)
        {
            throw new IllegalStateException("Unable to create isolated CSV working model", e); //$NON-NLS-1$
        }
    }

    /** Shared PP model for market-data inspection only. Never mutate this snapshot. */
    Snapshot inspectMarketData(UUID workspaceId)
    {
        workspaces.getEntityForCurrentUser(workspaceId);
        return inspectMarketDataForBackground(workspaceId);
    }

    Snapshot inspectMarketDataForBackground(UUID workspaceId)
    {
        var current = reconstruction.reconstructCurrent(workspaceId);
        return new Snapshot(workspaceId, current.dataVersion(), null, current.client());
    }

    Client currentClient(String workspaceId)
    {
        UUID id = parse(workspaceId);
        workspaces.getEntityForCurrentUser(id);
        return reconstruction.reconstructCurrent(id).client();
    }

    long currentVersion(String workspaceId)
    {
        return workspaces.getEntityForCurrentUser(parse(workspaceId)).dataVersion();
    }

    Map<String, QuoteRefreshPause> quoteRefreshPauses(UUID workspaceId)
    {
        return portfolios.quoteRefreshPauses(workspaceId);
    }

    Map<String, DatabasePortfolioRepository.PriceObservation> latestPriceObservations(Snapshot snapshot)
    {
        return portfolios.latestPriceObservations(snapshot.workspaceId());
    }

    @Transactional
    boolean commitLatestMarketData(Snapshot snapshot,
                    Collection<DatabasePortfolioRepository.LatestPriceUpdate> updates,
                    Collection<String> observedSecurityIds, Instant observedAt, String provider)
    {
        boolean changed = portfolios.upsertLatestPrices(snapshot.workspaceId(), snapshot.dataVersion(), updates,
                        observedSecurityIds, observedAt, provider);
        return changed;
    }

    @Transactional
    boolean commitHistoricalMarketData(Snapshot snapshot,
                    Collection<DatabasePortfolioRepository.HistoricalPriceUpdate> updates, String provider)
    {
        if (updates.isEmpty())
            return false;
        boolean changed = portfolios.upsertHistoricalPrices(snapshot.workspaceId(), snapshot.dataVersion(), updates,
                        provider);
        return changed;
    }

    @Transactional
    boolean commitMarketData(Snapshot snapshot, Collection<DatabasePortfolioRepository.LatestPriceUpdate> latest,
                    Collection<String> observedSecurityIds, Instant observedAt,
                    Collection<DatabasePortfolioRepository.HistoricalPriceUpdate> historical, String provider)
    {
        boolean changed = portfolios.upsertMarketData(snapshot.workspaceId(), snapshot.dataVersion(), latest,
                        observedSecurityIds, observedAt, historical, provider);
        return changed;
    }

    @Transactional
    ApiDtos.WorkspaceInfo commit(String workspaceId, long expectedDataVersion, String expectedClassificationToken,
                    Client client)
    {
        UUID id = parse(workspaceId);
        Workspace owned = workspaces.getEntityForCurrentUser(id);
        if (owned.dataVersion() != expectedDataVersion)
            throw new WorkspaceRevisionConflictException(
                            "The workspace changed after this CSV preview; create a new import session"); //$NON-NLS-1$
        var delta = portfolios.appendClientDelta(id, expectedDataVersion, client, expectedClassificationToken);
        if (delta.changed())
        {
            automaticTaxonomies.ensureStandardTaxonomies(id);
            classifications.ensureEligibility(id);
        }
        return workspaces.dto(workspaces.getEntityForCurrentUser(id));
    }

    private static UUID parse(String workspaceId)
    {
        try
        {
            return UUID.fromString(workspaceId);
        }
        catch (RuntimeException e)
        {
            throw new ResourceNotFoundException("Database workspace not found: " + workspaceId); //$NON-NLS-1$
        }
    }

}
