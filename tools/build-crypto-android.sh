#!/bin/sh
# Збирає libl lastivka_crypto.so для трьох видів процесорів Android.
# Якщо є Android NDK (змінна ANDROID_NDK_HOME), бере його.
# Якщо немає, бере clang+lld і заглушки з tools/android-sysroot.
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd)
OUT=$(mkdir -p "${1:-$ROOT/android/app/jniLibs}" && cd "${1:-$ROOT/android/app/jniLibs}" && pwd)
API=26
cd "$ROOT/crypto"
for pair in arm64:aarch64-linux-android:arm64-v8a:aarch64-linux-android arm:armv7-linux-androideabi:armeabi-v7a:armv7a-linux-androideabi x86_64:x86_64-linux-android:x86_64:x86_64-linux-android; do
  arch=$(echo $pair | cut -d: -f1); rt=$(echo $pair | cut -d: -f2); abi=$(echo $pair | cut -d: -f3); ct=$(echo $pair | cut -d: -f4)
  var=CARGO_TARGET_$(echo $rt | tr 'a-z-' 'A-Z_')_LINKER
  if [ -n "$ANDROID_NDK_HOME" ]; then
    eval "export $var=\$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/${ct}${API}-clang"
  else
    STUBS="$ROOT/crypto/target/stubs/$arch"
    python3 "$ROOT/tools/android-sysroot/make_stubs.py" $arch $API "$STUBS"
    export LASTIVKA_TRIPLE=${ct}${API} LASTIVKA_STUBS="$STUBS"
    eval "export $var=$ROOT/tools/android-sysroot/linker.sh"
  fi
  cargo build --release --lib --target $rt
  mkdir -p "$OUT/$abi"
  cp target/$rt/release/liblastivka_crypto.so "$OUT/$abi/"
done
echo "Готово: $OUT"
