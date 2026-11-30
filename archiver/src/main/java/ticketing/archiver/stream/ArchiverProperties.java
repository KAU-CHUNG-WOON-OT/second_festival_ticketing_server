package ticketing.archiver.stream;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * application.yml의 archiver.* 값.
 *
 * @param eventIds  장부를 옮길 이벤트 (ticket:{eventId}:log)
 * @param group     컨슈머 그룹 이름
 * @param consumer  이 프로세스의 컨슈머 이름. PEL(처리 대기 목록)이 컨슈머별로 관리되므로 재시작해도 같아야 한다
 * @param batchSize 한 번에 읽을 최대 건수. 너무 크면 XREADGROUP 한 번이 Redis 메인 스레드를 오래 잡는다
 * @param block     새 메시지가 없을 때 기다리는 시간. Redis 명령 타임아웃보다 짧아야 한다
 */
@ConfigurationProperties(prefix = "archiver")
public record ArchiverProperties(
        List<String> eventIds,
        String group,
        String consumer,
        int batchSize,
        Duration block
) {
}
