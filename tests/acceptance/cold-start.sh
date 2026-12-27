#!/bin/sh
# Run inside an empty, disposable Linux Docker host from the project root.
set -eu
docker compose version
docker system df
test "$(docker system df --format '{{.TotalCount}}' | sort -u)" = 0 || exit 2
uptime_s() { cut -d' ' -f1 /proc/uptime; }
start=$(uptime_s)
docker compose up -d >/tmp/taskflow-build.log 2>&1 || {
    tail -30 /tmp/taskflow-build.log
    exit 1
}
up=$(uptime_s)
for i in $(seq 1 300); do
    if wget -T 2 -qO- http://127.0.0.1:8000/health 2>/dev/null | grep -q '"status":"ok"'; then
        end=$(uptime_s)
        echo "Health probe attempts: $i"
        wget -T 3 -qO- http://127.0.0.1:8000/health/ready
        echo
        awk -v t="$start" -v u="$up" -v e="$end" 'BEGIN {
            printf "Compose %.2f s, HTTP %.2f s\n", u-t, e-t
            exit (e-t > 60)
        }'
        exit 0
    fi
    sleep .2
done
docker compose ps -a
exit 1
