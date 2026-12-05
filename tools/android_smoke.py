"""Verify the VPN lifecycle and TCP forwarding on an Android emulator."""

import re
import shlex
import socket
import ssl
import subprocess
import socketserver
import tempfile
import sys
import time
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import xml.etree.ElementTree as ET

PACKAGE = "io.github.segiter.freeconnect"
WINDOW_DUMP = "/data/local/tmp/freeconnect-ui.xml"
BODY = b"FreeConnect tunnel test\n" + b"x" * 32768
WIREGUARD_NAME = "fc-wg-test"
WIREGUARD_HOST = "198.18.39.1"
WIREGUARD_CLIENT = "198.18.39.2"
WIREGUARD_FILE = "FreeConnect-test.conf"


def adb(*args):
    return subprocess.check_output(["adb", *args], text=True, timeout=45).strip()


def launch():
    result = adb("shell", "am", "start", "-n", f"{PACKAGE}/.MainActivity")
    assert "Error" not in result, result


def screen():
    adb("shell", "uiautomator", "dump", WINDOW_DUMP)
    return list(ET.fromstring(adb("shell", "cat", WINDOW_DUMP)).iter("node"))


def visible(nodes):
    return [node.get("text") for node in nodes if node.get("text")]


def tap(node):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))


def wait_for(text, allow_system_dialogs=False):
    for _ in range(10):
        nodes = screen()
        for node in nodes:
            resource = node.get("resource-id", "")
            trusted_dialog = node.get("package") in {
                "com.android.vpndialogs",
                "com.android.permissioncontroller",
                "com.google.android.permissioncontroller",
            }
            if allow_system_dialogs and trusted_dialog and (
                resource == "android:id/button1"
                or resource.endswith(":id/permission_allow_button")
            ):
                tap(node)
                break
        else:
            for node in nodes:
                if node.get("text", "").casefold() == text.casefold():
                    return node
        time.sleep(2)
    raise AssertionError(f"Missing control or state {text}: {visible(nodes)}")


