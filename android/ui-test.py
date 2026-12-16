#!/usr/bin/env python3
"""Exercise the signed universal APK through its Android UI and VPN service."""
import base64
import json
import os
import re
import secrets
import select
import socket
import socketserver
import subprocess
import threading
import time
import xml.etree.ElementTree as ET
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

PACKAGE = "io.github.iceliteyopta.hydra.vpn"
PROBE = "io.github.iceliteyopta.hydra.test"
CONTROL = "io.github.iceliteyopta.hydra.control"
NEUTRAL = "io.github.iceliteyopta.hydra.neutral"
NEIGHBOR = "io.github.iceliteyopta.hydra.neighbor"


def adb(*args):
    return subprocess.check_output(["adb", *args], text=True, errors="replace")


def nodes():
    adb("shell", "uiautomator dump /data/local/tmp/hydra-ui.xml")
    return list(ET.fromstring(adb("shell", "cat /data/local/tmp/hydra-ui.xml")).iter("node"))


def wait_for(match, timeout=80):
    until = time.monotonic() + timeout
    visible = []
    while time.monotonic() < until:
        try:
            visible = nodes()
            # The stock launcher sometimes hangs during AVD boot. Close its
            # ANR without starting another activity over Android's VPN consent.
            if any("Pixel Launcher isn't responding" in n.get("text", "") for n in visible):
                choice = next((n for n in visible if n.get("resource-id") == "android:id/aerr_close"
                               or n.get("text") == "Close app"), None)
                if choice is None:
                    choice = next((n for n in visible if n.get("text") == "Wait"), None)
                if choice is not None:
                    tap(choice.attrib)
                    continue
            for node in visible:
                if match(node.attrib):
                    return node.attrib
        except (ET.ParseError, subprocess.CalledProcessError):
            pass
        time.sleep(1)
    labels = [n.get("text") for n in visible if n.get("text")]
    raise RuntimeError(f"Control missing. Visible labels: {labels}")


def tap(node):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node["bounds"]))
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))


def named(node, name):
    return name in node.get("text", "").splitlines() or name in node.get("content-desc", "").splitlines()


def label(name):
    return wait_for(lambda n: named(n, name) and n.get("package") == PACKAGE)


