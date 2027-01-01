#!/bin/sh
# Перевірка оновлення сервера на базі зі старими даними:
# старий сервер (lastivka-server-1, коміт OLD) створює акаунти й повідомлення,
# потім новий сервер стартує на тій самій базі й перевіряє, що нічого не стерлося.
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd)
OLD=${OLD:-dc60040} # сервер з оновлення 7; найстаріший: OLD=e7f4757
PORT=8798
DB=$(mktemp -d /tmp/lastivka-mig-db.XXXXXX)
STATE=$(mktemp /tmp/lastivka-mig-state.XXXXXX)
WT=$(mktemp -d /tmp/lastivka-old.XXXXXX)
stop() { [ -n "$PID" ] && { kill -- -$PID 2>/dev/null || true; pkill -f "$DB" 2>/dev/null || true; sleep 2; }; PID=; }
cleanup() { stop; git -C "$ROOT" worktree remove --force "$WT" 2>/dev/null || true; }
trap cleanup EXIT
git -C "$ROOT" worktree add --detach "$WT" "$OLD" >/dev/null
ln -s "$ROOT/server/node_modules" "$WT/server/node_modules"
waitup() { for i in $(seq 1 60); do curl -s "http://127.0.0.1:$PORT/v1/config" >/dev/null && return 0; sleep 1; done; echo "сервер не запустився"; exit 1; }
run() { (cd "$ROOT/android" && gradle :core:test --tests ua.lastivka.core.MigrationTest -Dlastivka.server=http://127.0.0.1:$PORT -Dlastivka.migration.phase=$1 -Dlastivka.migration.state=$STATE --rerun-tasks -q); }

echo "Крок 1: старий сервер ($OLD) створює дані"
PORT=$PORT PERSIST=$DB setsid "$WT/server/dev.sh" > /tmp/lastivka-mig-old.log 2>&1 & PID=$!
waitup; run 1; stop
if curl -s "http://127.0.0.1:$PORT/v1/config" >/dev/null; then echo "старий сервер не зупинився"; exit 1; fi

echo "Крок 2: новий сервер на тій самій базі"
PORT=$PORT PERSIST=$DB setsid "$ROOT/server/dev.sh" > /tmp/lastivka-mig-new.log 2>&1 & PID=$!
waitup
curl -s "http://127.0.0.1:$PORT/v1/config" | grep -q '"version":2' || { echo "запущено не новий сервер"; exit 1; }
run 2
echo "Оновлення сервера не стерло даних: перевірено."
