package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.ReconciliationModel.*;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/workspaces/{workspace}/reconciliations")
class ReconciliationController
{
    private final ReconciliationService service;

    ReconciliationController(ReconciliationService service)
    {
        this.service = service;
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiDtos.ApiError> reconciliationError(ResponseStatusException error)
    {
        return ResponseEntity.status(error.getStatusCode())
                        .body(new ApiDtos.ApiError("RECONCILIATION_FAILED", error.getReason(), null, Map.of()));
    }

    @GetMapping("/provider")
    Provider provider(@PathVariable("workspace") UUID workspace)
    {
        return service.provider(workspace);
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    View upload(@PathVariable("workspace") UUID workspace, @RequestParam("files") List<MultipartFile> files,
                    @RequestParam(value = "mode", defaultValue = "reconcile") String mode) throws IOException
    {
        return service.upload(workspace, files, mode);
    }

    @GetMapping("/{id}")
    View get(@PathVariable("workspace") UUID workspace, @PathVariable("id") UUID id)
    {
        return service.get(workspace, id);
    }

    @PutMapping("/{id}")
    View decide(@PathVariable("workspace") UUID workspace, @PathVariable("id") UUID id,
                    @RequestBody Decisions decisions) throws IOException
    {
        return service.decide(workspace, id, decisions);
    }

    @PutMapping("/{id}/booking-amounts")
    View editAmounts(@PathVariable("workspace") UUID workspace, @PathVariable("id") UUID id,
                    @RequestBody AmountEditRequest request) throws IOException
    {
        return service.editAmounts(workspace, id, request);
    }

    @PostMapping("/{id}/disclosure")
    Disclosure disclosure(@PathVariable("workspace") UUID workspace, @PathVariable("id") UUID id)
    {
        return service.disclosure(workspace, id);
    }

    @PostMapping("/{id}/analyze")
    View analyze(@PathVariable("workspace") UUID workspace, @PathVariable("id") UUID id, @RequestBody Consent consent) throws IOException
    {
        return service.analyze(workspace, id, consent);
    }

    @PostMapping("/{id}/review/disclosure")
    ReviewDisclosure reviewDisclosure(@PathVariable("workspace") UUID workspace, @PathVariable("id") UUID id)
    {
        return service.reviewDisclosure(workspace, id);
    }

    @PostMapping("/{id}/review")
    View review(@PathVariable("workspace") UUID workspace, @PathVariable("id") UUID id,
                    @RequestBody Consent consent) throws IOException
    {
        return service.review(workspace, id, consent);
    }

    @PostMapping("/{id}/review/selection")
    View reviewSelection(@PathVariable("workspace") UUID workspace, @PathVariable("id") UUID id,
                    @RequestBody ReviewSelection selection) throws IOException
    {
        return service.reviewSelection(workspace, id, selection);
    }

    @PostMapping("/{id}/transfer-selection")
    View transferSelection(@PathVariable("workspace") UUID workspace, @PathVariable("id") UUID id,
                    @RequestBody TransferSelection selection) throws IOException
    {
        return service.transferSelection(workspace, id, selection);
    }

    @GetMapping("/{id}/bookings")
    List<ReconciliationService.BookingChoice> bookings(@PathVariable("workspace") UUID workspace,
                    @PathVariable("id") UUID id, @RequestParam("ownerId") String ownerId,
                    @RequestParam(value = "date", required = false) LocalDate date)
    {
        return service.search(workspace, id, ownerId, date);
    }

    @PostMapping("/{id}/confirm")
    Result confirm(@PathVariable("workspace") UUID workspace, @PathVariable("id") UUID id,
                    @RequestBody Confirmation request)
    {
        return service.confirm(workspace, id, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cancel(@PathVariable("workspace") UUID workspace, @PathVariable("id") UUID id)
    {
        service.cancel(workspace, id);
    }
}
