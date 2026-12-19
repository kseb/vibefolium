package name.abuchen.portfolio.headless;

import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/workspaces/{workspaceId}")
class BookingController
{
    record PreviewRequest(String transactionId, BookingModel.Draft draft) {
    }

    private final BookingService bookings;

    BookingController(BookingService bookings)
    {
        this.bookings = bookings;
    }

    @GetMapping("/booking-options")
    BookingService.Options options(@PathVariable("workspaceId") UUID workspaceId)
    {
        return bookings.options(workspaceId);
    }

    @GetMapping("/transactions/{id}/details")
    BookingService.Preview details(@PathVariable("workspaceId") UUID workspaceId, @PathVariable("id") String id)
    {
        return bookings.details(workspaceId, id);
    }

    @PostMapping("/transactions/preview")
    BookingService.Preview preview(@PathVariable("workspaceId") UUID workspaceId, @RequestBody PreviewRequest request)
    {
        return bookings.preview(workspaceId, request.transactionId(), request.draft());
    }

    @PostMapping("/transactions")
    BookingService.Result create(@PathVariable("workspaceId") UUID workspaceId,
                    @RequestParam("expectedDataVersion") long expectedDataVersion,
                    @RequestBody BookingModel.Draft draft)
    {
        return bookings.save(workspaceId, null, expectedDataVersion, draft);
    }

    @PutMapping("/transactions/{id}")
    BookingService.Result update(@PathVariable("workspaceId") UUID workspaceId, @PathVariable("id") String id,
                    @RequestParam("expectedDataVersion") long expectedDataVersion,
                    @RequestBody BookingModel.Draft draft)
    {
        return bookings.save(workspaceId, id, expectedDataVersion, draft);
    }

    @PostMapping("/booking-entities")
    BookingService.EntityResult entity(@PathVariable("workspaceId") UUID workspaceId,
                    @RequestBody BookingService.EntityRequest request)
    {
        return bookings.createEntity(workspaceId, request);
    }
}
