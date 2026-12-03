"""Install the APK on an Android emulator and verify the VPN lifecycle."""

import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

PACKAGE = "io.github.segiter.freeconnect"
WINDOW_DUMP = "/data/local/tmp/freeconnect-ui.xml"


def adb(*args):
    return subprocess.check_output(["adb", *args], text=True, timeout=45).strip()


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
                if node.get("text") == text:
                    return node
        time.sleep(2)
    raise AssertionError(f"Missing control or state {text}: {visible(nodes)}")


def smoke(apk):
    adb("install", "-r", apk)
    adb("shell", "input", "keyevent", "82")
    adb("shell", "am", "start", "-W", "-n", f"{PACKAGE}/.MainActivity")
    tap(wait_for("Автоматически"))
    tap(wait_for("ALT · Разбиение TCP"))

    for attempt in range(2):
        tap(wait_for("Включить"))
        wait_for("Подключено", allow_system_dialogs=True)
        tun = adb("shell", "ip", "addr", "show", "tun0")
        assert "198.18.0.1" in tun and "fd00:fc::1" in tun, tun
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
        print(f"VPN start and stop passed ({attempt + 1}/2)", flush=True)


if __name__ == "__main__":
    smoke(sys.argv[1])
