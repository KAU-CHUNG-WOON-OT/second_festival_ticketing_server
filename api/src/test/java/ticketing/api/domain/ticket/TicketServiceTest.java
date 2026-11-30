package ticketing.api.domain.ticket;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import ticketing.api.domain.user.StudentType;
import ticketing.api.exception.BusinessException;
import ticketing.api.exception.ErrorCode;
import ticketing.api.security.jwt.LoginUser;

class TicketServiceTest {

    private final Clock clock = Clock.system(ZoneId.of("Asia/Seoul"));
    private final TicketEventRepository events = mock(TicketEventRepository.class);
    private final TicketRedis ticketRedis = mock(TicketRedis.class);
    private final TicketService service = new TicketService(
            events, ticketRedis, clock, new SimpleMeterRegistry(), 3, Duration.ofSeconds(1));

    private final LoginUser user = new LoginUser(1L, StudentType.UNDERGRADUATE);

    @Test
    void Redis에_연결할_수_없으면_503() {
        when(ticketRedis.countRequest(anyLong(), anyLong()))
                .thenThrow(new RedisConnectionFailureException("connection refused"));

        assertThatThrownBy(() -> service.issue("day1", user))
                .isInstanceOf(BusinessException.class)
                .extracting(exception -> ((BusinessException) exception).getErrorCode())
                .isEqualTo(ErrorCode.TICKET_UNAVAILABLE);
    }

    @Test
    void 발급_스크립트_실행_중_연결이_끊겨도_503() {
        LocalDateTime now = LocalDateTime.now(clock);
        when(ticketRedis.countRequest(anyLong(), anyLong())).thenReturn(1L);
        when(events.find("day1")).thenReturn(Optional.of(new TicketEvent("day1", "1일차", 900,
                Map.of(StudentType.UNDERGRADUATE, new SaleWindow(now.minusHours(1), now.plusHours(1))))));
        when(ticketRedis.issue(anyString(), anyLong(), anyLong(), anyBoolean()))
                .thenThrow(new RedisConnectionFailureException("connection reset"));

        assertThatThrownBy(() -> service.issue("day1", user))
                .isInstanceOf(BusinessException.class)
                .extracting(exception -> ((BusinessException) exception).getErrorCode())
                .isEqualTo(ErrorCode.TICKET_UNAVAILABLE);
    }
}
