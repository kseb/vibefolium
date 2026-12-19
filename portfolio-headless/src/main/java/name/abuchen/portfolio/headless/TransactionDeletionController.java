package name.abuchen.portfolio.headless;

import java.util.UUID;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/workspaces/{workspaceId}/transactions")
class TransactionDeletionController
{
    private final TransactionDeletionService deletions;

    TransactionDeletionController(TransactionDeletionService deletions)
    {
        this.deletions = deletions;
    }

    @DeleteMapping
    TransactionDeletionService.Result delete(@PathVariable("workspaceId") UUID workspaceId,
                    @RequestBody TransactionDeletionService.Request request)
    {
        return deletions.delete(workspaceId, request);
    }
}
