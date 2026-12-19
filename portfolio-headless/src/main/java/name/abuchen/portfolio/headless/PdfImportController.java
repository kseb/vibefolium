package name.abuchen.portfolio.headless;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/workspaces/{workspaceId}/imports/pdf")
class PdfImportController
{
    private final PdfImportService service;

    PdfImportController(PdfImportService service)
    {
        this.service = service;
    }

    @PostMapping(consumes = "multipart/form-data")
    PdfImportService.Preview upload(@PathVariable("workspaceId") UUID workspaceId,
                    @RequestParam("files") List<MultipartFile> files) throws IOException
    {
        return service.upload(workspaceId, files);
    }

    @PutMapping("/{sessionId}")
    PdfImportService.Preview update(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("sessionId") String sessionId, @RequestBody PdfImportService.Update request)
    {
        return service.update(workspaceId, sessionId, request);
    }

    @PostMapping("/{sessionId}/entities")
    PdfImportService.Preview entity(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("sessionId") String sessionId, @RequestBody BookingService.EntityRequest request)
    {
        return service.createEntity(workspaceId, sessionId, request);
    }

    @PostMapping("/{sessionId}/confirm")
    PdfImportService.Result confirm(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("sessionId") String sessionId)
    {
        return service.confirm(workspaceId, sessionId);
    }

    @DeleteMapping("/{sessionId}")
    void cancel(@PathVariable("workspaceId") UUID workspaceId, @PathVariable("sessionId") String sessionId)
    {
        service.cancel(workspaceId, sessionId);
    }
}
