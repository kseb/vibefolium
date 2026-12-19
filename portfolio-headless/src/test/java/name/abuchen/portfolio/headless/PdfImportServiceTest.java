package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

class PdfImportServiceTest
{
    private final UUID workspace = UUID.randomUUID();
    private final UUID owner = UUID.randomUUID();
    private final MutableClock clock = new MutableClock();
    private final DatabaseCsvWorkspaceAccess access = mock(DatabaseCsvWorkspaceAccess.class);

    @AfterEach
    void clearAuthentication()
    {
        SecurityContextHolder.clearContext();
    }

    @Test
    void sessionsExpireAtExactly45MinutesAndCleanupRemovesThem() throws Exception
    {
        var service = service();
        var first = upload(service);
        assertThat(first.expiresAt()).isEqualTo(clock.instant().plusSeconds(45 * 60));
        clock.now = clock.now.plusSeconds(45 * 60);
        assertThatThrownBy(() -> service.cancel(workspace, first.id())).isInstanceOf(ResourceNotFoundException.class)
                        .hasMessageContaining("expired");
        var second = upload(service);
        clock.now = clock.now.plusSeconds(45 * 60);
        var jobs = new CleanupJobs(new SimpleMeterRegistry());
        jobs.run(CleanupJobs.Job.PDF_SESSIONS, service::cleanup);
        assertThat(jobs.status()).filteredOn(job -> job.job() == CleanupJobs.Job.PDF_SESSIONS)
                        .singleElement().satisfies(job -> assertThat(job.removed()).isEqualTo(1));
        assertThatThrownBy(() -> service.cancel(workspace, second.id())).isInstanceOf(ResourceNotFoundException.class)
                        .hasMessageContaining("not found");
    }

    @Test
    void sessionsAreBoundToTheirOwnerAndWorkspace() throws Exception
    {
        var service = service();
        var preview = upload(service);
        authenticate(UUID.randomUUID());
        assertThatThrownBy(() -> service.cancel(workspace, preview.id())).isInstanceOf(ResourceNotFoundException.class);
        authenticate(owner);
        assertThatThrownBy(() -> service.cancel(UUID.randomUUID(), preview.id()))
                        .isInstanceOf(ResourceNotFoundException.class);
        service.cancel(workspace, preview.id());
        assertThatThrownBy(() -> service.cancel(workspace, preview.id())).isInstanceOf(ResourceNotFoundException.class);
    }

    private PdfImportService service()
    {
        authenticate(owner);
        when(access.snapshot(workspace.toString())).thenReturn(
                        new DatabaseCsvWorkspaceAccess.Snapshot(workspace, 3, "token", BookingModelTest.client()));
        return new PdfImportService(access, clock);
    }

    private PdfImportService.Preview upload(PdfImportService service) throws Exception
    {
        return service.upload(workspace, List
                        .of(new MockMultipartFile("files", "broken.pdf", "application/pdf", new byte[] { 1, 2, 3 })));
    }

    private static void authenticate(UUID id)
    {
        var principal = mock(PortfolioOidcPrincipal.class);
        when(principal.localUserId()).thenReturn(id);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, ""));
    }

    private static final class MutableClock extends Clock
    {
        Instant now = Instant.parse("2026-01-01T12:00:00Z");

        @Override
        public ZoneId getZone()
        {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone)
        {
            return this;
        }

        @Override
        public Instant instant()
        {
            return now;
        }
    }
}