class TestResponse(BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(200)
        self.end_headers()
        self.wfile.write(BODY)


def fetch_fixture(port, address="10.0.2.2"):
    # Keep netcat's input open while the server sends its reply.
    command = f"(printf 'GET / HTTP/1.0\r\n\r\n'; sleep 5) | timeout 9 nc -w 5 {address} {port}"
    # Exercise the Android shell UID's normal route while using root only for counters.
    reply = subprocess.run(
        ["adb", "shell", f"su shell sh -c {shlex.quote(command)}"],
        capture_output=True, timeout=16,
    )
    assert reply.stdout.endswith(BODY), (reply.stdout[:200], reply.stderr)


def fetch_through_relay(fixture_port, trust=None):
    uid = re.search(r"uid:(\d+)", adb("shell", "cmd", "package", "list", "packages", "-U", PACKAGE))
    assert uid is not None, "Application UID unavailable"
    listeners = [
        int(row[1].split(":")[1], 16)
        for line in adb("shell", "cat", "/proc/net/tcp").splitlines()[1:]
        if (row := line.split())[1].startswith("0100007F:") and row[3] == "0A"
        and row[7] == uid.group(1)
    ]
    assert len(listeners) == 1, listeners
    forwarded = adb("forward", "tcp:0", f"tcp:{listeners[0]}")
    try:
        with socket.create_connection(("127.0.0.1", int(forwarded)), timeout=5) as relay:
            with relay.makefile("rb") as incoming:
                relay.sendall(bytes((5, 1, 0)))
                assert incoming.read(2) == bytes((5, 0)), "Relay rejected SOCKS5 authentication"
                relay.sendall(bytes((5, 1, 0, 1, 10, 0, 2, 2)) + fixture_port.to_bytes(2, "big"))
                reply = incoming.read(10)
                assert reply[:4] == bytes((5, 0, 0, 1)), f"SOCKS5 CONNECT reply {reply.hex()}"
            if trust is None:
                relay.sendall(b"GET / HTTP/1.0\r\n\r\n")
                with relay.makefile("rb") as incoming:
                    response = incoming.read()
            else:
                with trust.wrap_socket(relay, server_hostname="fixture.freeconnect.test") as secure:
                    secure.sendall(b"GET / HTTP/1.0\r\n\r\n")
                    with secure.makefile("rb") as incoming:
                        response = incoming.read()
            assert response.endswith(BODY), "Relay returned an incomplete response"
        print("TLS forwarding through ByeDPI confirmed" if trust else
              "TCP forwarding through the relay confirmed", flush=True)
    finally:
        adb("forward", "--remove", f"tcp:{forwarded}")


def tun_bytes():
    counters = adb("shell", "ip", "-s", "link", "show", "tun0")
    matches = re.findall(r"(?:RX|TX):[^\n]*\n\s+(\d+)", counters)
    assert len(matches) == 2, counters
    return tuple(map(int, matches))


def legacy_tun_bytes():
    counters = adb("shell", "cat", "/proc/net/dev")
    for line in counters.splitlines():
        name, _, fields = line.partition(":")
        if name.strip() == "tun0":
            values = fields.split()
            return int(values[0]), int(values[8])
    raise AssertionError(f"VPN counters unavailable: {counters}")


def choose_strategy(current, title):
    tap(wait_for(current))
    for _ in range(3):
        nodes = screen()
        match = next((node for node in nodes if node.get("text") == title), None)
        if match is not None:
            tap(match)
            return
        listing = next(node for node in nodes if node.get("scrollable") == "true"
                       and node.get("class") == "android.widget.ListView")
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", listing.get("bounds")))
        x = str((x1 + x2) // 2)
        adb("shell", "input", "swipe", x, str(y2 - 30), x, str(y1 + 30), "300")
    raise AssertionError(f"Strategy missing from menu: {title}")


def verify_upgrade(baseline, apk, expect_success=False):
    if baseline is None or not baseline.is_file():
        print("Baseline APK unavailable; official in-place upgrade check skipped", flush=True)
        return
    adb("install", "-r", str(baseline))
    assert "versionCode=7 " in adb("shell", "dumpsys", "package", PACKAGE)
    launch()
    choose_strategy("Автоматически", "ALT · Разбиение TCP")
    wait_for("ALT · Разбиение TCP")
    preferences = ("shell", "run-as", PACKAGE, "cat", "shared_prefs/network_profiles.xml")
    before = adb(*preferences)
    assert "ALT_TCP" in before
    update = subprocess.run(["adb", "install", "-r", apk], capture_output=True, text=True, timeout=60)
    assert adb(*preferences) == before, "Upgrade changed the existing network preferences"
    if update.returncode == 0:
        installed = adb("shell", "dumpsys", "package", PACKAGE)
        assert int(re.search(r"versionCode=(\d+)", installed)[1]) > 7
        launch()
        wait_for("ALT · Разбиение TCP")
        name = "Matching test certificates" if expect_success else "Published certificates"
        print(f"{name}: 1.4.0 upgraded in place with preferences intact", flush=True)
    else:
        assert not expect_success, update.stderr
        assert "INSTALL_FAILED_UPDATE_INCOMPATIBLE" in update.stdout + update.stderr, update.stderr
        assert "versionCode=7 " in adb("shell", "dumpsys", "package", PACKAGE)
        print("Official 1.4.0 upgrade rejected: APK signing certificates differ", flush=True)
    adb("shell", "am", "force-stop", PACKAGE)
    adb("shell", "input", "keyevent", "KEYCODE_HOME")
    adb("uninstall", PACKAGE)


def smoke(apk, port):
    adb("root")
    adb("wait-for-device")
    assert adb("shell", "id", "-u") == "0", "Emulator requires root to read TUN counters"
    adb("install", "-r", apk)
    adb("shell", "input", "keyevent", "82")
    launch()
    fetch_fixture(port)
    choose_strategy("Автоматически", "ALT · Разбиение TCP")

    for attempt in range(2):
        tap(wait_for("Включить"))
        wait_for("VPN активен", allow_system_dialogs=True)
        tun = adb("shell", "ip", "addr", "show", "tun0")
        assert "198.18.0.1" in tun and "fd00:fc::1" in tun, tun
        if attempt == 0:
            wait_for("Проверить")
            print("Probe results:", visible(screen()), flush=True)
            fetch_through_relay(port)
        before = tun_bytes()
        try:
            fetch_fixture(port)
        finally:
            after = tun_bytes()
            print(f"TUN traffic before {before}, after {after}", flush=True)
        assert after[0] - before[0] >= len(BODY) and after[1] > before[1], (before, after)
        tap(wait_for("Отключить"))
        wait_for("Отключено")
        for _ in range(10):
            tun = subprocess.run(
                ["adb", "shell", "ip", "addr", "show", "tun0"],
                capture_output=True, text=True, timeout=10,
            ).stdout
            if "198.18.0.1" not in tun and "fd00:fc::1" not in tun:
                break
            time.sleep(0.5)
        else:
            raise AssertionError(f"VPN interface stayed active after stopping: {tun}")
        print(f"VPN lifecycle and TCP forwarding passed ({attempt + 1}/2)", flush=True)


def smoke_new_profiles(port):
    current = "ALT · Разбиение TCP"
    for title in ("ALT12 · Android-адаптация", "ALT11 · Android-адаптация",
                  "ALT13 · Android-адаптация", "EXP · Android-эксперимент",
                  "TPWS · оригинальный Zapret (TCP)"):
        choose_strategy(current, title)
        tap(wait_for("Включить"))
        wait_for("VPN активен", allow_system_dialogs=True)
        before = tun_bytes()
        fetch_fixture(port)
        after = tun_bytes()
        assert after[0] - before[0] >= len(BODY), (title, before, after)
        tap(wait_for("Отключить"))
        wait_for("Отключено")
        current = title
        print("Profile lifecycle and TCP forwarding passed:", title, flush=True)
    choose_strategy(current, "ALT · Разбиение TCP")


def smoke_minimum_api(apk, port):
    # Keep the transport stable during the minimum-SDK test.
    adb("shell", "svc", "data", "disable")
    adb("shell", "svc", "wifi", "enable")
    for _ in range(25):
        state = adb("shell", "dumpsys", "connectivity")
        default = re.search(r"Active default network: (\d+)", state)
        if default and any("[type: WIFI" in line and f"network{{{default[1]}}}" in line
                           for line in state.splitlines()):
            break
        time.sleep(1)
    else:
        raise AssertionError("Android 8 Wi-Fi did not become the default network")
    adb("install", "-r", apk)
    adb("shell", "input", "keyevent", "82")
    launch()
    choose_strategy("Автоматически", "ByeDPI · Профиль YouTube")
    wait_for("ByeDPI · Профиль YouTube")
    tap(wait_for("Включить"))
    wait_for("VPN активен", allow_system_dialogs=True)
    before = legacy_tun_bytes()
    fetch_fixture(port)
    after = legacy_tun_bytes()
    assert after[0] - before[0] >= len(BODY) and after[1] > before[1], (before, after)
    tap(wait_for("Отключить"))
    wait_for("Отключено")
    print("Android 8: original ByeDPI started, forwarded VPN TCP, and stopped", flush=True)


def bye_dpi_pid():
    parents = set(adb("shell", "pidof", PACKAGE).split())
    processes = adb("shell", "ps", "-A", "-o", "PID,PPID,NAME")
    for line in processes.splitlines()[1:]:
        pid, parent, name = line.split(maxsplit=2)
        if parent in parents and name.rsplit("/", 1)[-1].lstrip("[").startswith("libciadpi_exec"):
            return int(pid)
    return None


def verify_bye_dpi_recovery(port):
    original = bye_dpi_pid()
    assert original is not None, "Original ciadpi process unavailable"
    adb("shell", "kill", "-KILL", str(original))
    for _ in range(25):
        restarted = bye_dpi_pid()
        if restarted is not None and restarted != original:
            break
        time.sleep(1)
    else:
        raise AssertionError("ByeDPI did not restart after a forced process exit")
    wait_for("VPN активен")
    wait_for("ByeDPI · Профиль YouTube")
    before = tun_bytes()
    fetch_fixture(port)
    assert tun_bytes()[0] - before[0] >= len(BODY)
    assert bye_dpi_pid() == restarted
    print("ByeDPI kept the same profile and resumed VPN TCP after process exit", flush=True)


def smoke_bye_dpi(port):
    built_in = "ByeDPI · Профиль YouTube"
    custom = "ByeDPI · Своя команда"
    choose_strategy("ALT · Разбиение TCP", built_in)
    with tempfile.TemporaryDirectory() as temp_dir:
        key = str(Path(temp_dir) / "key.pem")
        cert = str(Path(temp_dir) / "cert.pem")
        subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
                        "-subj", "/CN=fixture.freeconnect.test", "-addext",
                        "subjectAltName=DNS:fixture.freeconnect.test", "-keyout", key, "-out", cert],
                       check=True, capture_output=True, timeout=15)
        server_tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        server_tls.load_cert_chain(cert, key)
        trust = ssl.create_default_context(cafile=cert)
        with ThreadingHTTPServer(("127.0.0.1", 0), TestResponse) as fixture:
            fixture.socket = server_tls.wrap_socket(fixture.socket, server_side=True)
            threading.Thread(target=fixture.serve_forever, daemon=True).start()
            try:
                tap(wait_for("Включить"))
                wait_for("VPN активен")
                fetch_through_relay(fixture.server_port, trust)
                with socketserver.UDPServer(("127.0.0.1", 0), UdpEcho) as udp:
                    threading.Thread(target=udp.serve_forever, daemon=True).start()
                    try:
                        fetch_udp_fixture("10.0.2.2", udp.server_address[1])
                    finally:
                        udp.shutdown()
                verify_bye_dpi_recovery(port)
                tap(wait_for("Отключить"))
                wait_for("Отключено")
                print("Screenshot profile: upstream ByeDPI SOCKS, TLS and VPN UDP passed", flush=True)
            finally:
                fixture.shutdown()

    tap(wait_for(built_in))
    tap(wait_for("Своя команда"))
    field = next(node for node in screen() if node.get("class") == "android.widget.EditText")
    tap(field)
    adb("shell", "input", "keyevent", "KEYCODE_MOVE_END")
    adb("shell", "input", "text", "%s-s40+s")
    adb("shell", "input", "keyevent", "4")
    tap(wait_for("Сохранить и выбрать"))
    wait_for(custom)
    tap(wait_for("Включить"))
    wait_for("VPN активен")
    before = tun_bytes()
    fetch_fixture(port)
    assert tun_bytes()[0] - before[0] >= len(BODY)
    tap(wait_for("Отключить"))
    wait_for("Отключено")
    print("Custom ByeDPI profile saved, enabled, and forwarded real VPN TCP", flush=True)
    choose_strategy(custom, "ALT · Разбиение TCP")


