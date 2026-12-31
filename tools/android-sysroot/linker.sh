#!/bin/sh
# Компонувальник для Android без NDK: clang + lld + заглушки з make_stubs.py.
# Використання (через cargo): LASTIVKA_TRIPLE=aarch64-linux-android26 LASTIVKA_STUBS=<dir> linker.sh <аргументи rustc>
exec clang --target="$LASTIVKA_TRIPLE" -fuse-ld=lld -nostdlib -L"$LASTIVKA_STUBS" "$@" \
  -Wl,-z,defs -Wl,--hash-style=both -Wl,-z,max-page-size=16384 -Wl,--build-id=sha1 \
  -lunwind -lc -lm -ldl -llog
