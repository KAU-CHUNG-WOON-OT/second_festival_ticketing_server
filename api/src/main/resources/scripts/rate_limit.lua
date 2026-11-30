-- 사용자별 요청 횟수 (고정 윈도우)
-- INCR과 만료 설정을 한 번에 실행해, 만료 없이 남는 키가 생기지 않게 한다.
--
-- KEYS[1] = ratelimit:ticket:{userId}
-- ARGV[1] = 윈도우 길이 (밀리초)
-- 반환: 이번 윈도우에서 몇 번째 요청인지

local count = redis.call('INCR', KEYS[1])
if count == 1 then
  redis.call('PEXPIRE', KEYS[1], ARGV[1])
end
return count