def scroll_to(text, *, within_row=False):
    def matches(node):
        if node.get("package") != PACKAGE:
            return False
        if within_row:
            return text in node.get("text", "") or text in node.get("content-desc", "")
        return named(node, text)

    for downward in (True, False):
        previous = None
        for _ in range(12):
            visible = [n for n in nodes() if n.get("package") == PACKAGE]
            node = next((n for n in visible if matches(n)), None)
            if node is not None:
                return node.attrib
            area = next((n for n in visible if n.get("scrollable") == "true"), None)
            view = [(n.get("text"), n.get("bounds")) for n in visible if n.get("text")]
            if area is None or view == previous:
                break
            previous = view
            x1, y1, x2, y2 = map(int, re.findall(r"\d+", area.get("bounds")))
            x = (x1 + x2) // 2
            margin = max(20, (y2 - y1) // 6)
            top, bottom = y1 + margin, y2 - margin
            start, end = (bottom, top) if downward else (top, bottom)
            adb("shell", "input", "swipe", str(x), str(start), str(x), str(end), "380")
    return wait_for(matches)

def check_diagnostics_and_tile():
    tap(label("Others"))
    tap(label("Connection diagnostics"))
    label("Copy report")
    tap(label("Copy report"))
    tap(label("Close"))
    label("Connected")
    # The system, rather than the app, owns tile installation and the user's confirmation.
    tap(label("Others"))
    tap(label("Add Quick Settings tile"))
    confirm = wait_for(lambda n: n.get("package") == "com.android.systemui" and
                       n.get("text", "").strip().lower() in {"add", "add tile"})
    tap(confirm)
    component = PACKAGE + "/io.nekohasekai.sfa.bg.TileService"
    deadline = time.monotonic() + 15
    while component not in adb("shell", "settings", "get", "secure", "sysui_qs_tiles"):
        if time.monotonic() >= deadline:
            raise RuntimeError("SystemUI did not pin the Hydra tile")
        time.sleep(.5)
    print("Verified local diagnostics and user-confirmed Android tile placement", flush=True)



def check_settings_footer():
    scroll_to("Source Code")
    previous = None
    for _ in range(5):
        visible = [n for n in nodes() if n.get("package") == PACKAGE]
        labels = [(n.get("text"), n.get("bounds")) for n in visible if n.get("text")]
        assert all(text != "Sponsor" for text, _ in labels), "Sponsor still appears in Settings"
        area = next((n for n in visible if n.get("scrollable") == "true"), None)
        if area is None or labels == previous:
            assert any(text == "Source Code" for text, _ in labels), "Unexpected end of Settings"
            return
        previous = labels
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", area.get("bounds")))
        x = str((x1 + x2) // 2)
        margin = max(20, (y2 - y1) // 6)
        adb("shell", "input", "swipe", x, str(y2 - margin), x, str(y1 + margin), "380")
    raise RuntimeError("Could not reach the end of Settings")


def set_field(value):
    wait_for(lambda n: n.get("class") == "android.widget.EditText" and n.get("package") == PACKAGE)
    encoded = base64.urlsafe_b64encode(value.encode()).decode()
    result = adb("shell", "am", "instrument", "-w", "-r", "-e", "value", encoded,
                 "io.github.iceliteyopta.hydra.test/.HydraTextInput")
    if "INSTRUMENTATION_CODE: -1" not in result:
        raise RuntimeError(f"Android UI text action failed: {result}")


def import_link(uri):
    tap(label("Add Profile"))
    set_field(uri)
    tap(label("Save profile"))


def expect_path(tag, timeout=115):
    log = Path("test-server.log")
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        position = log.stat().st_size
        reply = adb("shell", "(printf 'GET / HTTP/1.0\\r\\n\\r\\n'; sleep 1) | toybox timeout 7 toybox nc -w 4 192.0.2.55 8000 || true")
        with log.open("rb") as stream:
            stream.seek(position)
            delivered = any(("[" + tag + "]" in line and "connection to 192.0.2.55:8000" in line)
                            for line in stream.read().decode(errors="replace").splitlines())
        if delivered and "hydra-vpn-test-ok" in reply:
            print("Private HTTP response through " + tag, flush=True)
            return
        time.sleep(2)
    raise RuntimeError("No data delivery through " + tag)


@contextmanager
def route_markers():
    class Marker(BaseHTTPRequestHandler):
        def do_GET(self):
            route = "direct" if self.server.server_port == 28080 else "vpn"
            body = f"{route}:{self.path[1:]}\n".encode()
            self.send_response(200)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

    # Both packages request 10.0.2.2:28080. Only the server behind Hysteria2
    # rewrites this one destination to the second port.
    with ThreadingHTTPServer(("127.0.0.1", 28080), Marker) as direct, ThreadingHTTPServer(("127.0.0.1", 28081), Marker) as tunneled:
        for server in (direct, tunneled):
            threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            yield
        finally:
            direct.shutdown()
            tunneled.shutdown()


def expect_app_route(package, expected, host="unrelated-hydra-fixture.invalid", network=None):
    nonce = secrets.token_hex(8)
    log = Path("test-server.log")
    offset = log.stat().st_size
    answer = adb("shell", "am", "instrument", "-w", "-r", "-e", "nonce", nonce, "-e", "host", host,
                 "-e", "observeNetwork", str(network is not None).lower(),
                 package + "/" + PROBE + ".HydraRouteProbe")
    uid = re.search(r"^INSTRUMENTATION_RESULT: uid=(\d+)", answer, flags=re.MULTILINE)
    ok = ("INSTRUMENTATION_CODE: -1" in answer and uid
          and f"INSTRUMENTATION_RESULT: route={expected}:{nonce}" in answer)
    if not ok:
        raise RuntimeError(f"{package} did not receive the {expected} response for {host}: {answer}")
    transport = re.search(r"^INSTRUMENTATION_RESULT: transport=(\w+)", answer, flags=re.MULTILINE)
    if network is not None:
        allowed = {"wifi", "cellular"} if network == "physical" else {network}
        assert transport and transport[1] in allowed, f"Unexpected Android default network for {package}: {answer}"
    with log.open("rb") as stream:
        stream.seek(offset)
        used_tunnel = any("[primary-fixture]" in line and "connection to 10.0.2.2:28080" in line
                          for line in stream.read().decode(errors="replace").splitlines())
    assert used_tunnel == (expected == "vpn"), f"Hysteria2 server disagrees with marker for {package}"
    print(f"Application {package} (uid {uid[1]}) received the {expected} reply for {host}", flush=True)
    if network is not None:
        print(f"Android default network for {package} (uid {uid[1]}): {transport[1]}", flush=True)
    return int(uid[1])


def set_routing_mode(current, target, choices=(), saved_count=None):
    tap(label("Settings"))
    scroll_to(current)
    tap(scroll_to("Routing"))
    tap(scroll_to(target))
    if saved_count is not None:
        scroll_to(saved_count)
    if choices:
        tap(scroll_to("App rules"))
        for app, override in choices:
            # Keep the query distinct from the label that the test taps.
            set_field(app.removeprefix("Hydra "))
            tap(scroll_to(app, within_row=True))
            if override:
                tap(label(override))
        tap(label("Done"))
    tap(label("Save"))
    label(target)
    tap(label("Dashboard"))


def check_package_routes(probes):
    tap(label("Connect"))
    label("Connected")
    uids = {}
    for package, *arguments in probes:
        uids[package] = expect_app_route(package, *arguments)
    assert len(set(uids.values())) == len(uids), "Package probes unexpectedly share an Android UID"
    tap(label("Disconnect"))
    label("Disconnected")


def configure_verified_app(choice):
    tap(label("Settings"))
    tap(scroll_to("Routing"))
    tap(scroll_to("Verified app domains"))
    set_field("route neutral")
    tap(scroll_to(NEUTRAL, within_row=True))
    tap(scroll_to(choice))
    tap(label("Save"))
    tap(label("Close"))
    tap(label("Save"))
    tap(label("Dashboard"))


def verify_app_hosts(*hosts):
    # Test fixture only. Inject the same system state exposed after a
    # successful Digital Asset Links verification, without depending on DNS.
    adb("shell", "pm", "set-app-links", "--package", NEUTRAL, "1", *hosts)
    state = adb("shell", "pm", "get-app-links", NEUTRAL)
    for host in hosts:
        assert re.search(rf"^\s*{re.escape(host)}: verified\s*$", state, flags=re.MULTILINE), state


def check_verified_apps():
    one, two, new, user = (name + ".hydra-dal.example.com" for name in ("one", "two", "new", "user"))
    shared = "hydra-dal-ci.github.io"
    verify_app_hosts(one, two, shared)
    adb("shell", "pm", "set-app-links-user-selection", "--user", "0", "--package", NEUTRAL, "true", user)
    configure_verified_app(one)
    check_package_routes(((NEIGHBOR, "vpn", "unrelated-hydra-fixture.invalid", "vpn"),
                          (NEUTRAL, "direct", one), (NEIGHBOR, "vpn", one), (NEUTRAL, "vpn", two),
                          (NEUTRAL, "vpn", "child." + one), (NEUTRAL, "vpn", user)))

    configure_verified_app("All verified domains")
    verify_app_hosts(new)
    tap(label("Connect"))
    label("Connected")
    expect_app_route(NEUTRAL, "direct", new)
    expect_app_route(NEIGHBOR, "vpn", new)
    expect_app_route(NEUTRAL, "vpn", user)
    expect_app_route(NEUTRAL, "vpn", shared)
    # Replace the identity with a different signing key during an active VPN.
    # This package again owns the exact same Android-verified hosts.
    adb("uninstall", NEUTRAL)
    adb("install", "-t", os.environ["HYDRA_REPLACEMENT_PROBE"])
    verify_app_hosts(one, new)
    deadline = time.monotonic() + 45
    while True:
        try:
            expect_app_route(NEUTRAL, "vpn", one, "vpn")
            break
        except (RuntimeError, AssertionError):
            if time.monotonic() >= deadline:
                raise
            time.sleep(1)
    tap(label("Disconnect"))
    label("Disconnected")
    check_package_routes(((NEUTRAL, "vpn", new), (NEIGHBOR, "vpn", one)))


def check_app_discovery():
    host = "scan.hydra-fixture.example.ru"
    def selection(count):
        wait_for(lambda node: node.get("package") == PACKAGE and
                 re.fullmatch(rf"Found \d+ · Selected {count}", node.get("text", "")))

    # Reset just the domain states from the previous test. Reinstalling also schedules
    # Android's network verifier, which can overwrite the injected state mid-scan.
    adb("shell", "pm", "set-app-links", "--package", NEUTRAL, "0", "all")
    verify_app_hosts(host)
    states = adb("shell", "pm", "get-app-links", NEUTRAL)
    assert re.findall(r"^\s*([^:\s]+): verified\s*$", states, flags=re.MULTILINE) == [host], states
    tap(label("Settings"))
    tap(scroll_to("Routing"))
    tap(scroll_to("Find Russian apps"))
    selection(0)
    tap(scroll_to("Select from Hydra list (1)"))
    selection(1)
    # Cancelling must drop the draft without granting the exact package or its lookalike.
    tap(label("Cancel"))
    tap(scroll_to("Find Russian apps"))
    selection(0)
    tap(scroll_to("Select all matches (2)"))
    selection(2)
    tap(label("Scan again"))
    selection(2)
    with open("hydra-android-discovery.png", "wb") as screenshot:
        subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=screenshot, check=True)
    tap(label("Done"))
    scroll_to("Outside VPN for this profile · 2")
    tap(label("Save"))
    tap(label("Dashboard"))
    adb("shell", "am", "force-stop", PACKAGE)
    adb("shell", "am", "start", "-n", PACKAGE + "/io.nekohasekai.sfa.compose.MainActivity")
    label("HydraNew")
    check_package_routes(((NEUTRAL, "direct", "other.invalid", "physical"),
                          ("ru.rzd.pass", "direct", "other.invalid", "physical"),
                          ("ru.rzd.pass.control", "vpn", "other.invalid", "vpn"),
                          *((f"io.github.iceliteyopta.hydra.mock.{client}", "vpn", "hydra-fixture.example.ru", "vpn")
                            for client in ("youtube", "chatgpt", "telegram"))))
    tap(label("Settings"))
    tap(scroll_to("Routing"))
    tap(scroll_to("Find Russian apps"))
    tap(scroll_to("Clear selection"))
    selection(0)
    tap(label("Done"))
    tap(label("Save"))
    tap(label("Dashboard"))
    check_package_routes(((NEUTRAL, "vpn", "other.invalid", "vpn"),
                          ("io.github.iceliteyopta.hydra.mock.telegram", "direct", "hydra-fixture.example.ru", "vpn")))
    print("Verified smart selection, protected client routes, cancel, restart and removal", flush=True)


def check_ordered_rules():
    tap(label("Settings"))
    tap(scroll_to("Routing"))
    tap(scroll_to("Russian apps outside VPN"))
    scroll_to("Outside VPN by list · 1")
    tap(scroll_to("Traffic rules"))
    tap(scroll_to("Add routing rule"))
    set_field("custom.hydra.invalid")
    tap(label("Done"))
    scroll_to("custom.hydra.invalid")
    with open("hydra-android-rules.png", "wb") as screenshot:
        subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=screenshot, check=True)
    tap(label("Done"))
    scroll_to("1 of 1 enabled · remaining traffic Via VPN")
    with open("hydra-android-preset.png", "wb") as screenshot:
        subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=screenshot, check=True)
    tap(label("Save"))
    tap(label("Dashboard"))
    # Restart the UI and VPN service so this tests the persisted policy, not the editor draft.
    adb("shell", "am", "force-stop", PACKAGE)
    adb("shell", "am", "start", "-n", PACKAGE + "/io.nekohasekai.sfa.compose.MainActivity")
    label("HydraNew")
    check_package_routes((("ru.rzd.pass", "direct", "other.invalid", "physical"),
                          ("ru.rzd.pass.control", "vpn", "other.invalid", "vpn"),
                          (NEIGHBOR, "direct", "custom.hydra.invalid", "vpn"),
                          (NEIGHBOR, "vpn", "other.invalid", "vpn")))
    print("Verified preset exclusion, lookalike control and saved traffic rule", flush=True)


