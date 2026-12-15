#!/usr/bin/env bash
set -euo pipefail
input_tool=$(mktemp -d)
build_tools=$(find "$ANDROID_HOME/build-tools" -maxdepth 1 -mindepth 1 -type d | sort -V | tail -1)
platform="$ANDROID_HOME/platforms/android-35/android.jar"
mkdir "$input_tool/classes"
javac --release 8 -cp "$platform" -d "$input_tool/classes" android/tests/HydraTextInput.java android/tests/HydraRouteProbe.java
"$build_tools/d8" --min-api 26 --lib "$platform" --output "$input_tool" "$input_tool/classes/io/github/iceliteyopta/hydra/test/"*.class
keytool -genkeypair -noprompt -keystore "$input_tool/test.p12" -storepass android -keypass android -alias input -keyalg RSA -keysize 2048 -validity 2 -dname CN=HydraTest

export HYDRA_REPLACEMENT_PROBE="$input_tool/replacement.apk"
install_probe() {
    local package=$1 label=$2 apk="$input_tool/$1.apk"
    local links=""
    if [[ "$package" == io.github.iceliteyopta.hydra.neutral ]]; then
        links='<intent-filter android:autoVerify="true">
                <action android:name="android.intent.action.VIEW"/>
                <category android:name="android.intent.category.DEFAULT"/>
                <category android:name="android.intent.category.BROWSABLE"/>
                <data android:scheme="https"/>
                <data android:host="one.hydra-dal.example.com"/>
                <data android:host="two.hydra-dal.example.com"/>
                <data android:host="new.hydra-dal.example.com"/>
                <data android:host="user.hydra-dal.example.com"/>
                <data android:host="scan.hydra-fixture.example.ru"/>
                <data android:host="hydra-dal-ci.github.io"/>
            </intent-filter>'
    fi
    cat > "$input_tool/AndroidManifest.xml" <<XML
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$package">
    <uses-sdk android:minSdkVersion="26" android:targetSdkVersion="35"/>
    <uses-permission android:name="android.permission.INTERNET"/>
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE"/>
    <application android:label="$label" android:hasCode="true" android:testOnly="true">
        <activity android:name="android.app.Activity" android:exported="true">$links</activity>
    </application>
    <instrumentation android:name="io.github.iceliteyopta.hydra.test.HydraTextInput" android:targetPackage="$package"/>
    <instrumentation android:name="io.github.iceliteyopta.hydra.test.HydraRouteProbe" android:targetPackage="$package"/>
</manifest>
XML
    "$build_tools/aapt2" link -I "$platform" --manifest "$input_tool/AndroidManifest.xml" -o "$apk"
    zip -q -j "$apk" "$input_tool/classes.dex"
    if [[ -n "$links" ]]; then
        keytool -genkeypair -noprompt -keystore "$input_tool/replacement.p12" -storepass android -keypass android -alias replacement -keyalg RSA -keysize 2048 -validity 2 -dname CN=HydraReplacement
        "$build_tools/apksigner" sign --ks "$input_tool/replacement.p12" --ks-pass pass:android --out "$HYDRA_REPLACEMENT_PROBE" "$apk"
    fi
    "$build_tools/apksigner" sign --ks "$input_tool/test.p12" --ks-pass pass:android "$apk"
    adb install -t "$apk"
}
install_probe io.github.iceliteyopta.hydra.test "Hydra route probe"
install_probe io.github.iceliteyopta.hydra.control "Hydra route control"
install_probe io.github.iceliteyopta.hydra.neutral "Hydra route neutral"
install_probe io.github.iceliteyopta.hydra.neighbor "Hydra route neighbor"
# Test-only UID in a fresh emulator. Exercise a preset package and a similar, unrelated ID.
install_probe ru.rzd.pass "Hydra preset fixture"
install_probe ru.rzd.pass.control "Hydra preset control"
install_probe io.github.iceliteyopta.hydra.mock.youtube "YouTube тест"
install_probe io.github.iceliteyopta.hydra.mock.chatgpt "ChatGPT тест"
install_probe io.github.iceliteyopta.hydra.mock.telegram "Telegram тест"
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
curl -fsSL --retry 3 https://github.com/iceliteyopta/hydra-vpn/releases/download/android-2509/Hydra-Mobile.apk -o previous.apk
echo '4c68aa1c49d567a5999d0754215fce6fc0d94a1413dc12c0c2d04dcd33ab960d  previous.apk' | sha256sum -c -
adb install -g previous.apk
adb logcat -c
if ! python3 android/ui-test.py; then
    adb exec-out screencap -p > hydra-android-failure.png || true
    adb shell pm get-app-links --user 0 io.github.iceliteyopta.hydra.neutral || true
    adb logcat -d -s HydraCatalog:W | tail -40 || true
    adb shell dumpsys connectivity | grep -E '^ *NetworkAgentInfo\{|Active default network:' || true
    adb shell cmd wifi status || true
    adb logcat -b crash -d | tail -200
    adb shell dumpsys activity activities | grep -E "mResumed|topResumed" || true
    adb logcat -d -s AndroidRuntime:E DEBUG:E libc:F | tail -150
    exit 1
fi
