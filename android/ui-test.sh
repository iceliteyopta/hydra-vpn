#!/usr/bin/env bash
set -euo pipefail
input_tool=$(mktemp -d)
build_tools=$(find "$ANDROID_HOME/build-tools" -maxdepth 1 -mindepth 1 -type d | sort -V | tail -1)
platform="$ANDROID_HOME/platforms/android-35/android.jar"
mkdir "$input_tool/classes"
javac --release 8 -cp "$platform" -d "$input_tool/classes" android/tests/HydraTextInput.java android/tests/HydraRouteProbe.java
"$build_tools/d8" --min-api 26 --lib "$platform" --output "$input_tool" "$input_tool/classes/io/github/iceliteyopta/hydra/test/"*.class
keytool -genkeypair -noprompt -keystore "$input_tool/test.p12" -storepass android -keypass android -alias input -keyalg RSA -keysize 2048 -validity 2 -dname CN=HydraTest

install_probe() {
    local package=$1 label=$2 apk="$input_tool/$1.apk"
    cat > "$input_tool/AndroidManifest.xml" <<XML
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$package">
    <uses-sdk android:minSdkVersion="26" android:targetSdkVersion="35"/>
    <uses-permission android:name="android.permission.INTERNET"/>
    <application android:label="$label" android:hasCode="true" android:testOnly="true"/>
    <instrumentation android:name="io.github.iceliteyopta.hydra.test.HydraTextInput" android:targetPackage="$package"/>
    <instrumentation android:name="io.github.iceliteyopta.hydra.test.HydraRouteProbe" android:targetPackage="$package"/>
</manifest>
XML
    "$build_tools/aapt2" link -I "$platform" --manifest "$input_tool/AndroidManifest.xml" -o "$apk"
    zip -q -j "$apk" "$input_tool/classes.dex"
    "$build_tools/apksigner" sign --ks "$input_tool/test.p12" --ks-pass pass:android "$apk"
    adb install -t "$apk"
}
install_probe io.github.iceliteyopta.hydra.test "Hydra route probe"
install_probe io.github.iceliteyopta.hydra.control "Hydra route control"
install_probe io.github.iceliteyopta.hydra.neutral "Hydra route neutral"
engine=sing-box-1.14.4-linux-amd64
curl -fsSL "https://github.com/SagerNet/sing-box/releases/download/v1.14.4/$engine.tar.gz" | tar -xz
openssl req -x509 -newkey rsa:2048 -nodes -keyout test.key -out test.crt -days 1 -subj /CN=hydra-test
cat > test-server.json <<'JSON'
{"inbounds":[{"type":"hysteria2","tag":"side-fixture","listen":"127.0.0.1","listen_port":8445,"users":[{"password":"hydratest"}],"tls":{"enabled":true,"certificate_path":"test.crt","key_path":"test.key"}},{"type":"hysteria2","tag":"primary-fixture","listen":"0.0.0.0","listen_port":8443,"users":[{"password":"hydratest"}],"tls":{"enabled":true,"certificate_path":"test.crt","key_path":"test.key"}},{"type":"hysteria2","tag":"relay-fixture","listen":"127.0.0.1","listen_port":18444,"users":[{"password":"hydratest"}],"tls":{"enabled":true,"certificate_path":"test.crt","key_path":"test.key"}}],"outbounds":[{"type":"direct","tag":"direct"}],"route":{"rules":[{"ip_cidr":["10.0.2.2/32"],"port":28080,"action":"route","outbound":"direct","override_address":"127.0.0.1","override_port":28081}]}}
JSON
sudo ip addr add 192.0.2.55/32 dev lo
mkdir -p http-fixture
echo hydra-vpn-test-ok > http-fixture/index.html
python3 -m http.server 8000 --bind 192.0.2.55 --directory http-fixture > fixture.log 2>&1 &
http_pid=$!
sudo iptables -t nat -I OUTPUT -o lo -p udp --dport 8444 -j REDIRECT --to-ports 18444
"./$engine/sing-box" run -c test-server.json --disable-color > test-server.log 2>&1 &
vpn_pid=$!
trap 'kill "$vpn_pid" "$http_pid" 2>/dev/null || true' EXIT
adb shell settings put secure show_first_crash_dialog 0
adb shell settings put global mobile_data_always_on 1
adb shell svc data enable
adb shell svc wifi enable
adb shell cmd wifi connect-network AndroidWifi open
curl -fsSL --retry 3 https://github.com/iceliteyopta/hydra-vpn/releases/download/android-2503/Hydra-Mobile.apk -o previous.apk
echo '25cf3d6e1edfbb9518c17c665541c81795eacf65b328649cab4f5d86d12c9cf5  previous.apk' | sha256sum -c -
adb install -g previous.apk
adb logcat -c
if ! python3 android/ui-test.py; then
    adb shell dumpsys connectivity | grep -E '^ *NetworkAgentInfo\{|Active default network:' || true
    adb shell cmd wifi status || true
    adb logcat -b crash -d | tail -200
    adb shell dumpsys activity activities | grep -E "mResumed|topResumed" || true
    adb logcat -d -s AndroidRuntime:E DEBUG:E libc:F | tail -150
    exit 1
fi
