#!/usr/bin/env bash
# 발급 정합성 검증: Redis와 MySQL이 같은 결과를 갖고 있는지 확인한다.
# 사용법: ./loadtest/verify.sh [eventId=day1] [재고=900]
set -euo pipefail
cd "$(dirname "$0")"

EVENT="${1:-day1}"
STOCK="${2:-900}"
redis() { docker compose exec -T redis redis-cli -a loadtest-redis --no-auth-warning "$@"; }
sql() { docker compose exec -T mysql mysql -uticketing -ploadtest-db ticketing -N -e "$1" 2>/dev/null; }

COUNT=$(redis GET "ticket:{$EVENT}:count")
ISSUED=$(redis HLEN "ticket:{$EVENT}:issued")
LOG=$(redis XLEN "ticket:{$EVENT}:log")
PENDING=$(redis XPENDING "ticket:{$EVENT}:log" archiver | head -1)
DB=$(sql "SELECT COUNT(*), COUNT(DISTINCT user_id), COUNT(DISTINCT ticket_rank), MIN(ticket_rank), MAX(ticket_rank) FROM ticket_issue WHERE event_id = '$EVENT'")
read -r DB_ROWS DB_USERS DB_RANKS DB_MIN DB_MAX <<<"$DB"

# Redis 명단의 순번이 1..N으로 빈 번호와 중복 없이 채워졌는지
RANKS_OK=$(redis HVALS "ticket:{$EVENT}:issued" | python3 -c '
import sys
ranks = sorted(int(line.split("|")[0]) for line in sys.stdin if line.strip())
print("yes" if ranks == list(range(1, len(ranks) + 1)) else "no")')

echo "Redis  발급 수 $COUNT · 명단 $ISSUED · 장부 $LOG · archiver 미처리 $PENDING · 순번 1..N 연속 $RANKS_OK"
echo "MySQL  행 $DB_ROWS · 사용자 $DB_USERS · 순번 $DB_RANKS (min $DB_MIN, max $DB_MAX)"

FAIL=0
[[ "$COUNT" -le "$STOCK" ]] || { echo "실패: 재고 초과 ($COUNT > $STOCK)"; FAIL=1; }
[[ "$COUNT" == "$ISSUED" && "$ISSUED" == "$LOG" ]] || { echo "실패: Redis 발급 수·명단·장부 불일치"; FAIL=1; }
[[ "$RANKS_OK" == "yes" ]] || { echo "실패: 순번에 빈 번호나 중복"; FAIL=1; }
[[ "$DB_ROWS" == "$COUNT" && "$DB_USERS" == "$COUNT" && "$DB_RANKS" == "$COUNT" ]] || { echo "실패: MySQL과 Redis 건수 불일치"; FAIL=1; }
[[ "$PENDING" == "0" ]] || { echo "실패: archiver 미처리 메시지 $PENDING"; FAIL=1; }

if [[ $FAIL == 0 ]]; then echo "정합성 검증 통과"; else exit 1; fi
