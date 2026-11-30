package ticketing.api.domain.ticket;

import java.time.LocalDateTime;

/**
 * 학생 유형 하나의 신청 시간대. 시각은 Asia/Seoul 기준.
 * 시작 시각은 포함, 마감 시각은 포함하지 않는다.
 */
public record SaleWindow(
        LocalDateTime opensAt,
        LocalDateTime closesAt
) {

    public boolean isOpen(LocalDateTime now) {
        return !now.isBefore(opensAt) && now.isBefore(closesAt);
    }

    public boolean isBeforeOpen(LocalDateTime now) {
        return now.isBefore(opensAt);
    }
}
