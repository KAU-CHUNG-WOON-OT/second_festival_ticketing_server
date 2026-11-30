-- 발급 기록. 축제가 끝나고 Redis를 내린 뒤에도 남는 영구 기록이다.
-- (user_id, event_id) 유니크: archiver가 같은 메시지를 다시 처리해도 한 건만 남는다.
-- rank는 MySQL 8 예약어라 ticket_rank로 쓴다.
CREATE TABLE IF NOT EXISTS ticket_issue (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    event_id    VARCHAR(50)  NOT NULL,
    user_id     BIGINT       NOT NULL,
    ticket_rank INT          NOT NULL,
    issued_at   DATETIME(6)  NOT NULL COMMENT 'Redis 서버 시각, Asia/Seoul',
    stream_id   VARCHAR(40)  NOT NULL COMMENT 'Redis Stream 메시지 ID',
    archived_at DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_ticket_issue_user_event (user_id, event_id),
    UNIQUE KEY uk_ticket_issue_event_rank (event_id, ticket_rank)
);