def check_smart_routing():
    selective = "Selected apps"
    russian = "Hydra rules"
    domestic = "hydra-fixture.example.ru"
    foreign = "unrelated-hydra-fixture.invalid"
    catalog_host = "bioinf.me"
    selected_probes = ((PROBE, "vpn", domestic, "vpn"), (CONTROL, "direct", foreign, "physical"))
    with route_markers():
        expect_app_route(CONTROL, "direct")
        set_routing_mode("Profile rules", selective, [("Hydra route probe", None)])
        # Reopen the app from a cold process before starting the service.
        adb("shell", "am", "force-stop", PACKAGE)
        adb("shell", "am", "start", "-n", PACKAGE + "/io.nekohasekai.sfa.compose.MainActivity")
        label("HydraNew")
        tap(label("Settings"))
        tap(scroll_to("Routing"))
        label(selective)
        scroll_to("Selected apps: 1")
        tap(label("Cancel"))
        tap(label("Dashboard"))
        check_package_routes(selected_probes)

        # Keep the upgraded Direct rule and exercise each choice at the same IP and port.
        set_routing_mode(selective, russian, [("Hydra route control", "Via VPN"),
                         ("Hydra route neighbor", "Outside Android VPN")],
                         saved_count="Via VPN: 0 · Direct: 1 · Outside VPN: 0")
        # A core "Direct" rule keeps the app on Android's VPN. A full app exclusion
        # must give its UID the physical network and the direct HTTP reply.
        check_package_routes(((PROBE, "direct", foreign, "vpn"), (CONTROL, "vpn", domestic, "vpn"),
                              (NEIGHBOR, "direct", foreign, "physical"),
                              (NEUTRAL, "direct", domestic, "vpn"), (NEUTRAL, "vpn", foreign, "vpn"),
                              (NEUTRAL, "vpn", "music.youtube.ru", "vpn"),
                              (NEUTRAL, "direct", "habr.com", "vpn"),
                              (NEUTRAL, "direct", "assets.habr.com", "vpn"),
                              (NEUTRAL, "direct", "habrastorage.org", "vpn"),
                              (NEUTRAL, "direct", "cdn.shazoo.ru", "vpn"),
                              (NEUTRAL, "direct", catalog_host), (NEUTRAL, "vpn", "child." + catalog_host)))
        tap(label("Settings"))
        tap(scroll_to("Routing"))
        scroll_to("Domain catalog")
        with open("hydra-android-routing.png", "wb") as screenshot:
            subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=screenshot, check=True)
        tap(label("Cancel"))
        tap(label("Dashboard"))
        set_routing_mode(russian, russian, [("Hydra route neighbor", "Use mode rules")],
                         saved_count="Via VPN: 1 · Direct: 1 · Outside VPN: 1")
        check_verified_apps()
        check_app_discovery()
        check_ordered_rules()
        set_routing_mode(russian, selective, saved_count="Selected apps: 1")
        check_package_routes(selected_probes)
        set_routing_mode(selective, "Profile rules")


