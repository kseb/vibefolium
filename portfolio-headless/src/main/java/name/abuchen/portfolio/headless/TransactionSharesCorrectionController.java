package name.abuchen.portfolio.headless;

import java.util.UUID;

import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/workspaces/{workspaceId}/transactions/{transactionId}")
class TransactionSharesCorrectionController
{
    private final TransactionSharesCorrectionService corrections;

    TransactionSharesCorrectionController(TransactionSharesCorrectionService corrections)
    {
        this.corrections = corrections;
    }

    @PostMapping("/shares-preview")
    TransactionSharesCorrectionService.Preview preview(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("transactionId") String transactionId,
                    @RequestBody TransactionSharesCorrectionService.PreviewRequest request)
    {
        return corrections.preview(workspaceId, transactionId, request);
    }

    @PatchMapping("/shares")
    TransactionSharesCorrectionService.Result correct(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("transactionId") String transactionId,
                    @RequestParam("expectedDataVersion") long expectedDataVersion,
                    @RequestBody TransactionSharesCorrectionService.CorrectionRequest request)
    {
        return corrections.correct(workspaceId, transactionId, expectedDataVersion, request);
    }
}
