package ticketing.api.domain.ticket;

/**
 * 티켓팅 Redis 키.
 * {eventId} 중괄호는 Redis Cluster 해시 태그라, 같은 이벤트의 키가 한 슬롯에 모여 Lua에서 함께 다룰 수 있다.
 */
public final class TicketKeys {

    private TicketKeys() {
    }

    public static String config(String eventId) {
        return "ticket:{" + eventId + "}:config";
    }

    public static String count(String eventId) {
        return "ticket:{" + eventId + "}:count";
    }

    public static String issued(String eventId) {
        return "ticket:{" + eventId + "}:issued";
    }

    public static String log(String eventId) {
        return "ticket:{" + eventId + "}:log";
    }

    public static String rateLimit(long userId) {
        return "ratelimit:ticket:" + userId;
    }
}