@contextmanager
def numbered_stream(port, recording):
    stop = threading.Event()

    class Ticks(socketserver.StreamRequestHandler):
        def handle(self):
            seq = 0
            while not stop.is_set():
                try:
                    self.wfile.write(f"{seq} {time.monotonic_ns()}\n".encode())
                except OSError:
                    break
                seq += 1
                stop.wait(0.5)

    samples = Path(recording)
    with socketserver.ThreadingTCPServer(("192.0.2.55", port), Ticks) as server, samples.open("wb") as output:
        server.daemon_threads = True
        threading.Thread(target=server.serve_forever, daemon=True).start()
        # A single nc process keeps the same TCP connection across both switches.
        with subprocess.Popen(["adb", "shell", "-T", "toybox", "nc", "192.0.2.55", str(port)],
                              stdin=subprocess.PIPE, stdout=output) as stream:
            def check(timeout=25):
                since = time.monotonic_ns()
                deadline = time.monotonic() + timeout
                while time.monotonic() < deadline:
                    if stream.poll() is not None:
                        raise RuntimeError(f"TCP stream on {port} closed during handover")
                    complete, _, _ = samples.read_bytes().rpartition(b"\n")
                    rows = [tuple(map(int, row.split())) for row in complete.splitlines()]
                    if len(rows) >= 2 and rows[-2][1] > since:
                        assert [i for i, _ in rows] == list(range(len(rows))), "gap in numbered stream"
                        print(f"Same TCP stream on {port}: {len(rows)} consecutive samples", flush=True)
                        return
                    time.sleep(0.25)
                raise RuntimeError(f"No fresh data on the existing TCP stream on {port}")

            try:
                check()
                yield check
            finally:
                stop.set()
                stream.terminate()
                server.shutdown()


