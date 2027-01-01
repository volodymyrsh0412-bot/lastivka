#!/bin/sh
# Усі перевірки: переклади, шифрування (Rust), сервер (типи), ядро програми проти сервера на цьому комп'ютері.
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd)
python3 "$ROOT/tools/check_strings.py"
cd "$ROOT/crypto" && cargo test --release --quiet && cargo build --release --lib --quiet
cd "$ROOT/server" && npx tsc -p .
rm -rf /tmp/lastivka-test-db
PORT=8799 PERSIST=/tmp/lastivka-test-db "$ROOT/server/dev.sh" > /tmp/lastivka-test-server.log 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null || true; pkill -f "port 8799" 2>/dev/null || true' EXIT
for i in $(seq 1 60); do curl -s --noproxy 127.0.0.1 http://127.0.0.1:8799/v1/config >/dev/null && break; sleep 1; done
cd "$ROOT/android" && gradle :core:test -Dlastivka.server=http://127.0.0.1:8799 --console=plain
