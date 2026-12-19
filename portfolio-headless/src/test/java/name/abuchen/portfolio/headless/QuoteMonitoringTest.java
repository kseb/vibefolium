package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.QuoteMonitoring.Kind.HISTORICAL;
import static name.abuchen.portfolio.headless.QuoteMonitoring.Kind.LATEST;
import static name.abuchen.portfolio.headless.QuoteMonitoring.Problem.NO_DATA;
import static name.abuchen.portfolio.headless.QuoteMonitoring.Problem.RATE_LIMITED;
import static name.abuchen.portfolio.headless.QuoteMonitoring.Source.DEMAND;
import static name.abuchen.portfolio.headless.QuoteMonitoring.Source.SCHEDULED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import name.abuchen.portfolio.model.Security;

@SuppressWarnings("nls")
class QuoteMonitoringTest
{
    @Test
    void countsAttemptsAndTracksOnlyRecentUnresolvedIssuesPerWorkspaceAndKind()
    {
        var clock = mock(Clock.class);
        var now = Instant.parse("2026-11-17T11:00:00Z");
        when(clock.instant()).thenReturn(now);
        var registry = new SimpleMeterRegistry();
        var monitoring = new QuoteMonitoring(registry, clock);
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        var workspaces = Map.of(first, "First", second, "Second");
        var security = new Security("Example", null, "EXM", null);

        monitoring.attempted(first, security, LATEST, SCHEDULED, RATE_LIMITED);
        monitoring.attempted(first, security, LATEST, SCHEDULED, RATE_LIMITED);
        monitoring.attempted(first, security, HISTORICAL, DEMAND, NO_DATA);
        monitoring.attempted(second, security, LATEST, SCHEDULED, RATE_LIMITED);

        var status = monitoring.status(workspaces);
        assertThat(status.affectedSecurities()).isEqualTo(2);
        assertThat(status.issues()).hasSize(3);
        assertThat(registry.get("portfolio.quotes.requests").tags("kind", "latest", "source", "scheduled",
                        "result", "failed").counter().count()).isEqualTo(3);
        assertThat(registry.get("portfolio.quotes.affected.securities").gauge().value()).isEqualTo(2);

        monitoring.attempted(first, security, LATEST, DEMAND, null);
        assertThat(monitoring.status(workspaces).issues()).noneMatch(issue -> issue.kind() == LATEST
                        && issue.workspace().equals("First"));
        assertThat(monitoring.status(workspaces).issues()).hasSize(2);
        monitoring.discardWorkspaces(java.util.Set.of(second));
        assertThat(registry.get("portfolio.quotes.affected.securities").gauge().value()).isEqualTo(1);

        when(clock.instant()).thenReturn(now.plus(1, ChronoUnit.DAYS));
        assertThat(monitoring.status(workspaces).issues()).isEmpty();
        assertThat(registry.get("portfolio.quotes.affected.securities").gauge().value()).isZero();
    }
}