def current_networks():
    dump = adb("shell", "dumpsys", "connectivity")
    current = dump.partition("Current Networks:")[2].partition("Status for known UIDs:")[0]
    agents = {}
    for line in current.splitlines():
        net = re.match(r"\s*NetworkAgentInfo\{network\{(\d+)\}", line)
        if net:
            agents[net[1]] = line.strip()
    default = re.search(r"^Active default network:\s*(\d+)", dump, flags=re.MULTILINE)
    return (default[1] if default else None), agents


def check_cellular_fixture():
    class Echo(socketserver.DatagramRequestHandler):
        def handle(self):
            self.wfile.write(self.packet)

    # Verify the AVD's mobile UDP path to the host without an active VPN.
    # This separates a missing cellular fixture from an app handover failure.
    with socketserver.UDPServer(("127.0.0.1", 0), Echo) as echo:
        threading.Thread(target=echo.serve_forever, daemon=True).start()
        try:
            adb("shell", "svc", "wifi", "disable")
            deadline = time.monotonic() + 60
            while time.monotonic() < deadline:
                default, agents = current_networks()
                if "Transports: CELLULAR" in agents.get(default, ""):
                    port = echo.server_address[1]
                    reply = adb("shell", f"(printf hydra-udp; sleep 1) | toybox timeout 3 toybox nc -u 10.0.2.2 {port} || true")
                    if reply.strip() == "hydra-udp":
                        print(f"AVD mobile UDP reaches 10.0.2.2 over network {default}", flush=True)
                        return
                time.sleep(0.5)
            raise RuntimeError(f"No mobile UDP path from the AVD to the runner before starting Hydra: {agents}")
        finally:
            adb("shell", "svc", "wifi", "enable")
            echo.shutdown()


def wait_underlay(transport, removed=None):
    deadline = time.monotonic() + 65
    while time.monotonic() < deadline:
        _, agents = current_networks()
        for vpn, line in agents.items():
            if not re.search(r"\bni\{VPN\b", line):
                continue
            underlying = re.search(r"\bunderlying\{\[(\d+)\]\}", line)
            physical = agents.get(underlying[1], "") if underlying else ""
            if not re.search(rf"\bTransports:\s*{transport}\b", physical) or removed in agents:
                continue
            tun_name = re.search(r"\bInterfaceName:\s*(\S+)", line)
            if_name = re.search(r"\bInterfaceName:\s*(\S+)", physical)
            if tun_name and if_name:
                print(f"VPN {vpn} on {tun_name[1]} uses {transport} {underlying[1]} on {if_name[1]}", flush=True)
                return vpn, tun_name[1], underlying[1], if_name[1]
        time.sleep(0.5)
    raise RuntimeError(f"Hydra VPN did not select {transport}, retired={removed}. Current networks: {agents}")


def vpn_identity(snapshot):
    net_id, tun_name, _, _ = snapshot
    if not re.fullmatch(r"[a-zA-Z0-9_.-]+", tun_name):
        raise RuntimeError(f"Unexpected tunnel interface name {tun_name!r}")
    path = f"/sys/class/net/{tun_name}/ifindex"
    # The API 35 shell cannot query netlink. On userdebug images read sysfs as
    # root only when needed. All HTTP and ongoing TCP traffic stays on the shell UID.
    for reader in (["cat"], ["su", "0", "cat"]):
        read = subprocess.run(["adb", "shell", *reader, path], capture_output=True, text=True)
        ifindex = read.stdout.strip()
        if read.returncode == 0 and ifindex.isdecimal() and int(ifindex) > 0:
            break
    else:
        raise RuntimeError(f"Could not read TUN ifindex for {tun_name}: {read.stderr}")
    services = adb("shell", "dumpsys", "activity", "services", PACKAGE)
    service = re.search(r"\*\s+ServiceRecord\{(\w+)\s+u\d+\s+\S*\.bg\.VPNService\b", services)
    if not service:
        raise RuntimeError(f"Missing active Hydra VPNService: {services}")
    return net_id, ifindex, service[1]


