#!/usr/bin/env bash
set -euo pipefail
root=$(pwd)
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.0.13004108"
export PATH="$PATH:$(go env GOPATH)/bin"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android24-clang"
git -C mobile apply "$root/android/hydra.patch"
cp -R android/overlay/. mobile/app/src/main/
export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/x86_64-linux-android24-clang"
printf '%s' "$HYDRA_ANDROID_KEYSTORE" | base64 -d > "$RUNNER_TEMP/hydra.p12"
alias_name=$(LC_ALL=C keytool -list -v -storetype PKCS12 -keystore "$RUNNER_TEMP/hydra.p12" -storepass:env HYDRA_ANDROID_PASSWORD | sed -n 's/^Alias name: //p' | head -1)
test -n "$alias_name"
keytool -importkeystore -noprompt -srckeystore "$RUNNER_TEMP/hydra.p12" -srcstoretype PKCS12 -srcstorepass:env HYDRA_ANDROID_PASSWORD -srcalias "$alias_name" -destkeystore "$RUNNER_TEMP/hydra-release.jks" -deststoretype JKS -destalias hydra -deststorepass:env HYDRA_ANDROID_PASSWORD -destkeypass:env HYDRA_ANDROID_PASSWORD
install -m600 "$RUNNER_TEMP/hydra-release.jks" mobile/app/release.keystore
export LOCAL_PROPERTIES=$(printf 'KEYSTORE_PASS=%s\nALIAS_NAME=hydra\nALIAS_PASS=%s\n' "$HYDRA_ANDROID_PASSWORD" "$HYDRA_ANDROID_PASSWORD" | base64 -w0)
rustup target add aarch64-linux-android x86_64-linux-android
cargo build --manifest-path rust/Cargo.toml --locked --release --target x86_64-linux-android --lib
install -Dm755 rust/target/x86_64-linux-android/release/libhydra_routing.so mobile/app/src/main/jniLibs/x86_64/libhydra_import.so
cargo build --manifest-path rust/Cargo.toml --locked --release --target aarch64-linux-android --lib
install -Dm755 rust/target/aarch64-linux-android/release/libhydra_routing.so mobile/app/src/main/jniLibs/arm64-v8a/libhydra_import.so
(
    cd engine
    git apply "$root/android/engine-handoff.patch"
    git apply "$root/android/engine-recovery.patch"
    # Work on the exact dependency verified against the engine's go.sum.
    module=github.com/sagernet/sing-quic
    source_dir=$(go mod download -json "$module" | python3 -c 'import json, sys; print(json.load(sys.stdin)["Dir"])')
    patched_dir=$(mktemp -d "$RUNNER_TEMP/hydra-quic.XXXXXX")
    cp -R "$source_dir/." "$patched_dir/"
    chmod -R u+w "$patched_dir"
    git -C "$patched_dir" apply "$root/android/sing-quic-handoff.patch"
    go mod edit "-replace=$module=$patched_dir"
    go test ./route ./protocol/hysteria2 -run '^TestMobileHandoff'
    go test -ldflags=-checklinkname=0 ./experimental/libbox -run '^TestHydraRecovery'
    go test "$module/hysteria2" -run 'Handoff'
    make lib_install
    go run ./cmd/internal/build_libbox -target android -platform android/arm64,android/amd64
)
install -Dm644 engine/libbox.aar mobile/app/libs/libbox.aar
source android/version.properties
sed -i "s/^VERSION_CODE=.*/VERSION_CODE=$VERSION_CODE/; s/^VERSION_NAME=.*/VERSION_NAME=$VERSION_NAME/" mobile/version.properties
(cd mobile && ./gradlew :app:assembleOtherRelease)

apk=$(find mobile/app/build/outputs/apk/other/release -name '*universal*.apk' -print -quit)
aapt=$(find "$ANDROID_HOME/build-tools" -name aapt -type f | sort -V | tail -1)
"$(dirname "$aapt")/apksigner" verify --verbose --print-certs "$apk"
"$aapt" dump badging "$apk" > labels.txt
"$aapt" dump resources "$apk" > "$RUNNER_TEMP/hydra-apk-resources.txt"
if grep -Eq ':string/sponsor([[:space:]:=]|$)' "$RUNNER_TEMP/hydra-apk-resources.txt"; then
    echo "The old Sponsor setting is still packaged" >&2
    exit 1
fi
python3 - "$apk" <<'PY'
import re
import sys
from pathlib import Path
from zipfile import ZipFile

with ZipFile(sys.argv[1]) as apk:
    files = set(apk.namelist())
    for name in ("catalog-v1.json", "catalog-public-key.der", "apps.txt", "vpn-v1.json"):
        asset = "assets/hydra-routing/" + name
        if apk.read(asset) != (Path("android/overlay") / asset).read_bytes():
            raise SystemExit(f"APK {name} differs from the release source")
    dex = [name for name in files if re.fullmatch(r"classes(?:[0-9]+)?\.dex", name)]
    if not dex or any(b"sekai.icu/sponsors" in apk.read(name) for name in dex):
        raise SystemExit("APK contains the old Sponsor URL or is missing DEX code")
    abis = {name.split("/")[1] for name in files if name.startswith("lib/") and name.endswith(".so")}
    if abis != {"arm64-v8a", "x86_64"}:
        raise SystemExit(f"Unexpected APK architectures: {sorted(abis)}")
    for abi in abis:
        if b'hydra_russian_service' in apk.read(f"lib/{abi}/libbox.so"):
            raise SystemExit(f"Legacy domain classifier still present for {abi}")
        for library in ("libbox.so", "libhydra_import.so"):
            if f"lib/{abi}/{library}" not in files:
                raise SystemExit(f"Missing {library} for {abi}")
PY
grep -Fq "package: name='io.github.iceliteyopta.hydra.vpn' versionCode='$VERSION_CODE' versionName='$VERSION_NAME'" labels.txt
grep -q "^application-label:'Hydra'$" labels.txt
if grep '^application-label-' labels.txt | grep -v ":'Hydra'$"; then
    echo "Unexpected localized launcher label" >&2
    exit 1
fi