def host(*args, input_text=None):
    return subprocess.check_output(args, input=input_text, text=True, timeout=15).strip()


class UdpEcho(socketserver.BaseRequestHandler):
    def handle(self):
        message, sock = self.request
        sock.sendto(b"FreeConnect UDP " + message, self.client_address)


def fetch_udp_fixture(address, port):
    request = f"(printf 'fixture'; sleep 2) | timeout 4 nc -u -w 2 {address} {port}"
    response = subprocess.run(
        ["adb", "shell", f"su shell sh -c {shlex.quote(request)}"],
        capture_output=True, text=True, timeout=12,
    )
    assert "FreeConnect UDP fixture" in response.stdout, (response.stdout, response.stderr)


def import_wireguard():
    tap(wait_for("Импорт профиля"))
    tap(wait_for("WireGuard (.conf)"))
    nodes = screen()
    if WIREGUARD_FILE not in visible(nodes):
        drawer = next((node for node in nodes if node.get("content-desc") == "Show roots"), None)
        if drawer is not None:
            tap(drawer)
        tap(wait_for("Downloads"))
    tap(wait_for(WIREGUARD_FILE))
    wait_for("Импорт WireGuard")
    tap(wait_for("ЗАКРЫТЬ"))


def smoke_wireguard():
    # The Linux peer exists only on this CI runner. Keys and configuration are disposable.
    with tempfile.TemporaryDirectory() as temp_dir:
        path = Path(temp_dir)
        server_key, client_key = (host("wg", "genkey") for _ in range(2))
        server_public, client_public = (
            host("wg", "pubkey", input_text=key + "\n") for key in (server_key, client_key)
        )
        host("sudo", "ip", "link", "add", WIREGUARD_NAME, "type", "wireguard")
        try:
            host("sudo", "ip", "addr", "add", WIREGUARD_HOST + "/30", "dev", WIREGUARD_NAME)
            # Ubuntu confines wg's file access to the WireGuard configuration directory.
            host("sudo", "mkdir", "-p", "/etc/wireguard")
            server_config = host("sudo", "mktemp", "/etc/wireguard/freeconnect-ci-XXXXXXXX.conf")
            try:
                host("sudo", "tee", server_config, input_text=(
                    f"[Interface]\nPrivateKey = {server_key}\n"
                    f"\n[Peer]\nPublicKey = {client_public}\nAllowedIPs = {WIREGUARD_CLIENT}/32\n"
                ))
                host("sudo", "wg", "setconf", WIREGUARD_NAME, server_config)
            finally:
                host("sudo", "rm", "-f", server_config)
            host("sudo", "ip", "link", "set", WIREGUARD_NAME, "up")
            port = int(host("sudo", "wg", "show", WIREGUARD_NAME, "listen-port"))
            assert port > 0
            conf = path / WIREGUARD_FILE
            conf.write_text(
                f"[Interface]\nPrivateKey = {client_key}\nAddress = {WIREGUARD_CLIENT}/32\n"
                f"\n[Peer]\nPublicKey = {server_public}\nEndpoint = 10.0.2.2:{port}\n"
                f"AllowedIPs = {WIREGUARD_HOST}/32\n"
            )
            adb("shell", "mkdir", "-p", "/sdcard/Download")
            adb("push", str(conf), "/sdcard/Download/" + WIREGUARD_FILE)
            import_wireguard()
            choose_strategy("ALT · Разбиение TCP", "WireGuard")
            tap(wait_for("Включить"))
            wait_for("VPN активен", allow_system_dialogs=True)
            assert WIREGUARD_CLIENT in adb("shell", "ip", "addr", "show", "tun0")
            with ThreadingHTTPServer((WIREGUARD_HOST, 0), TestResponse) as tcp:
                threading.Thread(target=tcp.serve_forever, daemon=True).start()
                try:
                    fetch_fixture(tcp.server_port, WIREGUARD_HOST)
                finally:
                    tcp.shutdown()
            with socketserver.UDPServer((WIREGUARD_HOST, 0), UdpEcho) as udp:
                threading.Thread(target=udp.serve_forever, daemon=True).start()
                try:
                    fetch_udp_fixture(WIREGUARD_HOST, udp.server_address[1])
                finally:
                    udp.shutdown()
            handshake = host("sudo", "wg", "show", WIREGUARD_NAME, "latest-handshakes").split()
            assert handshake and int(handshake[-1]) > 0, "WireGuard handshake did not finish"
            tap(wait_for("Проверить"))
            wait_for("WireGuard · сервер ответил")
            tap(wait_for("Отключить"))
            wait_for("Отключено")
            assert WIREGUARD_CLIENT not in adb("shell", "ip", "addr")
            print("WireGuard import, authenticated handshake, TCP, UDP, and shutdown passed", flush=True)
        finally:
            host("sudo", "ip", "link", "delete", WIREGUARD_NAME)


