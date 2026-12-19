package name.abuchen.portfolio.headless;

import java.util.Map;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/workspaces/{workspaceId}/securities/{securityId}")
class SecurityMetadataController
{
    private final SecurityMetadataService metadata;

    SecurityMetadataController(SecurityMetadataService metadata)
    {
        this.metadata = metadata;
    }

    @GetMapping("/metadata")
    SecurityMetadataService.Metadata get(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("securityId") String securityId)
    {
        return metadata.get(workspaceId, securityId);
    }

    @PatchMapping
    SecurityMetadataService.Metadata update(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("securityId") String securityId,
                    @RequestParam("expectedDataVersion") long expectedDataVersion,
                    @RequestBody Map<String, Object> fields)
    {
        return metadata.update(workspaceId, securityId, expectedDataVersion, fields);
    }
}
