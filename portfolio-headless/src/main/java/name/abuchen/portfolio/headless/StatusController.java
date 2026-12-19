package name.abuchen.portfolio.headless;

import java.util.List;
import java.util.stream.Collectors;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
record StatusController(StatusInventory inventory, CleanupJobs cleanup, QuoteMonitoring quotes)
{
    record Report(StatusInventory.Status inventory, List<CleanupJobs.Status> jobs, QuoteMonitoring.Status quotes)
    {
    }

    @GetMapping("/api/admin/status") //$NON-NLS-1$
    ResponseEntity<Report> report()
    {
        var status = inventory.status();
        var workspaceNames = status.users().stream().flatMap(user -> user.workspaces().stream())
                        .collect(Collectors.toMap(StatusInventory.Workspace::id, StatusInventory.Workspace::name));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                        .body(new Report(status, cleanup.status(), quotes.status(workspaceNames)));
    }
}