def main():
    minimum_api = "--minimum-api" in sys.argv
    with ThreadingHTTPServer(("127.0.0.1", 0), TestResponse) as fixture:
        threading.Thread(target=fixture.serve_forever, daemon=True).start()
        try:
            if minimum_api:
                adb("root")
                adb("wait-for-device")
                smoke_minimum_api(sys.argv[1], fixture.server_port)
            else:
                smoke(sys.argv[1], fixture.server_port)
                smoke_new_profiles(fixture.server_port)
                smoke_bye_dpi(fixture.server_port)
        finally:
            fixture.shutdown()
    if not minimum_api:
        smoke_wireguard()
        adb("shell", "am", "force-stop", PACKAGE)
        adb("shell", "input", "keyevent", "KEYCODE_HOME")
        adb("uninstall", PACKAGE)
        if len(sys.argv) > 4 and Path(sys.argv[3]).is_file():
            verify_upgrade(Path(sys.argv[3]), sys.argv[4], expect_success=True)
        verify_upgrade(Path(sys.argv[2]) if len(sys.argv) > 2 else None, sys.argv[1])


if __name__ == "__main__":
    try:
        main()
    except Exception:
        try:
            print("Failure screen:", visible(screen()), flush=True)
            for line in adb("shell", "dumpsys", "connectivity").splitlines():
                if re.search(r"Active default network|NetworkAgentInfo|NetworkInterface", line):
                    print(line[:400], flush=True)
            subprocess.run(["adb", "logcat", "-b", "crash", "-d", "-t", "100"], check=False, timeout=15)
        except Exception as diagnostic_error:
            print("Failure diagnostics unavailable:", diagnostic_error, flush=True)
        raise
