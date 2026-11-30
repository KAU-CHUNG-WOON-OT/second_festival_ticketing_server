package ticketing.archiver.stream;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 발급 기록을 MySQL에 배치로 저장한다.
 *
 * 같은 메시지가 다시 와도(ACK 전에 재시작 등) 유니크 키 충돌은 무시하고 한 건만 남긴다.
 * INSERT IGNORE 대신 ON DUPLICATE KEY UPDATE를 쓴 이유: IGNORE는 중복뿐 아니라
 * 값 잘림 같은 다른 오류까지 경고로 바꿔 삼키기 때문이다.
 */
@Repository
public class TicketIssueWriter {

    private static final String SQL = """
            INSERT INTO ticket_issue (event_id, user_id, ticket_rank, issued_at, stream_id)
            VALUES (?, ?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE id = id
            """;

    private final JdbcTemplate jdbcTemplate;

    public TicketIssueWriter(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void saveAll(List<TicketIssueRecord> records) {
        jdbcTemplate.batchUpdate(SQL, records, records.size(), (statement, record) -> {
            statement.setString(1, record.eventId());
            statement.setLong(2, record.userId());
            statement.setLong(3, record.rank());
            statement.setObject(4, record.issuedAt());
            statement.setString(5, record.streamId());
        });
    }
}
