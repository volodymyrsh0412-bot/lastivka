#!/bin/sh
# Запуск сервера на цьому комп'ютері для перевірки (без Cloudflare).
cd "$(dirname "$0")"
export WRANGLER_SEND_METRICS=false
exec npx wrangler dev --port ${PORT:-8787} --ip 127.0.0.1 --var JURISDICTION: --var POW_BITS:8 --var REGISTER_PER_IP:1000 --var TEST_HOOKS:1 --var EMAIL_API_KEY:test --var EMAIL_FROM:test@example.invalid --var EMAIL_HMAC_SECRET:dev-only-secret --persist-to ${PERSIST:-/tmp/lastivka-dev}
