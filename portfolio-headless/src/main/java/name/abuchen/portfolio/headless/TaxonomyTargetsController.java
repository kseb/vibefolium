package name.abuchen.portfolio.headless;

import java.util.UUID;

import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/workspaces/{workspaceId}/taxonomies/{taxonomyId}/targets")
class TaxonomyTargetsController
{
    private final TaxonomyTargetsService targets;

    TaxonomyTargetsController(TaxonomyTargetsService targets)
    {
        this.targets = targets;
    }

    @PatchMapping
    TaxonomyTargetsService.Result update(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("taxonomyId") String taxonomyId,
                    @RequestParam("expectedDataVersion") long expectedDataVersion, @RequestBody JsonNode request)
    {
        return targets.update(workspaceId, taxonomyId, expectedDataVersion, request);
    }
}
