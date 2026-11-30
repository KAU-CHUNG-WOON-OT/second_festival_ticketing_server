package ticketing.api.domain.ticket;

import java.util.Map;
import ticketing.api.domain.user.StudentType;

/**
 * 티켓팅 이벤트 설정 (ticket:{eventId}:config).
 * 시간대가 없는 학생 유형은 신청 대상이 아니다.
 */
public record TicketEvent(
        String eventId,
        String name,
        long totalCount,
        Map<StudentType, SaleWindow> windows
) {

    public SaleWindow windowFor(StudentType studentType) {
        return windows.get(studentType);
    }
}
