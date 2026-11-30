-- 티켓 발급 판정
-- Redis 메인 스레드에서 다른 명령이 끼어들지 않고 끝까지 실행되므로,
-- 중복 확인 → 신청 시간 → 재고 확인 → 발급이 하나의 원자적 연산이 된다.
--
-- KEYS[1] = ticket:{eventId}:count   발급 수 (= 마지막 순번)
-- KEYS[2] = ticket:{eventId}:issued  userId → "순번|초.마이크로초"
-- KEYS[3] = ticket:{eventId}:log     발급 장부 (archiver가 MySQL로 옮긴다)
-- ARGV[1] = userId
-- ARGV[2] = 총 수량
-- ARGV[3] = 신청 가능 여부 ('1' 또는 '0', 앱이 학생 유형별 시간대로 판정)
--
-- 반환: {상태, 값}  1 = 발급, 2 = 이미 발급, 3 = 신청 시간 아님, 0 = 매진

-- 이미 받은 사람은 시간 밖이나 매진 후에도 자기 티켓을 받는다 (재시도에 안전)
local prev = redis.call('HGET', KEYS[2], ARGV[1])
if prev then
  return {2, prev}
end

if ARGV[3] ~= '1' then
  return {3, ''}
end

local issued = tonumber(redis.call('GET', KEYS[1]) or '0')
if issued >= tonumber(ARGV[2]) then
  return {0, ''}
end

-- 여기부터 쓰기. 실패할 수 있는 판정은 모두 위에서 끝냈다 (Redis는 롤백이 없다)
local rank = redis.call('INCR', KEYS[1])
local now = redis.call('TIME')
-- 마이크로초를 6자리로 채운다. 그대로 이으면 5μs가 "…1.5"가 되어 0.5초로 읽힌다
local issuedAt = now[1] .. '.' .. string.format('%06d', tonumber(now[2]))
local value = rank .. '|' .. issuedAt
redis.call('HSET', KEYS[2], ARGV[1], value)
redis.call('XADD', KEYS[3], '*', 'userId', ARGV[1], 'rank', rank, 'issuedAt', issuedAt)
return {1, value}
