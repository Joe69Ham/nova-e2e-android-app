#!/bin/zsh
# Nova E2E: core-crypto 10.5.4 + gruppierte Migrationen für Android (wie upstream make/android.mk, release, strip)
set -e
export ANDROID_NDK_HOME=/Volumes/NovaDev/android-sdk-ndk/ndk/28.1.13356709
export PATH="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/darwin-x86_64/bin:$PATH"
export CARGO_TARGET_DIR=/Volumes/NovaDev/cc-target-1054-android
cd /Volumes/NovaDev/cc-1054-nova
git log --oneline -1
for t in aarch64-linux-android armv7-linux-androideabi; do
  cargo rustc --locked --target $t --package core-crypto-ffi --crate-type=cdylib --crate-type=staticlib --release -- -C strip=symbols
done
cargo rustc --locked --target x86_64-linux-android --package core-crypto-ffi --crate-type=cdylib --crate-type=staticlib --release -- \
  -C strip=symbols -l static=clang_rt.builtins-x86_64-android \
  -L $($ANDROID_NDK_HOME/toolchains/llvm/prebuilt/darwin-x86_64/bin/clang --print-resource-dir)/lib/linux
ls -la $CARGO_TARGET_DIR/*/release/libcore_crypto_ffi.so
