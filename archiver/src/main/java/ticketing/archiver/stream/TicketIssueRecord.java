package ticketing.archiver.stream;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;

/**
 * Stream 메시지 한 건 (Lua의 XADD userId, rank, issuedAt).
 * issuedAt은 Redis TIME을 "초.마이크로초(6자리)"로 기록한 값이다.
 */
public record TicketIssueRecord(
        String eventId,
        long userId,
        long rank,
        LocalDateTime issuedAt,
        String streamId
) {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    public static TicketIssueRecord of(String eventId, String streamId, Map<String, String> fields) {
        String[] time = fields.get("issuedAt").split("\\.");
        Instant instant = Instant.ofEpochSecond(Long.parseLong(time[0]), Long.parseLong(time[1]) * 1_000);
        return new TicketIssueRecord(
                eventId,
                Long.parseLong(fields.get("userId")),
                Long.parseLong(fields.get("rank")),
                LocalDateTime.ofInstant(instant, SEOUL),
                streamId
        );
    }
}
