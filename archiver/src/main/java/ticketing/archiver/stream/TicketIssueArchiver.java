package ticketing.archiver.stream;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Redis Stream(ticket:{eventId}:log)의 발급 장부를 MySQL로 옮긴다.
 *
 * 반복: XREADGROUP으로 읽기 → MySQL 배치 INSERT → XACK
 * - 시작하면 먼저 이 컨슈머의 PEL(읽었지만 ACK하지 못한 메시지)부터 다시 처리한다. 저장 도중 죽었던 메시지가 여기 남아 있다.
 * - 저장이 끝난 뒤에만 ACK하므로, 저장 전에 죽어도 메시지를 잃지 않는다 (같은 메시지가 두 번 올 수는 있어 DB에서 중복을 막는다).
 * - archiver는 Redis 입장에서 일반 클라이언트라, MySQL INSERT 동안 Redis는 발급 요청을 계속 처리한다.
 *
 * 이벤트마다 가상 스레드 하나가 돈다.
 */
@Component
public class TicketIssueArchiver implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(TicketIssueArchiver.class);

    private final StringRedisTemplate redis;
    private final TicketIssueWriter writer;
    private final ArchiverProperties properties;
    private final List<Thread> workers = new ArrayList<>();
    private volatile boolean running;

    public TicketIssueArchiver(StringRedisTemplate redis, TicketIssueWriter writer, ArchiverProperties properties) {
        this.redis = redis;
        this.writer = writer;
        this.properties = properties;
    }

    @Override
    public void start() {
        running = true;
        for (String eventId : properties.eventIds()) {
            workers.add(Thread.ofVirtual().name("archiver-" + eventId).start(() -> run(eventId)));
        }
    }

    @Override
    public void stop() {
        running = false;
        for (Thread worker : workers) {
            try {
                worker.join(properties.block().toMillis() * 2);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }
        workers.clear();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void run(String eventId) {
        String key = "ticket:{" + eventId + "}:log";
        boolean pendingDone = false;

        while (running) {
            try {
                if (!pendingDone) {
                    createGroupIfAbsent(key);
                    // ID 0부터 읽으면 새 메시지가 아니라 이 컨슈머의 PEL을 돌려준다. 비면 다 처리한 것
                    pendingDone = processBatch(eventId, key, ReadOffset.from("0"), false) == 0;
                    continue;
                }
                // ">" = 아직 이 그룹의 누구에게도 전달되지 않은 새 메시지
                processBatch(eventId, key, ReadOffset.lastConsumed(), true);
            } catch (DataAccessException exception) {
                log.warn("발급 장부 저장 실패, 잠시 후 다시 시도: event={}, {}", eventId, exception.getMessage());
                pendingDone = false;
                sleep();
            }
        }
    }

    private int processBatch(String eventId, String key, ReadOffset offset, boolean block) {
        StreamReadOptions options = StreamReadOptions.empty().count(properties.batchSize());
        if (block) {
            options = options.block(properties.block());
        }
        List<MapRecord<String, Object, Object>> messages = redis.opsForStream().read(
                Consumer.from(properties.group(), properties.consumer()),
                options,
                StreamOffset.create(key, offset)
        );
        if (messages == null || messages.isEmpty()) {
            return 0;
        }

        List<TicketIssueRecord> records = new ArrayList<>(messages.size());
        List<RecordId> ids = new ArrayList<>(messages.size());
        for (MapRecord<String, Object, Object> message : messages) {
            records.add(TicketIssueRecord.of(eventId, message.getId().getValue(), toStringMap(message.getValue())));
            ids.add(message.getId());
        }

        writer.saveAll(records);
        redis.opsForStream().acknowledge(key, properties.group(), ids.toArray(RecordId[]::new));
        return messages.size();
    }

    // MKSTREAM: Lua가 아직 한 건도 쓰지 않아 Stream이 없어도 그룹을 만든다. 0: 처음부터 읽는다
    private void createGroupIfAbsent(String key) {
        try {
            redis.opsForStream().createGroup(key, ReadOffset.from("0"), properties.group());
        } catch (RedisSystemException exception) {
            if (!String.valueOf(exception.getMostSpecificCause().getMessage()).contains("BUSYGROUP")) {
                throw exception;
            }
        }
    }

    private static Map<String, String> toStringMap(Map<Object, Object> value) {
        Map<String, String> fields = new HashMap<>();
        value.forEach((field, fieldValue) -> fields.put(field.toString(), fieldValue.toString()));
        return fields;
    }

    private void sleep() {
        try {
            Thread.sleep(1_000);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }
}
