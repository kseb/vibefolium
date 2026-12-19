package name.abuchen.portfolio.headless;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import name.abuchen.portfolio.headless.CleanupJobs.Job;

@Component
record CleanupScheduler(CleanupJobs jobs, CsvImportService csv, CsvImportBatchService batches, PdfImportService pdf,
                ReconciliationService reconciliation, PocketIdAccessService pocketId)
{
    @Scheduled(fixedDelayString = "${portfolio.csv-session-cleanup-ms:300000}") //$NON-NLS-1$
    void csvSessions()
    {
        jobs.run(Job.CSV_SESSIONS, csv::cleanupExpired);
    }

    @Scheduled(fixedDelayString = "${portfolio.csv-session-cleanup-ms:300000}") //$NON-NLS-1$
    void csvBatches()
    {
        jobs.run(Job.CSV_BATCHES, batches::cleanupExpired);
    }

    @Scheduled(fixedDelayString = "${portfolio.pdf-session-cleanup-ms:300000}") //$NON-NLS-1$
    void pdfSessions()
    {
        jobs.run(Job.PDF_SESSIONS, pdf::cleanup);
    }

    @Scheduled(fixedDelay = 60_000)
    void reconciliationRuns()
    {
        jobs.run(Job.RECONCILIATION, reconciliation::cleanup);
    }

    @Scheduled(fixedRate = 60_000, initialDelayString = "${portfolio.access.pocket-id-initial-delay-ms:60000}") //$NON-NLS-1$
    void pocketIdAccounts()
    {
        jobs.run(Job.POCKET_ID_ACCOUNTS, pocketId::reconcile);
    }
}
