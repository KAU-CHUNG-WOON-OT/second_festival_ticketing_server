package ticketing.api.domain.ticket;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import ticketing.api.exception.BusinessException;
import ticketing.api.exception.ErrorCode;
import ticketing.api.security.jwt.LoginUser;

/**
 * 티켓 발급.
 *
 * 순서: 학생 유형 확인 → 요청 제한 → 이벤트 설정 → 신청 시간 판정 → Lua 1회
 * 신청 시간은 앱에서 판정해 결과만 Lua에 넘긴다. 공유 데이터를 건드리지 않는 판정이라 서버마다 따로 해도 같다.
 * 시간 밖이어도 Lua는 호출한다. 이미 받은 사람에게는 시간과 상관없이 티켓을 돌려줘야 하기 때문이다.
 *
 * 구간별 소요 시간은 ticket.issue.step 타이머(step=rate_limit, event, lua)로 남긴다.
 */
@Service
public class TicketService {

    private static final DateTimeFormatter ISSUED_AT_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS");

    private final TicketEventRepository events;
    private final TicketRedis ticketRedis;
    private final Clock clock;
    private final int rateLimitCount;
    private final long rateLimitWindowMillis;
    private final Timer rateLimitTimer;
    private final Timer eventTimer;
    private final Timer luaTimer;

    public TicketService(
            TicketEventRepository events,
            TicketRedis ticketRedis,
            Clock clock,
            MeterRegistry meterRegistry,
            @Value("${ticket.rate-limit.count:3}") int rateLimitCount,
            @Value("${ticket.rate-limit.window:1s}") Duration rateLimitWindow
    ) {
        this.events = events;
        this.ticketRedis = ticketRedis;
        this.clock = clock;
        this.rateLimitCount = rateLimitCount;
        this.rateLimitWindowMillis = rateLimitWindow.toMillis();
        this.rateLimitTimer = stepTimer(meterRegistry, "rate_limit");
        this.eventTimer = stepTimer(meterRegistry, "event");
        this.luaTimer = stepTimer(meterRegistry, "lua");
    }

    public TicketIssueResponse issue(String eventId, LoginUser user) {
        if (user.studentType() == null) {
            throw new BusinessException(ErrorCode.TICKET_NOT_ELIGIBLE);
        }

        long requests = redisCall(rateLimitTimer, () -> ticketRedis.countRequest(user.userId(), rateLimitWindowMillis));
        if (requests > rateLimitCount) {
            throw new BusinessException(ErrorCode.TICKET_TOO_MANY_REQUESTS);
        }

        TicketEvent event = redisCall(eventTimer, () -> events.find(eventId))
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_EVENT_NOT_FOUND));
        SaleWindow window = event.windowFor(user.studentType());
        if (window == null) {
            throw new BusinessException(ErrorCode.TICKET_NOT_ELIGIBLE);
        }

        LocalDateTime now = LocalDateTime.now(clock);
        IssueResult result = redisCall(luaTimer,
                () -> ticketRedis.issue(eventId, user.userId(), event.totalCount(), window.isOpen(now)));

        return switch (result.outcome()) {
            case ISSUED, ALREADY_ISSUED -> new TicketIssueResponse(
                    result.outcome().name(),
                    eventId,
                    result.rank(),
                    LocalDateTime.ofInstant(result.issuedAt(), clock.getZone()).format(ISSUED_AT_FORMAT)
            );
            case NOT_OPEN -> throw new BusinessException(
                    window.isBeforeOpen(now) ? ErrorCode.TICKET_NOT_OPEN : ErrorCode.TICKET_CLOSED);
            case SOLD_OUT -> throw new BusinessException(ErrorCode.TICKET_SOLD_OUT);
        };
    }

    /** Redis 연결 실패·타임아웃은 500이 아니라 503으로 응답해 클라이언트가 재시도하게 한다. */
    private <T> T redisCall(Timer timer, Supplier<T> call) {
        try {
            return timer.record(call);
        } catch (DataAccessException exception) {
            throw new BusinessException(ErrorCode.TICKET_UNAVAILABLE);
        }
    }

    private static Timer stepTimer(MeterRegistry registry, String step) {
        return Timer.builder("ticket.issue.step")
                .description("티켓 발급 구간별 소요 시간")
                .tag("step", step)
                .publishPercentiles(0.5, 0.95, 0.99)
                .register(registry);
    }
}
