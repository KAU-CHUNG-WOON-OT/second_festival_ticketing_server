package ticketing.archiver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import ticketing.archiver.stream.TicketIssueArchiver;

/**
 * 실제 Redis, MySQL(Testcontainers)로 Stream → MySQL 저장을 확인한다.
 * 테스트끼리 섞이지 않게 테스트마다 다른 이벤트를 쓴다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "archiver.event-ids=t1,t2,t3")
class TicketIssueArchiverTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TicketIssueArchiver archiver;

    @Test
    void Stream의_발급_내역을_빠짐없이_저장하고_ACK한다() {
        for (int rank = 1; rank <= 250; rank++) {
            append("t1", 1000 + rank, rank);
        }

        await().atMost(TIMEOUT).until(() -> savedCount("t1") == 250);
        await().atMost(TIMEOUT).until(() -> pendingCount("t1") == 0);
        Map<String, Object> first = jdbcTemplate.queryForMap(
                "SELECT user_id, ticket_rank, issued_at FROM ticket_issue WHERE event_id = 't1' AND ticket_rank = 1");
        assertThat(first.get("user_id")).isEqualTo(1001L);
        assertThat(first.get("issued_at").toString()).isEqualTo("2024-11-29T12:00:00.000005");
    }

    @Test
    void 같은_발급_내역이_다시_와도_한_건만_저장한다() {
        append("t2", 7, 1);
        await().atMost(TIMEOUT).until(() -> savedCount("t2") == 1);

        append("t2", 7, 1);

        await().atMost(TIMEOUT).until(() -> pendingCount("t2") == 0 && streamLength("t2") == 2);
        assertThat(savedCount("t2")).isEqualTo(1);
    }

    @Test
    void 읽고_ACK하지_못한_채_멈춘_메시지도_재시작_후_저장한다() {
        // 그룹을 만들어 둔 뒤 archiver를 멈춘다
        append("t3", 1, 1);
        await().atMost(TIMEOUT).until(() -> savedCount("t3") == 1);
        archiver.stop();

        // 저장 도중 죽은 상황: 같은 컨슈머가 읽기만 하고 ACK하지 않아 PEL에 남는다
        for (int rank = 2; rank <= 6; rank++) {
            append("t3", rank, rank);
        }
        redis.opsForStream().read(
                Consumer.from("archiver", "archiver-1"),
                StreamReadOptions.empty().count(100),
                StreamOffset.create(key("t3"), ReadOffset.lastConsumed()));
        assertThat(pendingCount("t3")).isEqualTo(5);

        archiver.start();

        await().atMost(TIMEOUT).until(() -> savedCount("t3") == 6 && pendingCount("t3") == 0);
    }

    // Lua의 XADD와 같은 형식. issuedAt = 2024-11-29T12:00:00.000005 (Asia/Seoul)
    private void append(String eventId, long userId, long rank) {
        redis.opsForStream().add(key(eventId), Map.of(
                "userId", String.valueOf(userId),
                "rank", String.valueOf(rank),
                "issuedAt", "1732849200.000005"
        ));
    }

    private long savedCount(String eventId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM ticket_issue WHERE event_id = ?", Long.class, eventId);
    }

    private long pendingCount(String eventId) {
        try {
            return redis.opsForStream().pending(key(eventId), "archiver").getTotalPendingMessages();
        } catch (RuntimeException exception) {
            return -1;
        }
    }

    private long streamLength(String eventId) {
        return redis.opsForStream().size(key(eventId));
    }

    private static String key(String eventId) {
        return "ticket:{" + eventId + "}:log";
    }
}
