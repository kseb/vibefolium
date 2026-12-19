package name.abuchen.portfolio.headless;

import java.util.List;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/workspaces/{workspaceId}/securities/{securityId}/merge")
class SecurityMergeController
{
    private final SecurityMergeService merges;
    SecurityMergeController(SecurityMergeService merges) { this.merges = merges; }

    @GetMapping
    List<SecurityMergeService.SecurityOption> options(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("securityId") String securityId)
    { return merges.options(workspaceId, securityId); }

    @PostMapping("/preview")
    SecurityMergeService.Preview preview(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("securityId") String securityId, @RequestBody SecurityMergeService.Request request)
    { return merges.preview(workspaceId, securityId, request); }

    @PostMapping
    SecurityMergeService.Result merge(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("securityId") String securityId, @RequestParam("expectedDataVersion") long expectedDataVersion,
                    @RequestBody SecurityMergeService.Request request)
    { return merges.merge(workspaceId, securityId, expectedDataVersion, request); }
}