def check_network_handover():
    wifi = wait_underlay("WIFI")
    session = vpn_identity(wifi)
    expect_path("primary-fixture", timeout=30)
    with numbered_stream(8002, "handoff-stream.txt") as fresh_samples:
        assert any("[primary-fixture]" in line and "connection to 192.0.2.55:8002" in line
                   for line in Path("test-server.log").read_text().splitlines()), "TCP stream bypassed Hysteria2"
        try:
            adb("shell", "svc", "wifi", "disable")
            cell = wait_underlay("CELLULAR", removed=wifi[2])
            assert cell[3] != wifi[3] and vpn_identity(cell) == session, "VPN or TUN restarted on Wi-Fi loss"
            fresh_samples()
            expect_path("primary-fixture", timeout=30)

            adb("shell", "svc", "wifi", "enable")
            wait_underlay("WIFI")
            # Retire the old cellular path before checking the same stream again.
            adb("shell", "svc", "data", "disable")
            wifi_again = wait_underlay("WIFI", removed=cell[2])
            assert wifi_again[3] != cell[3] and vpn_identity(wifi_again) == session, "VPN or TUN restarted on Wi-Fi return"
            fresh_samples()
            expect_path("primary-fixture", timeout=30)
            print(f"Wi-Fi → cellular → Wi-Fi preserved VPN netId, TUN ifindex and service {session}", flush=True)
        finally:
            adb("shell", "svc", "wifi", "enable")
            adb("shell", "svc", "data", "enable")


adb("shell", "am", "start", "-n", PACKAGE + "/io.nekohasekai.sfa.compose.MainActivity")
label("Hydra")
import_link("hysteria2://hydratest@10.0.2.2:8443?alpn=h3&fp=chrome&security=tls&sni=&insecure=1#HydraTest")
label("HydraTest")
# Save a real 2.5.10 direct rule. The regional test checks its count after the upgrade.
set_routing_mode("Profile rules", "Hydra rules", [("Hydra route probe", "Direct")])
set_routing_mode("Hydra rules", "Profile rules")
# Update in place with a real saved profile. Android verifies the signing lineage.
apk, = Path("input").glob("*.apk")
version = dict(line.split("=", 1) for line in Path("android/version.properties").read_text().splitlines())


def installed_code():
    info = adb("shell", "dumpsys", "package", PACKAGE)
    return int(re.search(r"\bversionCode=(\d+)", info).group(1))


before = installed_code()
assert before == 2510, f"Unexpected installed upgrade source versionCode={before}"
# Upgrade the same way as an existing user who already granted Android VPN access.
adb("shell", "appops", "set", PACKAGE, "ACTIVATE_VPN", "allow")
check_cellular_fixture()
adb("install", "-r", "-g", str(apk))
assert before < installed_code() == int(version["VERSION_CODE"]), "APK did not upgrade the installed version"
adb("shell", "am", "start", "-n", PACKAGE + "/io.nekohasekai.sfa.compose.MainActivity")
label("HydraTest")
tap(label("Connect"))
state = wait_for(lambda n: (n.get("package") == PACKAGE and n.get("text") == "Connected")
                 or (n.get("package") == "com.android.vpndialogs" and n.get("resource-id") == "android:id/button1"))
if state.get("package") == "com.android.vpndialogs":
    tap(state)
label("Connected")
with open("hydra-android-connected.png", "wb") as output:
    subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=output, check=True)
check_network_handover()
check_diagnostics_and_tile()
tap(label("Disconnect"))
label("Disconnected")

# Create a normal 3x-ui subscription, rotate its Hysteria2 password, and prove that
# the saved profile uses the refreshed value after a cold start. No user links in CI.
class Subscription(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path != "/subscription/test":
            return self.send_error(404)
        key = self.server.password
        items = [f"hysteria2://{key}@10.0.2.2:8443?insecure=1&alpn=h3&fp=chrome&security=tls#Test",
                 "vless://c5f020e7-821d-4c93-b4b2-909cbd70a913@vpn.example.org:8443?encryption=none&security=tls&type=tcp&fp=chrome&alpn=http%2F1.1&sni=vpn.example.org#Spare",
                 "trojan://test@example.org:443?security=tls&type=tcp#TLS"]
        body = base64.b64encode("\n".join(items).encode())
        self.send_response(200)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)
        self.server.fetched.set()


