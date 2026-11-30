#!/usr/bin/env bash
# 로컬 부하 테스트 실행
# 사용법: ./loadtest/run.sh <burst1000|burst3000|semester1> [재고=900]
#
# 순서: 빌드 → 컨테이너 기동 → 데이터·통계 초기화 → 워밍업 → 대기 → 측정 → 지표 수집 → 정합성 검증
# 결과: loadtest/results/<시각>-<시나리오>/
set -euo pipefail
cd "$(dirname "$0")"

SCENARIO="${1:-burst1000}"
STOCK="${2:-900}"
OUT="results/$(date +%Y%m%d-%H%M%S)-$SCENARIO"
mkdir -p "$OUT"

redis() { docker compose exec -T redis redis-cli -a loadtest-redis --no-auth-warning "$@"; }
sql() { docker compose exec -T mysql mysql -uticketing -ploadtest-db ticketing -N -e "$1" 2>/dev/null; }
k6() { docker compose run --rm -T "$@"; }

echo "[1/8] jar 빌드"
(cd .. && ./gradlew -q :api:bootJar :archiver:bootJar)

echo "[2/8] 컨테이너 기동"
docker compose up -d --build --wait redis mysql >/dev/null
docker compose up -d --build api1 api2 nginx archiver >/dev/null

echo "[3/8] 데이터와 통계 초기화, 앱 재시작 (JVM 지표를 비우기 위해)"
redis FLUSHALL >/dev/null
sql "TRUNCATE TABLE ticket_issue" || true
docker compose restart api1 api2 archiver >/dev/null
for port in 8081 8082; do until curl -sf "localhost:$port/actuator/health" >/dev/null; do sleep 1; done; done
docker compose restart nginx >/dev/null

