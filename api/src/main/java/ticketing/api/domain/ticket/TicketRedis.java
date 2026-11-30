package ticketing.api.domain.ticket;

import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scripting.support.ResourceScriptSource;
import org.springframework.stereotype.Component;

/**
 * 발급과 요청 제한 Lua 스크립트를 실행한다.
 *
 * DefaultRedisScript는 스크립트 본문의 SHA1을 미리 계산해 EVALSHA로 호출하고,
 * Redis가 재시작돼 캐시가 비어 NOSCRIPT가 오면 EVAL로 본문을 보내 다시 등록한다.
 * 스크립트는 고정이고 사용자 값은 KEYS/ARGV로만 넘긴다 (캐시 재사용, 인젝션 방지).
 */
@Component
public class TicketRedis {

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> ISSUE = script("scripts/issue.lua", List.class);
    private static final DefaultRedisScript<Long> RATE_LIMIT = script("scripts/rate_limit.lua", Long.class);

    private final StringRedisTemplate redis;

    public TicketRedis(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public IssueResult issue(String eventId, long userId, long totalCount, boolean open) {
        List<?> result = redis.execute(
                ISSUE,
                List.of(TicketKeys.count(eventId), TicketKeys.issued(eventId), TicketKeys.log(eventId)),
                String.valueOf(userId),
                String.valueOf(totalCount),
                open ? "1" : "0"
        );
        return IssueResult.from(((Number) result.get(0)).longValue(), String.valueOf(result.get(1)));
    }

    /** 이번 윈도우에서 몇 번째 요청인지 돌려준다. */
    public long countRequest(long userId, long windowMillis) {
        return redis.execute(RATE_LIMIT, List.of(TicketKeys.rateLimit(userId)), String.valueOf(windowMillis));
    }

    private static <T> DefaultRedisScript<T> script(String path, Class<T> resultType) {
        DefaultRedisScript<T> script = new DefaultRedisScript<>();
        script.setScriptSource(new ResourceScriptSource(new ClassPathResource(path)));
        script.setResultType(resultType);
        return script;
    }
}
