package ticketing.api.config;

import java.time.Clock;
import java.time.ZoneId;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 신청 시간 판정과 응답 시각의 기준 시계. 서버의 기본 시간대와 상관없이 Asia/Seoul로 고정한다.
 * 테스트에서는 고정 시계로 바꿔 시간대 경계를 확인할 수 있다.
 */
@Configuration
public class ClockConfig {

    @Bean
    public Clock clock() {
        return Clock.system(ZoneId.of("Asia/Seoul"));
    }
}
