package ticketing.api.domain.ticket;

/**
 * 발급 API 응답. issuedAt은 Asia/Seoul, 밀리초 3자리 (예: 2026-11-20T10:00:00.412)
 */
public record TicketIssueResponse(
        String status,
        String eventId,
        long rank,
        String issuedAt
) {
}
