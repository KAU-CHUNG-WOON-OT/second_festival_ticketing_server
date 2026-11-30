package ticketing.api.domain.ticket;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;
import ticketing.api.domain.user.StudentType;

/**
 * Redis HASH ticket:{eventId}:config 에서 이벤트 설정을 읽는다.
 *
 * 필드 형식
 *   name                  1일차
 *   total                 900
 *   window:UNDERGRADUATE  2026-11-20T10:00:00|2026-11-20T15:00:00
 *
 * 오픈 순간에는 모든 요청이 같은 설정을 읽으므로 짧게(기본 1초) 캐시해 Redis 왕복을 줄인다.
 * 없는 이벤트도 캐시해 잘못된 eventId 요청이 매번 Redis까지 가지 않게 한다.
 */
@Repository
public class TicketEventRepository {

    private static final String WINDOW_PREFIX = "window:";

    private final StringRedisTemplate redis;
    private final Clock clock;
    private final Duration cacheTtl;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public TicketEventRepository(
            StringRedisTemplate redis,
            Clock clock,
            @Value("${ticket.event-cache-ttl:1s}") Duration cacheTtl
    ) {
        this.redis = redis;
        this.clock = clock;
        this.cacheTtl = cacheTtl;
    }

    public Optional<TicketEvent> find(String eventId) {
        long now = clock.millis();
        Cached cached = cache.get(eventId);
        if (cached != null && cached.expiresAt > now) {
            return cached.event;
        }
        Optional<TicketEvent> loaded = load(eventId);
        cache.put(eventId, new Cached(loaded, now + cacheTtl.toMillis()));
        return loaded;
    }

    private Optional<TicketEvent> load(String eventId) {
        Map<Object, Object> fields = redis.opsForHash().entries(TicketKeys.config(eventId));
        if (fields.isEmpty()) {
            return Optional.empty();
        }

        Map<StudentType, SaleWindow> windows = new EnumMap<>(StudentType.class);
        fields.forEach((key, value) -> {
            String field = key.toString();
            if (!field.startsWith(WINDOW_PREFIX)) {
                return;
            }
            StudentType type = StudentType.fromClaim(field.substring(WINDOW_PREFIX.length()));
            if (type != null) {
                windows.put(type, parseWindow(value.toString()));
            }
        });

        return Optional.of(new TicketEvent(
                eventId,
                String.valueOf(fields.getOrDefault("name", eventId)),
                Long.parseLong(fields.get("total").toString()),
                windows
        ));
    }

    private SaleWindow parseWindow(String value) {
        String[] range = value.split("\\|");
        return new SaleWindow(LocalDateTime.parse(range[0]), LocalDateTime.parse(range[1]));
    }

    private record Cached(Optional<TicketEvent> event, long expiresAt) {
    }
}
