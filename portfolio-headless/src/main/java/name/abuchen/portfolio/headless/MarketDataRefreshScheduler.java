package name.abuchen.portfolio.headless;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
final class MarketDataRefreshScheduler
{
    private static final Logger LOG = LoggerFactory.getLogger(MarketDataRefreshScheduler.class);

    private final MarketDataDemandService marketData;
    private final QuoteMonitoring monitoring;
    private final boolean enabled;

    MarketDataRefreshScheduler(MarketDataDemandService marketData, QuoteMonitoring monitoring,
                    @Value("${portfolio.market-data.refresh-enabled:true}") boolean enabled)
    {
        this.marketData = marketData;
        this.monitoring = monitoring;
        this.enabled = enabled;
    }

    @Scheduled(initialDelayString = "${portfolio.market-data.scheduler-initial-delay:10s}", //$NON-NLS-1$
                    fixedDelayString = "${portfolio.market-data.refresh-interval:1h}") //$NON-NLS-1$
    void refresh()
    {
        if (!enabled)
            return;
        try
        {
            for (var workspaceId : marketData.databaseWorkspaceIds())
            {
                try
                {
                    marketData.refreshWorkspaceInBackground(workspaceId);
                }
                catch (RuntimeException e)
                {
                    LOG.warn("Scheduled market-data refresh failed for workspace {}: {}", workspaceId, e.getMessage()); //$NON-NLS-1$
                }
            }
        }
        finally
        {
            monitoring.scheduledRunFinished();
        }
    }
}
