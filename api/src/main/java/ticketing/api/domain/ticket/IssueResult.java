package ticketing.api.domain.ticket;

import java.time.Instant;

/**
 * 발급 Lua 스크립트의 반환값.
 * rank, issuedAt은 ISSUED, ALREADY_ISSUED일 때만 있다.
 */
public record IssueResult(
        Outcome outcome,
        long rank,
        Instant issuedAt
) {

    public enum Outcome {
        ISSUED,
        ALREADY_ISSUED,
        NOT_OPEN,
        SOLD_OUT
    }

    /** 스크립트가 돌려준 {상태, "순번|초.마이크로초"}를 해석한다. */
    static IssueResult from(long code, String value) {
        return switch ((int) code) {
            case 1 -> ticket(Outcome.ISSUED, value);
            case 2 -> ticket(Outcome.ALREADY_ISSUED, value);
            case 3 -> new IssueResult(Outcome.NOT_OPEN, 0, null);
            case 0 -> new IssueResult(Outcome.SOLD_OUT, 0, null);
            default -> throw new IllegalStateException("알 수 없는 발급 결과: " + code);
        };
    }

    private static IssueResult ticket(Outcome outcome, String value) {
        String[] parts = value.split("\\|");
        String[] time = parts[1].split("\\.");
        Instant issuedAt = Instant.ofEpochSecond(Long.parseLong(time[0]), Long.parseLong(time[1]) * 1_000);
        return new IssueResult(outcome, Long.parseLong(parts[0]), issuedAt);
    }
}