with ThreadingHTTPServer(("127.0.0.1", 0), Subscription) as feed_server:
    feed_server.password = "outdated"
    feed_server.fetched = threading.Event()
    threading.Thread(target=feed_server.serve_forever, daemon=True).start()
    tap(label("Add Profile"))
    label("Scan QR code")
    with open("hydra-android-add.png", "wb") as screenshot:
        subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=screenshot, check=True)
    set_field(f"http://10.0.2.2:{feed_server.server_port}/subscription/test#HydraFeed")
    tap(label("Save profile"))
    label("HydraFeed")
    assert feed_server.fetched.wait(5)
    feed_server.fetched.clear()
    feed_server.password = "hydratest"
    tap(label("Update profile"))
    assert feed_server.fetched.wait(20), "No refresh request"
    label("Update profile")
    with open("hydra-android-subscription.png", "wb") as screenshot:
        subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=screenshot, check=True)
    feed_server.shutdown()

adb("shell", "am", "force-stop", PACKAGE)
adb("shell", "am", "start", "-n", PACKAGE + "/io.nekohasekai.sfa.compose.MainActivity")
label("HydraFeed")
tap(label("Connect"))
label("Connected")
expect_path("primary-fixture", timeout=30)
tap(label("Disconnect"))
label("Disconnected")
print("3x-ui subscription created, refreshed, persisted and used for traffic", flush=True)

# Exercise the candidate’s own Kotlin and native importer after proving the saved profile works.
import_link("HY2://hydratest@10.0.2.2:8443?insecure=1#HydraNew")
label("HydraNew")
check_smart_routing()

tap(label("Settings"))
label("Edit active profile")
with open("hydra-android-settings.png", "wb") as output:
    subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=output, check=True)
tap(label("Edit active profile"))
# On compact displays the log selector sits below the route and DNS choices.
for _ in range(5):
    info = next((n for n in nodes() if n.get("text") == "info"), None)
    if info is not None:
        break
    adb("shell", "input swipe 520 1300 520 820 400")
tap(label("info"))
tap(label("debug"))
tap(label("Save"))
tap(label("Edit active profile"))
for _ in range(5):
    if any(n.get("text") == "debug" for n in nodes()):
        break
    adb("shell", "input swipe 520 1300 520 820 400")
label("debug")

# Verify that a mandatory tunnel can be assigned without opening the JSON editor.
tap(scroll_to("Require tunnel for an app"))
tap(scroll_to("package_name"))
tap(label("domain_suffix"))
field = wait_for(lambda n: n.get("class") == "android.widget.EditText")
tap(field)
adb("shell", "input text example.org")
adb("shell", "input keyevent KEYCODE_BACK")
# There are two controls with the same label while the rule editor is expanded.
for _ in range(8):
    visible = nodes()
    adds = [n for n in visible if n.get("text") == "Add routing rule"]
    field = next((n for n in visible if n.get("class") == "android.widget.EditText"), None)
    field_y = int(re.findall(r"\d+", field.get("bounds"))[1]) if field is not None else -1
    if adds and int(re.findall(r"\d+", adds[-1].get("bounds"))[1]) > field_y and any(n.get("text") == "VPN" for n in visible):
        tap(adds[-1].attrib)
        break
    adb("shell", "input swipe 520 1750 520 900 400")
tap(label("Save"))
tap(label("Edit active profile"))
tap(scroll_to("Ordered rules (JSON)"))
wait_for(lambda n: "example.org" in n.get("text", "") and "domain_suffix" in n.get("text", ""))
adb("shell", "input keyevent KEYCODE_BACK")
# Give the emulator a deterministic route to public GitHub through the runner.
# Android still performs TLS verification against api.github.com.

class GithubConnect(socketserver.StreamRequestHandler):
    def handle(self):
        request = self.rfile.readline(4096).split()
        while self.rfile.readline(4096).strip():
            pass
        if len(request) < 2 or request[0] != b"CONNECT" or request[1] not in {b"api.github.com:443", b"raw.githubusercontent.com:443"}:
            self.wfile.write(b"HTTP/1.1 403 Forbidden\r\n\r\n")
            return
        with socket.create_connection((request[1].decode().split(":")[0], 443), timeout=10) as upstream:
            self.wfile.write(b"HTTP/1.1 200 Connection established\r\n\r\n")
            peers = [self.connection, upstream]
            while True:
                ready, _, _ = select.select(peers, [], [], 12)
                if not ready:
                    return
                for peer in ready:
                    data = peer.recv(65536)
                    if not data:
                        return
                    peers[1 - peers.index(peer)].sendall(data)

proxy = socketserver.ThreadingTCPServer(("127.0.0.1", 0), GithubConnect)
proxy.daemon_threads = True
threading.Thread(target=proxy.serve_forever, daemon=True).start()
port = str(proxy.server_address[1])
adb("reverse", "tcp:" + port, "tcp:" + port)
adb("shell", "settings", "put", "global", "http_proxy", "127.0.0.1:" + port)
time.sleep(2)
tap(scroll_to("Check for update"))
label("Hydra is up to date.")
tap(label("OK"))
# Compare the UI with the independent public feed while Android verifies TLS and the embedded key.
import urllib.request
feed_url = "https://raw.githubusercontent.com/iceliteyopta/hydra-vpn/hydra-routing-data/catalog-v1.json"
with urllib.request.urlopen(feed_url, timeout=15) as reply:
    feed = json.loads(base64.b64decode(json.load(reply)["payload"]))
