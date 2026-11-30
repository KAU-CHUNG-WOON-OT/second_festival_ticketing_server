package ticketing.api.domain.ticket;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ticketing.api.response.ApiResponse;
import ticketing.api.security.jwt.CurrentUser;
import ticketing.api.security.jwt.LoginUser;

@RestController
@RequestMapping("/api/tickets")
public class TicketController {

    private final TicketService ticketService;

    public TicketController(TicketService ticketService) {
        this.ticketService = ticketService;
    }

    /** 티켓 발급. 이미 받았으면 같은 티켓을 돌려준다 (재시도에 안전). */
    @PostMapping("/events/{eventId}")
    public ApiResponse<TicketIssueResponse> issue(@PathVariable String eventId, @CurrentUser LoginUser user) {
        TicketIssueResponse response = ticketService.issue(eventId, user);
        String message = "ISSUED".equals(response.status()) ? "티켓이 발급되었어요" : "이미 발급받은 티켓이에요";
        return ApiResponse.success(message, response);
    }
}