# 지금부터 3시간 동안 열린 이벤트 (Asia/Seoul)
WINDOW=$(python3 -c '
from datetime import datetime, timedelta, timezone
now = datetime.now(timezone(timedelta(hours=9))).replace(microsecond=0, tzinfo=None)
print(f"{(now - timedelta(hours=1)).isoformat()}|{(now + timedelta(hours=3)).isoformat()}")')
redis HSET "ticket:{day1}:config" name "1일차" total "$STOCK" window:UNDERGRADUATE "$WINDOW" window:GRADUATE "$WINDOW" >/dev/null
redis HSET "ticket:{warmup}:config" name warmup total 1000000 window:UNDERGRADUATE "$WINDOW" >/dev/null

echo "[4/8] 워밍업 (warmup 이벤트, 3,000건)"
k6 -e SCENARIO=warmup -e EVENT_ID=warmup -e USER_OFFSET=10000000 k6 run -q /scripts/issue.js >/dev/null

# Micrometer 백분위수는 최근 2분 창으로 계산된다. 워밍업 기록이 창에서 빠지도록 기다린다
echo "[5/8] 130초 대기 (워밍업 기록이 서버 백분위수에서 빠지도록)"
sleep 130
redis CONFIG RESETSTAT >/dev/null
redis SLOWLOG RESET >/dev/null
redis LATENCY RESET >/dev/null

echo "[6/8] 측정: $SCENARIO (재고 $STOCK)"
# 컨테이너가 쓴 CPU 시간(cgroup usage_usec)을 측정 전후로 읽어 "버스트 동안 평균 몇 코어를 썼는지" 계산한다
# (docker stats는 한 번에 1초 넘게 걸려 1초 미만의 버스트를 놓친다)
cpu_usec() { docker compose exec -T "$1" sh -c "grep usage_usec /sys/fs/cgroup/cpu.stat | cut -d' ' -f2"; }
CONTAINERS="api1 api2 nginx redis archiver mysql"
for c in $CONTAINERS; do echo "$c $(cpu_usec "$c")"; done >"$OUT/cpu-before.txt"
k6 -e SCENARIO="$SCENARIO" -e EVENT_ID=day1 -e RESULT_FILE="/scripts/$OUT/k6.json" k6 run -q /scripts/issue.js | tee "$OUT/k6.txt"
DURATION_MS=$(python3 -c "import json; print(json.load(open('$OUT/k6.json'))['durationMs'])")
for c in $CONTAINERS; do
  python3 -c "
used = ($(cpu_usec "$c") - $(awk -v c="$c" '$1 == c {print $2}' "$OUT/cpu-before.txt")) / 1000
print(f'  CPU {\"$c\":9s} {used:8.0f}ms 사용 / 테스트 {$DURATION_MS:.0f}ms = 평균 {used / $DURATION_MS:.2f}코어')"
done | tee "$OUT/cpu.txt"

echo "[7/8] 서버·Redis 지표 수집"
python3 - "$OUT/server.json" <<'PY'
import json, sys, urllib.parse, urllib.request
def get(port, name, tags, statistic=None, scale=1000):
    q = "&".join("tag=" + urllib.parse.quote(f"{k}:{v}", safe=":") for k, v in tags.items())
    try:
        with urllib.request.urlopen(f"http://localhost:{port}/actuator/metrics/{name}?{q}") as r:
            ms = json.load(r)["measurements"]
            m = next(x for x in ms if statistic is None or x["statistic"] == statistic)
            return m["value"] * scale  # 기본: 초 → ms
    except Exception:
        return None
out = {}
uri = {"uri": "/api/tickets/events/{eventId}"}
for name, port in (("api1", 8081), ("api2", 8082)):
    o = out[name] = {}
    o["requests"] = sum(filter(None, (get(port, "http.server.requests", {**uri, "status": s}, "COUNT", 1) for s in ("200", "410", "429", "500", "503"))))
    for status in ("200", "410"):
        o[f"http.server.requests:{status}"] = {p: get(port, "http.server.requests.percentile", {**uri, "status": status, "phi": p}) for p in ("0.5", "0.95", "0.99")}
    for step in ("rate_limit", "event", "lua"):
        o[f"ticket.issue.step:{step}"] = {p: get(port, "ticket.issue.step.percentile", {"step": step, "phi": p}) for p in ("0.5", "0.95", "0.99")}
    o["gc.pause"] = {"count": get(port, "jvm.gc.pause", {}, "COUNT", 1), "totalMs": get(port, "jvm.gc.pause", {}, "TOTAL_TIME"), "maxMs": get(port, "jvm.gc.pause", {}, "MAX")}
    o["heap"] = {"usedMB": get(port, "jvm.memory.used", {"area": "heap"}, None, 1 / 1048576), "maxMB": get(port, "jvm.memory.max", {"area": "heap"}, None, 1 / 1048576)}
json.dump(out, open(sys.argv[1], "w"), indent=2)
fmt = lambda x: "-" if x is None else f"{x:.2f}"
for name, o in out.items():
    print(f"  [{name}] 요청 {o['requests']:.0f}건 · GC {fmt(o['gc.pause']['count'])}회 (합 {fmt(o['gc.pause']['totalMs'])}ms, 최대 {fmt(o['gc.pause']['maxMs'])}ms) · 힙 {fmt(o['heap']['usedMB'])} / {fmt(o['heap']['maxMB'])}MB")
    for k, v in o.items():
        if isinstance(v, dict) and "0.5" in v:
            print(f"    {k:32s} " + " · ".join(f"p{float(p)*100:g} {fmt(x)}ms" for p, x in v.items()))
PY
redis INFO commandstats >"$OUT/redis-commandstats.txt"
redis INFO persistence >"$OUT/redis-persistence.txt"
redis SLOWLOG LEN >"$OUT/redis-slowlog-len.txt"
redis SLOWLOG GET 20 >"$OUT/redis-slowlog.txt"
redis LATENCY LATEST >"$OUT/redis-latency.txt"
grep -E "cmdstat_(evalsha|eval|xreadgroup|xack)" "$OUT/redis-commandstats.txt" | sed 's/^/  /'

# 컨테이너별 최대 메모리 (cgroup memory.peak, 컨테이너 시작 후 최댓값: 워밍업 포함)와 OOM 종료 여부
for c in $CONTAINERS; do
  peak=$(docker compose exec -T "$c" sh -c "cat /sys/fs/cgroup/memory.peak 2>/dev/null || echo 0")
  limit=$(docker compose exec -T "$c" sh -c "cat /sys/fs/cgroup/memory.max")
  oom=$(docker inspect -f '{{.State.OOMKilled}} 재시작 {{.RestartCount}}' "$(docker compose ps -q "$c")")
  python3 -c "
peak, limit = $peak, '$limit'
lim = 'max' if limit == 'max' else f'{int(limit) / 1048576:.0f}MB'
print(f'  메모리 {\"$c\":9s} 최대 {peak / 1048576:6.0f}MB / 제한 {lim:>6s} · OOM {\"$oom\"}')"
done | tee "$OUT/memory.txt"

echo "[8/8] archiver 저장 대기 후 정합성 검증"
for _ in $(seq 1 60); do
  [[ "$(sql "SELECT COUNT(*) FROM ticket_issue WHERE event_id='day1'")" == "$(redis HLEN 'ticket:{day1}:issued')" ]] && break
  sleep 1
done
./verify.sh day1 "$STOCK" | tee "$OUT/verify.txt"
echo "결과: loadtest/$OUT"
