package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.CleanupJobs.Job.CSV_SESSIONS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

@SuppressWarnings("nls")
class CleanupJobsTest
{
    @Test
    void recordsIdleSuccessfulPartialAndRecoveredRuns()
    {
        var metrics = new SimpleMeterRegistry();
        var jobs = new CleanupJobs(metrics);
        assertThat(csvStatus(jobs).state()).isEqualTo(CleanupJobs.State.WAITING);
        assertThat(csvStatus(jobs).removed()).isNull();

        jobs.run(CSV_SESSIONS, progress -> {
            assertThat(csvStatus(jobs).state()).isEqualTo(CleanupJobs.State.RUNNING);
            assertThat(metrics.get("portfolio.cleanup.running").tag("job", "csv_sessions").gauge().value())
                            .isEqualTo(1);
        });
        var successful = csvStatus(jobs);
        assertThat(successful.removed()).isZero();
        assertThat(successful.lastSuccessAt()).isEqualTo(successful.lastFinishedAt());

        assertThatThrownBy(() -> jobs.run(CSV_SESSIONS, progress -> {
            progress.removed();
            progress.failed();
            throw new IllegalStateException("cleanup interrupted");
        })).isInstanceOf(IllegalStateException.class);
        var failed = csvStatus(jobs);
        assertThat(failed.state()).isEqualTo(CleanupJobs.State.FAILED);
        assertThat(failed.errors()).isEqualTo(2);
        assertThat(failed.removed()).isEqualTo(1);
        assertThat(failed.lastSuccessAt()).isEqualTo(successful.lastSuccessAt());

        jobs.run(CSV_SESSIONS, CleanupJobs.Progress::removed);
        assertThat(csvStatus(jobs).state()).isEqualTo(CleanupJobs.State.SUCCESS);
        assertThat(csvStatus(jobs).errors()).isZero();
        assertThat(metrics.get("portfolio.cleanup.removed").tag("job", "csv_sessions").counter().count())
                        .isEqualTo(2);
        assertThat(metrics.get("portfolio.cleanup.runs").tags("job", "csv_sessions", "result", "failed")
                        .counter().count()).isEqualTo(1);
    }

    private static CleanupJobs.Status csvStatus(CleanupJobs jobs)
    {
        return jobs.status().stream().filter(job -> job.job() == CSV_SESSIONS).findFirst().orElseThrow();
    }
}
