package name.abuchen.portfolio.headless;

import java.io.IOException;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

@Service
class WorkspaceArtifacts
{
    private final CsvImportProfileService profiles;
    private final CsvImportService csv;
    private final CsvImportBatchService batches;
    private final PdfImportService pdf;
    private final ReconciliationService reconciliation;
    private final DatabaseClientReconstructionService reconstruction;
    private final DatabaseWorkspaceService workspaces;
    private final QuoteMonitoring quotes;

    WorkspaceArtifacts(CsvImportProfileService profiles, CsvImportService csv, CsvImportBatchService batches,
                    PdfImportService pdf, ReconciliationService reconciliation,
                    DatabaseClientReconstructionService reconstruction, DatabaseWorkspaceService workspaces, QuoteMonitoring quotes)
    {
        this.profiles = profiles;
        this.csv = csv;
        this.batches = batches;
        this.pdf = pdf;
        this.reconciliation = reconciliation;
        this.reconstruction = reconstruction;
        this.workspaces = workspaces;
        this.quotes = quotes;
    }

    void delete(Set<UUID> workspaceIds) throws IOException
    {
        if (workspaceIds.isEmpty())
            return;
        Set<String> ids = workspaceIds.stream().map(UUID::toString).collect(Collectors.toSet());
        profiles.deleteForWorkspaces(ids);
        csv.discardForWorkspaces(ids);
        batches.discardForWorkspaces(ids);
        pdf.discardForWorkspaces(workspaceIds);
        reconciliation.discardForWorkspaces(workspaceIds);
    }

    void invalidate(Set<UUID> workspaceIds)
    {
        workspaceIds.forEach(reconstruction::invalidate);
        workspaceIds.forEach(workspaces::evictPerformance);
        quotes.discardWorkspaces(workspaceIds);
    }
}
