package ticketing.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import ticketing.api.domain.ticket.TicketIssueResponse;
import ticketing.api.domain.ticket.TicketKeys;
import ticketing.api.domain.ticket.TicketService;
import ticketing.api.domain.user.StudentType;
import ticketing.api.exception.BusinessException;
import ticketing.api.exception.ErrorCode;
import ticketing.api.security.jwt.LoginUser;
import ticketing.api.support.TestTokens;

/**
 * 실제 Redis(Testcontainers)에 Lua 스크립트를 실행해 발급 규칙을 확인한다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class TicketIssueIntegrationTest {

    private static final String EVENT = "day1";
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private TicketService ticketService;

    @BeforeEach
    void flush() {
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushAll();
            return null;
        });
    }

    @Test
    void 동시_요청_1000건에_재고_900이면_정확히_900장을_빈_번호_없이_발급한다() throws Exception {
        openEvent(900);

        List<Future<String>> results = new ArrayList<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (long userId = 1; userId <= 1000; userId++) {
                LoginUser user = new LoginUser(userId, StudentType.UNDERGRADUATE);
                results.add(executor.submit(() -> {
                    try {
                        TicketIssueResponse response = ticketService.issue(EVENT, user);
                        return response.status() + ":" + response.rank();
                    } catch (BusinessException exception) {
                        return exception.getErrorCode().name();
                    }
                }));
            }
        }

        List<String> outcomes = new ArrayList<>();
        for (Future<String> result : results) {
            outcomes.add(result.get());
        }
        Set<Long> ranks = outcomes.stream()
                .filter(outcome -> outcome.startsWith("ISSUED:"))
                .map(outcome -> Long.parseLong(outcome.substring("ISSUED:".length())))
                .collect(Collectors.toCollection(TreeSet::new));

        assertThat(outcomes.stream().filter(outcome -> outcome.startsWith("ISSUED:"))).hasSize(900);
        assertThat(outcomes.stream().filter(ErrorCode.TICKET_SOLD_OUT.name()::equals)).hasSize(100);
        assertThat(ranks).containsExactlyElementsOf(LongStream.rangeClosed(1, 900).boxed().toList());
        assertThat(redis.opsForValue().get(TicketKeys.count(EVENT))).isEqualTo("900");
        assertThat(redis.opsForHash().size(TicketKeys.issued(EVENT))).isEqualTo(900);
        assertThat(redis.opsForStream().size(TicketKeys.log(EVENT))).isEqualTo(900);
    }

    @Test
    void 발급하면_순번과_발급_시각을_응답한다() throws Exception {
        openEvent(900);

        issue(1L, "UNDERGRADUATE")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.status").value("ISSUED"))
                .andExpect(jsonPath("$.data.eventId").value(EVENT))
                .andExpect(jsonPath("$.data.rank").value(1))
                .andExpect(jsonPath("$.data.issuedAt").value(org.hamcrest.Matchers.matchesPattern(
                        "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}")));
    }

    @Test
    void 다시_요청하면_처음_받은_티켓을_그대로_돌려준다() throws Exception {
        openEvent(900);
        issue(1L, "UNDERGRADUATE");
        issue(2L, "UNDERGRADUATE");

        issue(1L, "UNDERGRADUATE")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ALREADY_ISSUED"))
                .andExpect(jsonPath("$.data.rank").value(1));
        assertThat(redis.opsForValue().get(TicketKeys.count(EVENT))).isEqualTo("2");
    }

    @Test
    void 이미_받은_사용자는_마감_후에도_자기_티켓을_받는다() throws Exception {
        openEvent(900);
        issue(1L, "UNDERGRADUATE");

        LocalDateTime now = LocalDateTime.now(SEOUL);
        saveEvent(900, now.minusHours(3), now.minusHours(1));

        issue(1L, "UNDERGRADUATE")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ALREADY_ISSUED"));
    }

    @Test
    void 오픈_전이면_409() throws Exception {
        LocalDateTime now = LocalDateTime.now(SEOUL);
        saveEvent(900, now.plusHours(1), now.plusHours(2));

        issue(1L, "UNDERGRADUATE")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TICKET-409"))
                .andExpect(jsonPath("$.message").value(ErrorCode.TICKET_NOT_OPEN.getMessage()));
    }

    @Test
    void 마감_후면_409_마감_문구() throws Exception {
        LocalDateTime now = LocalDateTime.now(SEOUL);
        saveEvent(900, now.minusHours(2), now.minusHours(1));

        issue(1L, "UNDERGRADUATE")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TICKET-409"))
                .andExpect(jsonPath("$.message").value(ErrorCode.TICKET_CLOSED.getMessage()));
    }

    @Test
    void 매진이면_410() throws Exception {
        openEvent(1);
        issue(1L, "UNDERGRADUATE");

        issue(2L, "UNDERGRADUATE")
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("TICKET-410"));
    }

    @Test
    void 없는_이벤트면_404() throws Exception {
        issue(1L, "UNDERGRADUATE")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TICKET-404"));
    }

    @Test
    void 시간대가_없는_학생_유형이면_403() throws Exception {
        openEvent(900);

        issue(1L, "ON_LEAVE")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("TICKET-403"));
    }

    @Test
    void 추가_정보를_등록하지_않은_사용자면_403() throws Exception {
        openEvent(900);

        issue(1L, null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("TICKET-403"));
    }

    @Test
    void 같은_사용자가_1초에_3번을_넘게_요청하면_429() throws Exception {
        openEvent(900);
        for (int i = 0; i < 3; i++) {
            issue(1L, "UNDERGRADUATE").andExpect(status().isOk());
        }

        issue(1L, "UNDERGRADUATE")
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("TICKET-429"));
    }

    private ResultActions issue(long userId, String studentType) throws Exception {
        return mockMvc.perform(post("/api/tickets/events/" + EVENT)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.access(userId, studentType)));
    }

    // 학부·대학원만 지금 열려 있고 휴학은 시간대 없음
    private void openEvent(long total) {
        LocalDateTime now = LocalDateTime.now(SEOUL);
        saveEvent(total, now.minusHours(1), now.plusHours(1));
    }

    private void saveEvent(long total, LocalDateTime opensAt, LocalDateTime closesAt) {
        String window = opensAt.withNano(0) + "|" + closesAt.withNano(0);
        redis.opsForHash().putAll(TicketKeys.config(EVENT), Map.of(
                "name", "1일차",
                "total", String.valueOf(total),
                "window:UNDERGRADUATE", window,
                "window:GRADUATE", window
        ));
    }
}