tap(scroll_to("Routing"))
tap(scroll_to("Hydra rules"))
tap(scroll_to("Update domain catalog"))
domain_count = f"{len(feed['domains'])} domains"
wait_for(lambda n: domain_count in n.get("text", "") and n.get("package") == PACKAGE)
tap(scroll_to("Refresh VPN services"))
with urllib.request.urlopen(feed_url.replace("catalog-v1", "vpn-v1"), timeout=30) as reply:
    services = json.loads(base64.b64decode(json.load(reply)["payload"]))
count = f"{len(services['vpn_domains'])} domains"
wait_for(lambda n: count in n.get("text", "") and n.get("package") == PACKAGE)
print("Verified signed VPN service list and independent refresh", flush=True)
tap(label("Cancel"))
print("Verified Android refresh from the signed public domain feed", flush=True)
adb("shell", "settings", "put", "global", "http_proxy", ":0")
check_settings_footer()
tap(label("Dashboard"))
# Import a multi-tunnel fixture using Android's file picker. Neither tunnel
# name has any special meaning to the client. Only the first gets a relay.
def tunnel(tag, port):
    return {"type": "hysteria2", "tag": tag, "server": "10.0.2.2",
            "server_port": port, "password": "hydratest", "tls": {"enabled": True, "insecure": True}}

multi = {"inbounds": [{"type": "tun", "tag": "tun-in", "address": ["172.19.0.1/30"],
                       "auto_route": True}],
         "outbounds": [tunnel("Media", 8443), tunnel("Side", 8445)],
         "route": {"auto_detect_interface": True, "rules": [{"port": 8001, "outbound": "Side"}], "final": "Media"}}
fixture = Path("Multitunnel.json")
fixture.write_text(json.dumps(multi), encoding="utf-8-sig")
adb("push", str(fixture), "/sdcard/Download/" + fixture.name)
adb("shell", "am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
    "-d", "file:///sdcard/Download/" + fixture.name)
tap(label("Add Profile"))
tap(label("Open profile file"))
picker = wait_for(lambda n: "documentsui" in n.get("package", "") and
                  (n.get("text") == fixture.name or n.get("content-desc") == "Show roots"))
if picker.get("text") != fixture.name:
    tap(picker)
    tap(wait_for(lambda n: n.get("text") == "Downloads" and "documentsui" in n.get("package", "")))
    picker = wait_for(lambda n: n.get("text") == fixture.name and "documentsui" in n.get("package", ""))
tap(picker)
wait_for(lambda n: n.get("package") == PACKAGE and n.get("text", "").startswith("Multitunnel"))
tap(label("Settings"))
scroll_to("Routing")
scroll_to("Hysteria2 relay")
# Returning from the About footer restores the Settings scroll offset. A clipped
# label may sit underneath the app bar, so activate its actual accessibility action.
relay_label = base64.urlsafe_b64encode(b"Hysteria2 relay").decode()
clicked = adb("shell", "am", "instrument", "-w", "-r", "-e", "action", "click", "-e", "value", relay_label,
              "io.github.iceliteyopta.hydra.test/.HydraTextInput")
assert "INSTRUMENTATION_CODE: -1" in clicked, clicked
label("Tunnel in this profile")
label("Media")
fields = [n for n in nodes() if n.get("class") == "android.widget.EditText"]
assert len(fields) == 2, "missing relay address/port"
tap(fields[0].attrib)
adb("shell", "input", "text", "10.0.2.2")
adb("shell", "input", "keyevent", "KEYCODE_BACK")
tap([n for n in nodes() if n.get("class") == "android.widget.EditText"][1].attrib)
adb("shell", "input", "text", "8444")
adb("shell", "input", "keyevent", "KEYCODE_BACK")
tap(label("Save"))
tap(label("Dashboard"))
# Only the emulator's two test UDP ports are affected. The server logs the
# inbound that actually delivered the private HTTP request on each path.
def drop(port, enabled):
    subprocess.run(["sudo", "iptables", "-I" if enabled else "-D", "INPUT",
                    "-i", "lo", "-p", "udp", "--dport", str(port), "-j", "DROP"], check=True)


drop(18444, True)
tap(label("Connect"))
label("Connected")
expect_path("primary-fixture")
drop(18444, False)

# One TCP stream stays on the second tunnel throughout both relay switches.
with numbered_stream(8001, "side-stream.txt") as fresh_samples:
    drop(8443, True)
    try:
        expect_path("relay-fixture")
    finally:
        drop(8443, False)
    drop(18444, True)
    try:
        expect_path("primary-fixture")
    finally:
        drop(18444, False)
    fresh_samples()
    assert any("[side-fixture]" in line and "connection to 192.0.2.55:8001" in line
               for line in Path("test-server.log").read_text().splitlines())
label("Connected")
tap(label("Disconnect"))
label("Disconnected")
