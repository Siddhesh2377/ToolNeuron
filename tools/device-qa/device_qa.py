#!/usr/bin/env python3
"""Portable ADB UI smoke and regression runner for ToolNeuron.

Host requirements: Python 3.8+ and adb on PATH. The runner is resolution and
Android-version independent (API 29+): it reads uiautomator nodes and taps the
centres it finds instead of hard-coding screen coordinates.

By default it uninstalls the app before installing the supplied APK so every run
starts from onboarding. Only use it on a QA device.
"""

from __future__ import annotations

import argparse
import csv
import datetime as _dt
import html
import json
import os
import re
import shlex
import shutil
import subprocess
import sys
import time
import traceback
import xml.etree.ElementTree as ET
from dataclasses import dataclass, field
from pathlib import Path
from typing import Callable, Iterable, Optional

PKG = "com.dark.tool_neuron"
DEFAULT_PIN = "739184"
PANIC_PIN = "135790"
CHANGE_PIN = "246801"
IMPORT_NAME = "tn_qa.gguf"
UI_PATH = "/sdcard/tn_qa_window.xml"

CRASH_PATTERNS = [
    r"FATAL EXCEPTION",
    r"Fatal signal \d+",
    r"ANR in com\.dark\.tool_neuron",
    r"am_anr.*com\.dark\.tool_neuron",
    r"Process: com\.dark\.tool_neuron.*has died",
    r"has died: .*com\.dark\.tool_neuron",
    r"Force finishing activity .*com\.dark\.tool_neuron",
]


class SetupError(RuntimeError):
    pass


class UiError(RuntimeError):
    pass


class UiNotFound(UiError):
    pass


class SkipTest(RuntimeError):
    pass


class BlockedTest(RuntimeError):
    pass


@dataclass
class Node:
    text: str
    desc: str
    cls: str
    clickable: bool
    enabled: bool
    checked: bool
    bounds: tuple[int, int, int, int]
    focused: bool = False
    parent_clickable: bool = False
    parent_enabled: bool = True
    parent_bounds: Optional[tuple[int, int, int, int]] = None

    @property
    def center(self) -> tuple[int, int]:
        return ((self.bounds[0] + self.bounds[2]) // 2, (self.bounds[1] + self.bounds[3]) // 2)

    @property
    def label(self) -> str:
        return self.text or self.desc


@dataclass
class CaseResult:
    id: str
    title: str
    status: str
    notes: str = ""
    duration_ms: int = 0
    screenshot: str = ""
    log: str = ""


@dataclass
class DeviceInfo:
    serial: str = ""
    model: str = ""
    manufacturer: str = ""
    release: str = ""
    sdk: str = ""
    abi: str = ""
    size: str = ""
    density: str = ""
    package_version: str = ""


class Adb:
    def __init__(self, serial: str, adb_bin: str = "adb"):
        self.serial = serial
        self.adb_bin = adb_bin

    def run(
        self,
        args: list[str],
        timeout: int = 60,
        binary: bool = False,
        check: bool = False,
    ):
        cmd = [self.adb_bin, "-s", self.serial] + args
        try:
            proc = subprocess.run(cmd, capture_output=True, timeout=timeout)
        except subprocess.TimeoutExpired as exc:
            if check:
                raise SetupError(f"adb timed out: {' '.join(cmd)}") from exc
            return b"" if binary else ""
        out = proc.stdout if binary else (proc.stdout + proc.stderr).decode("utf-8", "replace")
        if check and proc.returncode != 0:
            raise SetupError(f"adb failed ({proc.returncode}): {' '.join(cmd)}\n{out}")
        return out

    def shell(self, *args: str, timeout: int = 60) -> str:
        return self.run(["shell"] + [str(a) for a in args], timeout=timeout)

    def shell_cmd(self, command: str, timeout: int = 60) -> str:
        return self.run(["shell", command], timeout=timeout)

    def exec_out(self, *args: str, timeout: int = 60) -> bytes:
        return self.run(["exec-out"] + [str(a) for a in args], timeout=timeout, binary=True)

    def keyevent(self, code: str | int, wait: float = 0.3) -> None:
        self.shell("input", "keyevent", str(code))
        if wait:
            time.sleep(wait)

    def tap(self, x: int, y: int, wait: float = 0.45) -> None:
        self.shell("input", "tap", str(int(x)), str(int(y)))
        if wait:
            time.sleep(wait)

    def swipe(self, x1: int, y1: int, x2: int, y2: int, ms: int = 350, wait: float = 0.5) -> None:
        self.shell("input", "swipe", str(x1), str(y1), str(x2), str(y2), str(ms))
        if wait:
            time.sleep(wait)

    def prop(self, name: str) -> str:
        return self.shell("getprop", name).strip()

    def resumed(self) -> str:
        out = self.shell("dumpsys", "activity", "activities")
        m = re.search(r"topResumedActivity=ActivityRecord\{\S+ u\d+ ([^ }]+)", out)
        if not m:
            m = re.search(r"mResumedActivity: ActivityRecord\{\S+ u\d+ ([^ }]+)", out)
        return m.group(1) if m else ""

    def pid(self, package: str = PKG) -> str:
        return self.shell("pidof", package).strip()


class Ui:
    def __init__(self, adb: Adb, screen: tuple[int, int]):
        self.adb = adb
        self.width, self.height = screen
        self._last_texts: list[str] = []
        self._cache_nodes: Optional[list[Node]] = None
        self._cache_ts = 0.0

    def invalidate(self) -> None:
        self._cache_nodes = None
        self._cache_ts = 0.0

    def dump(self, retries: int = 4) -> list[Node]:
        now = time.time()
        if self._cache_nodes is not None and now - self._cache_ts < 0.35:
            return self._cache_nodes
        nodes = self._dump_uncached(retries)
        if nodes:
            self._cache_nodes = nodes
            self._cache_ts = time.time()
        return nodes

    def _dump_uncached(self, retries: int = 4) -> list[Node]:
        for _ in range(retries):
            self.adb.shell_cmd(
                f"rm -f {UI_PATH}; uiautomator dump {UI_PATH} >/dev/null 2>&1",
                timeout=30,
            )
            raw = self.adb.exec_out("cat", UI_PATH, timeout=20).decode("utf-8", "replace")
            start = raw.find("<?xml")
            if start < 0:
                start = raw.find("<hierarchy")
            if start < 0:
                time.sleep(0.4)
                continue
            try:
                root = ET.fromstring(raw[start:])
            except ET.ParseError:
                time.sleep(0.4)
                continue
            nodes: list[Node] = []
            parent_map = {c: p for p in root.iter() for c in p}
            for el in root.iter("node"):
                a = el.attrib
                m = re.match(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", a.get("bounds", ""))
                if not m:
                    continue
                bounds = tuple(int(v) for v in m.groups())
                p_click = False
                p_enabled = True
                p_bounds = None
                parent = parent_map.get(el)
                if parent is not None and parent.tag == "node":
                    pa = parent.attrib
                    p_click = pa.get("clickable") == "true"
                    p_enabled = pa.get("enabled", "true") == "true"
                    pm = re.match(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", pa.get("bounds", ""))
                    if pm:
                        p_bounds = tuple(int(v) for v in pm.groups())
                nodes.append(
                    Node(
                        text=a.get("text", "") or "",
                        desc=a.get("content-desc", "") or "",
                        cls=a.get("class", "") or "",
                        clickable=a.get("clickable") == "true",
                        enabled=a.get("enabled", "true") == "true",
                        checked=a.get("checked") == "true",
                        bounds=bounds,
                        focused=a.get("focused") == "true",
                        parent_clickable=p_click,
                        parent_enabled=p_enabled,
                        parent_bounds=p_bounds,
                    )
                )
            self._last_texts = [n.label for n in nodes if n.label]
            return nodes
        return []

    def texts(self) -> list[str]:
        self.dump()
        return list(self._last_texts)

    def find_nodes(
        self,
        substr: str,
        exact: bool = False,
        nodes: Optional[list[Node]] = None,
        case_sensitive: bool = False,
    ) -> list[Node]:
        if nodes is None:
            nodes = self.dump()
        needle = substr if case_sensitive else substr.lower()
        out: list[Node] = []
        for n in nodes:
            for value in (n.text, n.desc):
                if not value:
                    continue
                hay = value if case_sensitive else value.lower()
                if (hay == needle) if exact else (needle in hay):
                    out.append(n)
                    break
        return out

    def has_text(self, substr: str, exact: bool = False, nodes: Optional[list[Node]] = None) -> bool:
        return bool(self.find_nodes(substr, exact=exact, nodes=nodes))

    def wait_text(
        self,
        substr: str,
        timeout: float = 15.0,
        exact: bool = False,
        poll: float = 0.6,
    ) -> list[Node]:
        deadline = time.time() + timeout
        last: list[str] = []
        while time.time() < deadline:
            nodes = self.dump()
            hits = self.find_nodes(substr, exact=exact, nodes=nodes)
            if hits:
                return hits
            last = list(self._last_texts)
            time.sleep(poll)
        raise UiNotFound(f"Timed out waiting for {substr!r}; visible={last[:15]}")

    def wait_any(self, needles: Iterable[str], timeout: float = 15.0, poll: float = 0.6) -> str:
        deadline = time.time() + timeout
        last: list[str] = []
        while time.time() < deadline:
            nodes = self.dump()
            last = list(self._last_texts)
            for needle in needles:
                if self.find_nodes(needle, exact=False, nodes=nodes):
                    return needle
            time.sleep(poll)
        raise UiNotFound(f"Timed out waiting for any of {list(needles)}; visible={last[:15]}")

    def wait_resumed_not(self, prefix: str, timeout: float = 10.0) -> str:
        deadline = time.time() + timeout
        while time.time() < deadline:
            r = self.adb.resumed()
            if r and not r.startswith(prefix):
                return r
            time.sleep(0.4)
        return self.adb.resumed()

    def clickable_for(self, node: Node, nodes: list[Node]) -> Node:
        # Some Android versions (notably API 30) report zero bounds for Compose
        # text inside a clickable parent; fall back to the parent's geometry.
        area = (node.bounds[2] - node.bounds[0]) * (node.bounds[3] - node.bounds[1])
        if (area <= 0 or not node.clickable) and node.parent_clickable and node.parent_bounds:
            pb = node.parent_bounds
            parea = (pb[2] - pb[0]) * (pb[3] - pb[1])
            if parea > 0 and (area <= 0 or not node.clickable):
                # API 30 uiautomator clips the bottom-bar touch node to the
                # app frame's bottom edge, leaving a few pixels at the very
                # bottom. Shift into the real button area when that happens.
                if (pb[3] - pb[1]) < 40 and (self.height - 400) <= pb[3] < self.height:
                    delta = int((self.height - pb[3]) * 0.225)
                    pb = (pb[0], pb[1] + delta, pb[2], pb[3] + delta)
                return Node(
                    text="", desc="", cls="android.view.View",
                    clickable=True, enabled=node.parent_enabled, checked=False,
                    bounds=pb,
                )
        if area <= 0 and (not node.parent_bounds or node.parent_bounds == (0, 0, 0, 0)):
            # A bottom-pinned full-width action can be entirely outside the
            # API 30 uiautomator visible frame (zero bounds on text + parent).
            y = int(self.height * 0.915)
            return Node(
                text="", desc="", cls="android.view.View",
                clickable=True, enabled=node.enabled, checked=False,
                bounds=(self.width // 10, y - 20, self.width - self.width // 10, y + 20),
            )
        cx, cy = node.center
        cands = [
            n for n in nodes
            if n.clickable
            and n.bounds[0] <= cx <= n.bounds[2]
            and n.bounds[1] <= cy <= n.bounds[3]
        ]
        if not cands:
            return node
        cands.sort(key=lambda n: (n.bounds[2] - n.bounds[0]) * (n.bounds[3] - n.bounds[1]))
        return cands[0]

    def tap_node(self, node: Node, nodes: Optional[list[Node]] = None, wait: float = 0.45) -> None:
        if nodes is None:
            nodes = self.dump()
        target = self.clickable_for(node, nodes)
        self.adb.tap(*target.center, wait=wait)
        self.invalidate()

    def tap_text(
        self,
        substr: str,
        exact: bool = False,
        nth: int = 0,
        timeout: float = 15.0,
        wait: float = 0.6,
        node: Optional[Node] = None,
        nodes: Optional[list[Node]] = None,
    ) -> Node:
        if node is not None:
            self.tap_node(node, nodes=nodes, wait=wait)
            return node
        if nodes is None:
            hits = self.wait_text(substr, timeout=timeout, exact=exact)
            nodes = self.dump()
            hits = self.find_nodes(substr, exact=exact, nodes=nodes)
        else:
            hits = self.find_nodes(substr, exact=exact, nodes=nodes)
            if not hits:
                raise UiNotFound(f"Not found: {substr!r}")
        chosen = hits[min(nth, len(hits) - 1)]
        self.tap_node(chosen, nodes=nodes, wait=wait)
        return chosen

    def dismiss_keyboard(self) -> None:
        # Only press Back when the IME window is actually visible. Some test
        # IMEs report mInputShown=true without a visible window, and Back would
        # then dismiss the app dialog or navigate away.
        out = self.adb.shell_cmd("dumpsys window windows", timeout=20)
        blocks = re.findall(r"Window #\d+ Window\{[^}]*InputMethod\}:(.*?)(?=\n  Window #|\Z)", out, re.S)
        visible = any(
            ("isVisible=true" in b) or ("mHasSurface=true" in b and "mViewVisibility=0x8" not in b)
            for b in blocks
        )
        if visible:
            self.adb.keyevent(4, wait=0.6)

    def set_field(self, node: Node, text: str, raw: bool = False) -> None:
        self.adb.tap(*node.center, wait=0.55)
        time.sleep(0.35)
        payload = text if raw else text.replace(" ", "%s")
        parts = ["input keyevent KEYCODE_MOVE_END"]
        parts += ["input keyevent KEYCODE_DEL"] * 12
        if text:
            parts.append(f"input text {shlex.quote(payload)}")
        self.adb.shell_cmd("; ".join(parts), timeout=40)
        self.invalidate()
        time.sleep(0.45)
        self.dismiss_keyboard()

    def swipe_up(self, wait: float = 0.5) -> None:
        self.adb.swipe(self.width // 2, int(self.height * 0.78), self.width // 2, int(self.height * 0.28), 350, wait)

    def swipe_down(self, wait: float = 0.5) -> None:
        self.adb.swipe(self.width // 2, int(self.height * 0.30), self.width // 2, int(self.height * 0.78), 350, wait)

    def scroll_to_text(self, substr: str, exact: bool = True, max_swipes: int = 5, timeout: float = 6.0) -> Node:
        for _ in range(max_swipes):
            try:
                hits = self.wait_text(substr, timeout=min(timeout, 2.0), exact=exact)
                return hits[0]
            except UiNotFound:
                self.swipe_up()
        hits = self.wait_text(substr, timeout=timeout, exact=exact)
        return hits[0]

    def tap_digits(self, pin: str, wait: float = 0.18, submit: Optional[str] = None) -> None:
        nodes = self.dump()
        centers: dict[str, tuple[int, int]] = {}
        for d in set(str(pin)):
            hits = self.find_nodes(d, exact=True, nodes=nodes)
            if not hits:
                raise UiNotFound(f"Digit {d!r} not found")
            target = self.clickable_for(hits[0], nodes)
            centers[d] = target.center
        for d in str(pin):
            self.adb.tap(*centers[d], wait=wait)
        self.invalidate()
        if submit:
            self.tap_text(submit, exact=True, timeout=6, wait=0.5)


class DeviceQA:
    def __init__(
        self,
        adb: Adb,
        apk: Path,
        out_dir: Path,
        profile: str,
        fresh: bool,
        pin: str,
        panic_pin: str,
    ):
        self.adb = adb
        self.apk = apk
        self.out_dir = out_dir
        self.logs_dir = out_dir / "logs"
        self.shots_dir = out_dir / "shots"
        self.logs_dir.mkdir(parents=True, exist_ok=True)
        self.shots_dir.mkdir(parents=True, exist_ok=True)
        self.profile = profile
        self.fresh = fresh
        self.pin = pin
        self.panic_pin = panic_pin
        self.info = DeviceInfo(serial=adb.serial)
        self.ui = Ui(adb, (1080, 1920))
        self.results: list[CaseResult] = []
        self.started_at = _dt.datetime.now().isoformat(timespec="seconds")
        self._orig_rotation: tuple[str, str] = ("1", "0")
        self._plugin_installed = False

    # ── Setup / device control ───────────────────────────────────────────────

    def wait_for_device(self) -> None:
        self.adb.run(["wait-for-device"], timeout=60, check=True)
        deadline = time.time() + 120
        while time.time() < deadline:
            if self.adb.prop("sys.boot_completed") == "1":
                break
            time.sleep(1.0)
        else:
            raise SetupError("Device did not finish booting")
        # Wait for package manager to be ready; first boot can take longer.
        for _ in range(60):
            out = self.adb.shell("pm", "path", "android", timeout=20)
            if "package:" in out:
                break
            time.sleep(1.0)
        else:
            raise SetupError("Package manager not ready")

    def wake(self) -> None:
        self.adb.shell("input", "keyevent", "224")  # KEYCODE_WAKEUP
        self.adb.shell("wm", "dismiss-keyguard")
        time.sleep(0.2)

    def launch_app(self, wait: float = 2.8) -> str:
        self.wake()
        self.adb.shell(
            "monkey", "-p", PKG, "-c", "android.intent.category.LAUNCHER", "1",
            timeout=30,
        )
        time.sleep(wait)
        return self.adb.resumed()

    def read_device_info(self) -> None:
        self.info.model = self.adb.prop("ro.product.model")
        self.info.manufacturer = self.adb.prop("ro.product.manufacturer")
        self.info.release = self.adb.prop("ro.build.version.release")
        self.info.sdk = self.adb.prop("ro.build.version.sdk")
        self.info.abi = self.adb.prop("ro.product.cpu.abi")
        size_out = self.adb.shell("wm", "size")
        m = re.search(r"(\d+x\d+)", size_out)
        self.info.size = m.group(1) if m else "unknown"
        if m:
            w, h = (int(x) for x in m.group(1).split("x"))
            self.ui.width, self.ui.height = w, h
        self.info.density = self.adb.prop("ro.sf.lcd_density")
        ver = self.adb.shell("dumpsys", "package", PKG)
        vm = re.search(r"versionName=([^\s]+)", ver)
        vc = re.search(r"versionCode=(\d+)", ver)
        self.info.package_version = f"{vm.group(1) if vm else '?'} ({vc.group(1) if vc else '?'})"

    def install_apk(self) -> Optional[str]:
        if not self.apk.exists():
            raise SetupError(f"APK not found: {self.apk}")
        if self.fresh:
            self.adb.run(["uninstall", PKG], timeout=60, check=False)
        out = self.adb.run(["install", "-r", "-d", str(self.apk)], timeout=240)
        if "Success" in out:
            self.read_device_info()
            return None
        if "OLDER_SDK" in out or "Requires newer sdk version" in out or "minSdk" in out:
            return out.strip()
        raise SetupError(f"APK install failed: {out.strip()}")

    def handle_permission_dialogs(self, allow: bool = True) -> None:
        nodes = self.ui.dump()
        labels = ["Allow", "While using the app", "Only this time"] if allow else ["Don't allow", "Deny"]
        for label in labels:
            hits = self.ui.find_nodes(label, exact=True, nodes=nodes)
            if hits:
                self.ui.tap_node(hits[0], nodes=nodes, wait=0.7)
                return

    def enter_pin(self, pin: str, submit: str = "Unlock", wait_content: float = 4.5) -> list[str]:
        self.ui.wait_text("Enter your password", timeout=10)
        self.ui.tap_digits(pin, submit=submit)
        time.sleep(0.8)
        deadline = time.time() + wait_content
        while time.time() < deadline:
            ts = self.ui.texts()
            if not any("Enter your password" in t or "Unlock to continue" in t for t in ts):
                return ts
            time.sleep(0.5)
        return self.ui.texts()

    def is_locked(self, texts: Optional[list[str]] = None) -> bool:
        ts = texts if texts is not None else self.ui.texts()
        return any("Enter your password" in t or "Unlock to continue" in t for t in ts)

    def is_home(self, texts: Optional[list[str]] = None) -> bool:
        ts = texts if texts is not None else self.ui.texts()
        return "Open tools" in ts and "Send a message..." in ts

    def dismiss_system_anr(self) -> bool:
        ts = self.ui.texts()
        if not any("isn't responding" in t and ("Launcher" in t or "System UI" in t) for t in ts):
            return False
        for label in ("Wait", "Close app"):
            hits = self.ui.find_nodes(label, exact=True)
            if hits:
                self.ui.tap_text(label, exact=True, timeout=4, wait=1.5)
                return True
        return False

    def go_home(self) -> None:
        for _ in range(16):
            self.wake()
            if self.dismiss_system_anr():
                continue
            r = self.adb.resumed()
            if not r.startswith(PKG):
                if any(x in r for x in ("documentsui", "ResolverActivity", "permissioncontroller", "packageinstaller")):
                    self.adb.keyevent(4, wait=0.8)
                    continue
                self.launch_app(2.6)
                r = self.adb.resumed()
            if not r.startswith(PKG):
                continue
            ts = self.ui.texts()
            if self.is_locked(ts):
                self.enter_pin(self.pin)
                continue
            if self.is_home(ts):
                return
            if "Vault wiped" in ts:
                raise UiError("Unexpected Vault wiped screen")
            if "Import as…" in ts:
                self.adb.keyevent(4, wait=0.7)
                continue
            self.adb.keyevent(4, wait=0.7)
        raise UiError(f"Could not reach Home; resumed={self.adb.resumed()} texts={self.ui.texts()[:12]}")

    def open_drawer_item(self, item: str) -> None:
        self.go_home()
        nodes = self.ui.dump()
        menu = self.ui.find_nodes("Menu", exact=True, nodes=nodes)
        if menu:
            self.ui.tap_node(menu[0], nodes=nodes, wait=0.9)
            self.ui.wait_text(item, timeout=8, exact=True)
        self.ui.tap_text(item, exact=True, timeout=8, wait=0.9)

    def open_settings_section(self, section: str, wait_text: str) -> None:
        self.open_drawer_item("Settings")
        self.ui.wait_text("Chat & RAG", timeout=10)
        node = self.ui.scroll_to_text(section, exact=True, max_swipes=5)
        nodes = self.ui.dump()
        hits = self.ui.find_nodes(section, exact=True, nodes=nodes)
        self.ui.tap_node(hits[0] if hits else node, nodes=nodes, wait=1.0)
        self.ui.wait_text(wait_text, timeout=10)

    def ensure_onboarded(self) -> None:
        self.wake()
        ts = self.ui.texts()
        if self.is_locked(ts):
            self.enter_pin(self.pin)
            return
        if self.is_home(ts):
            return
        if "I understand" in ts or any("Agree and continue" in t for t in ts) or any("A few things to read first" in t for t in ts):
            self.onboard()
            return
        self.launch_app(2.8)
        ts = self.ui.texts()
        if "I understand" in ts or any("Agree and continue" in t for t in ts):
            self.onboard()
        elif self.is_locked(ts):
            self.enter_pin(self.pin)
        elif not self.is_home(ts):
            raise UiError(f"Unrecognised first screen: {ts[:12]}")

    def wait_for_terms(self, timeout: float = 20.0) -> None:
        deadline = time.time() + timeout
        last: list[str] = []
        while time.time() < deadline:
            ts = self.ui.texts()
            last = ts
            if self.dismiss_system_anr():
                continue
            if "I understand" in ts:
                self.ui.tap_text("I understand", exact=True, timeout=4, wait=0.9)
                continue
            if any("Agree and continue" in t for t in ts):
                return
            time.sleep(0.5)
        raise UiError(f"Terms/onboarding did not appear; visible={last[:12]}")

    def onboard(self) -> None:
        self.wake()
        # Rooted emulator images show a one-time root warning dialog before Terms.
        self.wait_for_terms()
        self.ui.tap_text("Agree and continue", exact=True, timeout=10, wait=1.3)
        self.ui.wait_text("Welcome", timeout=10)
        self.ui.tap_text("Continue", exact=True, timeout=10, wait=1.2)
        # Android 13+ may ask for notification permission around setup.
        deadline = time.time() + 6
        while time.time() < deadline:
            ts = self.ui.texts()
            if any("App password" in t for t in ts):
                break
            if any("Allow" in t for t in ts) and any("notification" in t.lower() for t in ts):
                self.handle_permission_dialogs(allow=True)
                time.sleep(0.8)
                continue
            time.sleep(0.4)
        self.ui.wait_text("App password", timeout=10)
        self.ui.tap_text("App password", exact=True, timeout=8, wait=1.3)
        self.ui.wait_text("Create a password", timeout=8)
        self.ui.tap_digits(self.pin)
        self.ui.tap_text("Next", exact=True, timeout=8, wait=1.0)
        self.ui.wait_text("Confirm your password", timeout=8)
        self.ui.tap_digits(self.pin)
        self.ui.tap_text("Confirm", exact=True, timeout=8, wait=1.5)
        self.ui.wait_text("Make it yours", timeout=10)
        self.ui.tap_text("Continue", exact=True, timeout=8, wait=1.2)
        self.ui.wait_text("Pick a pack", timeout=10)
        self.ui.tap_text("Skip for now", exact=True, timeout=8, wait=1.2)
        self.ui.wait_text("Smart document search", timeout=10)
        self.ui.tap_text("Done", exact=False, timeout=8, wait=1.8)
        self.ui.wait_text("Open tools", timeout=12)
        if not self.is_home():
            raise UiError(f"Onboarding did not land on Home: {self.ui.texts()[:12]}")

    def background_relaunch(self, home_wait: float = 0.8, pre_launch_delay: float = 0.0, launch_wait: float = 2.5) -> list[str]:
        self.adb.keyevent(3, wait=0.0)  # HOME
        time.sleep(home_wait)
        if pre_launch_delay:
            time.sleep(pre_launch_delay)
        self.adb.shell(
            "monkey", "-p", PKG, "-c", "android.intent.category.LAUNCHER", "1",
            timeout=30,
        )
        time.sleep(launch_wait)
        return self.ui.texts()

    # ── Runner plumbing ──────────────────────────────────────────────────────

    def run_case(
        self,
        case_id: str,
        title: str,
        fn: Callable[[], tuple[str, str]],
        *,
        allow_process_death: bool = False,
        online: bool = False,
    ) -> None:
        if online and self.profile != "full":
            self.results.append(CaseResult(case_id, title, "SKIP", "Online test skipped in core profile", 0))
            print(f"[SKIP] {case_id} {title}")
            return
        self.adb.shell("logcat", "-c", timeout=15)
        before_pid = self.adb.pid()
        t0 = time.time()
        status = "PASS"
        notes = ""
        severity = ""
        try:
            notes, severity = fn()
        except SkipTest as exc:
            status = "SKIP"
            notes = str(exc)
        except BlockedTest as exc:
            status = "BLOCKED"
            notes = str(exc)
        except UiError as exc:
            status = "FAIL"
            notes = str(exc)
        except Exception as exc:
            status = "FAIL"
            notes = f"{type(exc).__name__}: {exc}"
            notes += "\n" + traceback.format_exc(limit=3)
        duration_ms = int((time.time() - t0) * 1000)

        # Crash/ANR check on the log collected since just before the test.
        log = self.adb.shell("logcat", "-d", "-b", "all", "-v", "threadtime", timeout=40)
        excerpt = self.scan_crash(log)
        if excerpt and status not in ("SKIP", "BLOCKED"):
            if status == "PASS":
                status = "FAIL"
                severity = severity or "High"
                notes = (notes + " | CRASH/ANR in logcat").strip(" |")
            log_path = self.logs_dir / f"{case_id}.log"
            log_path.write_text(log, encoding="utf-8")
        else:
            log_path = None
        if not allow_process_death and status == "PASS" and before_pid:
            after_pid = self.adb.pid()
            if not after_pid:
                status = "FAIL"
                notes = "App process died during test"
                severity = severity or "Critical"
                after_pid = self.adb.pid()
        if status in ("FAIL", "BLOCKED"):
            try:
                shot = self.shots_dir / f"{case_id}.png"
                shot.write_bytes(self.adb.exec_out("screencap", "-p", timeout=30))
            except Exception:
                pass
        if status == "FAIL" and not log_path:
            log_path = self.logs_dir / f"{case_id}.log"
            log_path.write_text(log, encoding="utf-8")

        res = CaseResult(
            id=case_id,
            title=title,
            status=status,
            notes=notes if not severity else f"[{severity}] {notes}",
            duration_ms=duration_ms,
            screenshot=str(self.shots_dir / f"{case_id}.png") if status in ("FAIL", "BLOCKED") else "",
            log=str(log_path) if log_path else "",
        )
        self.results.append(res)
        print(f"[{status}] {case_id} {title}" + (f" :: {notes[:160]}" if notes else ""))

    def scan_crash(self, log: str) -> str:
        lines = log.splitlines()
        hits: list[int] = []
        for i, line in enumerate(lines):
            for pat in CRASH_PATTERNS:
                if re.search(pat, line):
                    ctx = "\n".join(lines[i:i + 4])
                    if "com.dark.tool_neuron" in line or "com.dark.tool_neuron" in ctx:
                        hits.append(i)
                        break
        if not hits:
            return ""
        start = max(0, min(hits) - 5)
        return "\n".join(lines[start:start + 120])

    # ── Individual tests ─────────────────────────────────────────────────────

    def t_onboarding(self) -> tuple[str, str]:
        self.onboard()
        return "Fresh install -> Terms -> Dev Notes -> app PIN setup -> theme -> skip packs/RAG -> Home", ""

    def t_lock_after_background(self) -> tuple[str, str]:
        self.go_home()
        ts = self.background_relaunch(home_wait=1.0)
        if not self.is_locked(ts):
            raise UiError(f"PIN lock not shown after background: {ts[:10]}")
        ts2 = self.enter_pin(self.pin)
        if not self.is_home(ts2):
            raise UiError(f"Correct PIN did not return to Home: {ts2[:10]}")
        return "Background -> relaunch -> PIN lock -> correct PIN unlocks Home", ""

    def t_fast_app_switch(self) -> tuple[str, str]:
        self.go_home()
        ts = self.background_relaunch(home_wait=0.2, launch_wait=2.5)
        if not self.is_locked(ts):
            raise UiError(f"PIN lock bypassed on 200ms HOME->relaunch: {ts[:10]}")
        ts2 = self.enter_pin(self.pin)
        if not self.is_home(ts2):
            raise UiError(f"Unlock after fast switch failed: {ts2[:10]}")
        return "HOME then relaunch after 200ms shows PIN lock; unlock returns Home", ""

    def t_about_terms_back(self) -> tuple[str, str]:
        self.open_settings_section("About", "Version")
        self.ui.tap_text("Terms of use", exact=True, timeout=8, wait=1.0)
        self.ui.wait_text("A few things to read first", timeout=10)
        back_hits = self.ui.find_nodes("Back", exact=True)
        self.adb.keyevent(4, wait=1.0)
        ts = self.ui.texts()
        if not any("About" in t for t in ts) or not any("Version" in t for t in ts):
            raise UiError(f"Hardware Back from Terms did not return to About: {ts[:10]}")
        return f"Terms opened from About; Back returned to About; back control present={bool(back_hits)}", ""

    def t_credits_rotation(self) -> tuple[str, str]:
        self.go_home()
        self.open_drawer_item("Credits")
        self.ui.wait_any(
            ["An offline AI", "CREATED BY", "Made with care.", "Tap anywhere to leave."],
            timeout=12,
        )
        orig_acc = self.adb.shell("settings", "get", "system", "accelerometer_rotation").strip() or "1"
        orig_rot = self.adb.shell("settings", "get", "system", "user_rotation").strip() or "0"
        try:
            self.adb.shell("settings", "put", "system", "accelerometer_rotation", "0")
            self.adb.shell("settings", "put", "system", "user_rotation", "1")
            time.sleep(1.2)
            if not self.adb.resumed().startswith(PKG):
                raise UiError(f"Left app during landscape rotation: {self.adb.resumed()}")
            self.adb.shell("settings", "put", "system", "user_rotation", "0")
            time.sleep(1.2)
            if not self.adb.resumed().startswith(PKG):
                raise UiError(f"Left app during portrait rotation: {self.adb.resumed()}")
            self.adb.keyevent(4, wait=1.0)
            ts = self.ui.texts()
            if not self.is_home(ts):
                raise UiError(f"Back after rotate did not return Home: resumed={self.adb.resumed()} texts={ts[:10]}")
            return "Credits rendered through landscape/portrait; Back returned to chat", ""
        finally:
            self.adb.shell("settings", "put", "system", "accelerometer_rotation", orig_acc)
            self.adb.shell("settings", "put", "system", "user_rotation", orig_rot)

    def _open_privacy(self) -> None:
        self.open_settings_section("Privacy", "App lock")
        self.ui.wait_text("Set panic PIN", timeout=8, exact=True)

    def t_panic_duplicate(self) -> tuple[str, str]:
        self._open_privacy()
        self.ui.tap_text("Set panic PIN", exact=True, timeout=8, wait=0.9)
        self.ui.wait_text("Pick a 6-digit PIN", timeout=8)
        self.ui.tap_digits(self.pin)
        self.ui.tap_text("Save", exact=True, timeout=6, wait=1.0)
        ts = self.ui.texts()
        if not any("different from your app lock PIN" in t for t in ts):
            raise UiError(f"Duplicate panic PIN was not rejected inline: {ts[:10]}")
        if "Set panic PIN" not in ts:
            raise UiError("Panic PIN dialog closed despite duplicate PIN")
        self.ui.tap_text("Cancel", exact=True, timeout=6, wait=0.8)
        ts2 = self.ui.texts()
        if "Set panic PIN" not in ts2:
            raise UiError(f"Privacy screen did not retain Set panic PIN: {ts2[:10]}")
        return "Real PIN 739184 rejected as panic PIN with inline error; dialog kept open", ""

    def t_panic_set_distinct(self) -> tuple[str, str]:
        # Stay on Privacy if the previous case left us there.
        if "Set panic PIN" not in self.ui.texts():
            self._open_privacy()
        self.ui.tap_text("Set panic PIN", exact=True, timeout=8, wait=0.9)
        self.ui.wait_text("Pick a 6-digit PIN", timeout=8)
        self.ui.tap_digits(self.panic_pin)
        self.ui.tap_text("Save", exact=True, timeout=6, wait=1.2)
        ts = self.ui.texts()
        if "Change panic PIN" not in ts or "Remove panic PIN" not in ts:
            raise UiError(f"Valid panic PIN not saved: {ts[:12]}")
        return "Distinct panic PIN 135790 accepted; Privacy shows Change/Remove panic PIN", ""

    def t_change_pin_confirm(self) -> tuple[str, str]:
        if "Change PIN" not in self.ui.texts():
            self._open_privacy()
        self.ui.tap_text("Change PIN", exact=True, timeout=8, wait=0.9)
        self.ui.wait_text("Enter a PIN of at least 6 digits.", timeout=8)
        self.ui.tap_digits(CHANGE_PIN)
        self.ui.tap_text("Next", exact=True, timeout=6, wait=0.9)
        ts = self.ui.texts()
        if not any("Re-enter your new PIN to confirm" in t for t in ts):
            raise UiError(f"Change PIN did not require confirmation: {ts[:8]}")
        self.ui.tap_text("Cancel", exact=True, timeout=6, wait=0.8)
        ts2 = self.ui.texts()
        if "Change PIN" not in ts2:
            raise UiError(f"Cancel returned to wrong screen: {ts2[:10]}")
        return "Change PIN showed re-entry confirmation step; Cancel left PIN unchanged", ""

    def t_real_pin_with_panic(self) -> tuple[str, str]:
        self.go_home()
        ts = self.background_relaunch(home_wait=0.8)
        if not self.is_locked(ts):
            raise UiError(f"Lock did not appear: {ts[:10]}")
        ts2 = self.enter_pin(self.pin)
        if not self.is_home(ts2):
            raise UiError(f"Real PIN failed while panic PIN armed: {ts2[:10]}")
        return "Real PIN 739184 still unlocked while panic PIN 135790 was armed", ""

    def t_hf_invalid_repo(self) -> tuple[str, str]:
        self.open_drawer_item("Store")
        self.ui.wait_text("Installed", timeout=10, exact=True)
        self.ui.tap_text("Settings", exact=True, timeout=8, wait=1.2)
        self.ui.wait_text("Device Information", timeout=8)
        add = self.ui.find_nodes("Add Repository")
        if not add:
            raise UiError("Add Repository button not found")
        self.ui.tap_node(add[0], wait=0.9)
        self.ui.wait_text("Add Repository", timeout=8, exact=True)
        nodes = self.ui.dump()
        edits = [n for n in nodes if n.cls.endswith("EditText")]
        if len(edits) < 2:
            raise UiError(f"Add Repository fields not found: {[n.label for n in nodes][:12]}")
        self.ui.set_field(edits[0], "BadRepo")
        nodes = self.ui.dump()
        edits = [n for n in nodes if n.cls.endswith("EditText")]
        if len(edits) < 2:
            raise UiError("Repository dialog closed while editing field 1")
        self.ui.set_field(edits[1], "not%sa%surl", raw=True)
        ts = self.ui.texts()
        if not any("Add Repository" in t for t in ts):
            raise UiError(f"Dialog closed while editing repository path: {ts[:8]}")
        self.ui.tap_text("Add", exact=True, timeout=6, wait=1.0)
        ts = self.ui.texts()
        if not any("Use a HuggingFace path" in t for t in ts):
            raise UiError(f"Invalid path validation missing: {ts[:10]}")
        self.ui.tap_text("Cancel", exact=True, timeout=6, wait=0.8)
        ts2 = self.ui.texts()
        if "BadRepo" in ts2:
            raise UiError("Invalid repository was added after error")
        return "Invalid path 'not a url' showed inline validation error; dialog stayed open; nothing added", ""

    def t_server_port(self) -> tuple[str, str]:
        self.open_drawer_item("Server")
        self.ui.wait_text("Configuration", timeout=10)
        nodes = self.ui.dump()
        edits = [n for n in nodes if n.cls.endswith("EditText")]
        if not edits:
            raise UiError("Port field not found")
        self.ui.set_field(edits[0], "abc")
        ts = self.ui.texts()
        if not any("Enter a port between 1024 and 65535" in t for t in ts):
            raise UiError(f"Port validation message missing: {ts[:12]}")
        nodes = self.ui.dump()
        label = self.ui.find_nodes("Enter a valid port", exact=True, nodes=nodes)
        if not label:
            raise UiError(f"Invalid-port Start label missing: {[n.label for n in nodes][:15]}")
        btn = self.ui.clickable_for(label[0], nodes)
        if btn.enabled:
            raise UiError("Start button remained enabled with invalid port")
        return "Typing abc cleared port, showed range validation, and disabled Start", ""

    def _open_storage(self) -> None:
        self.open_settings_section("Storage", "By category")

    def t_storage_voice_browse(self) -> tuple[str, str]:
        self._open_storage()
        self.ui.swipe_up(wait=0.8)
        ts = self.ui.texts()
        # Ensure we are looking at the category cards, not the hero only.
        for _ in range(3):
            if "Voice models" in ts or len(self.ui.find_nodes("Browse")) >= 3:
                break
            self.ui.swipe_up(wait=0.7)
            ts = self.ui.texts()
        browse = self.ui.find_nodes("Browse")
        if len(browse) < 3:
            raise UiError(f"Expected three Browse buttons (empty categories), found {len(browse)}")
        self.ui.tap_node(browse[2], wait=1.6)
        self.ui.wait_text("Store", timeout=10, exact=True)
        ts = self.ui.texts()
        if "built-in-stt" not in ts or "built-in-tts" not in ts:
            raise UiError(f"Voice Browse did not open filtered Store: {ts[-18:]}")
        if "Clear all" not in ts and not any("Advanced filters" in t for t in ts):
            raise UiError("Voice Browse did not apply a model filter")
        self.adb.keyevent(4, wait=1.0)
        self.ui.wait_any(["By category", "Chat models", "Vision models"], timeout=8)
        return "Voice Browse opened Store filtered to built-in-tts and built-in-stt", ""

    def t_storage_vision_browse(self) -> tuple[str, str]:
        ts_now = self.ui.texts()
        if not any(x in ts_now for x in ("By category", "Chat models", "Vision models")):
            self._open_storage()
        else:
            self.ui.swipe_up(wait=0.6)
        browse = self.ui.find_nodes("Browse")
        if len(browse) < 3:
            for _ in range(2):
                self.ui.swipe_up(wait=0.6)
                browse = self.ui.find_nodes("Browse")
                if len(browse) >= 3:
                    break
        if len(browse) < 2:
            raise UiError(f"Vision Browse button not found; browse count={len(browse)}")
        self.ui.tap_node(browse[1], wait=1.8)
        self.ui.wait_text("Store", timeout=10, exact=True)
        ts = self.ui.texts()
        joined = " ".join(ts)
        if "Qwen3-VL" not in joined and "VLM" not in joined:
            raise UiError(f"Vision Browse did not show VLM repos: {ts[-18:]}")
        if "Clear all" not in ts and not any("Advanced filters" in t for t in ts):
            raise UiError("Vision Browse did not apply a model filter")
        self.adb.keyevent(4, wait=1.0)
        self.ui.wait_any(["By category", "Chat models", "Vision models"], timeout=8)
        return "Vision Browse opened Store filtered to VLM repositories", ""

    def t_storage_cache_clean(self) -> tuple[str, str]:
        ts_now = self.ui.texts()
        if not any(x in ts_now for x in ("By category", "Chat models", "Vision models")):
            self._open_storage()
        for _ in range(4):
            ts = self.ui.texts()
            if "Clean" in ts:
                break
            self.ui.swipe_up(wait=0.6)
        hits = self.ui.find_nodes("Clean", exact=True)
        if not hits:
            raise UiError(f"Cache Clean action not found: {self.ui.texts()[:15]}")
        nodes = self.ui.dump()
        hits = self.ui.find_nodes("Clean", exact=True, nodes=nodes)
        self.ui.tap_node(hits[0], nodes=nodes, wait=1.0)
        ts = self.ui.texts()
        if not any(("Clear cache?" in t) or ("Free " in t) for t in ts):
            raise UiError(f"Cache Clean did not open confirmation: {ts[:10]}")
        confirm = self.ui.find_nodes("Delete cache", exact=True)
        if not confirm:
            raise UiError(f"Cache confirmation button missing: {ts[:10]}")
        nodes = self.ui.dump()
        confirm = self.ui.find_nodes("Delete cache", exact=True, nodes=nodes)
        self.ui.tap_node(confirm[0], nodes=nodes, wait=1.2)
        ts2 = self.ui.texts()
        if any("Clear cache?" in t for t in ts2):
            raise UiError("Cache confirmation dialog did not close")
        return "Cache Clean opened confirmation and cleared cache", ""

    def _push_import_file(self) -> None:
        fixture = self.out_dir / "import_fixture.gguf"
        fixture.write_bytes(b"test\n")
        self.adb.run(
            ["push", str(fixture), f"/sdcard/Download/{IMPORT_NAME}"],
            timeout=30,
        )

    def t_import_after_lock(self) -> tuple[str, str]:
        self._push_import_file()
        self.go_home()
        self.open_drawer_item("Store")
        self.ui.wait_text("Installed", timeout=10, exact=True)
        self.ui.tap_text("Installed", exact=True, timeout=8, wait=1.2)
        self.ui.wait_text("Import local model", timeout=10)
        self.ui.tap_text("Import local model", exact=True, timeout=8, wait=2.5)
        r = self.adb.resumed()
        if r.startswith(PKG):
            # Some Android versions open the picker slowly; wait briefly.
            time.sleep(2.0)
            r = self.adb.resumed()
        if r.startswith(PKG):
            ts = self.ui.texts()
            if not any(IMPORT_NAME in t for t in ts):
                raise SkipTest(f"Document picker did not open; resumed={r} texts={ts[:8]}")
        # Locate the file in the picker. API 33/35 documentsui often opens on
        # Recent with a closed roots drawer; open Show roots -> Downloads first.
        selected = False
        for attempt in range(5):
            nodes = self.ui.dump()
            hits = self.ui.find_nodes(IMPORT_NAME, exact=True, nodes=nodes)
            if not hits:
                hits = [
                    n for n in self.ui.find_nodes(IMPORT_NAME, nodes=nodes)
                    if not n.desc.lower().startswith("preview")
                ]
            if hits:
                target = self.ui.clickable_for(hits[0], nodes)
                use = target if target.bounds[2] > target.bounds[0] else hits[0]
                self.adb.tap(*use.center, wait=2.8)
                self.ui.invalidate()
                selected = True
                break
            roots = self.ui.find_nodes("Show roots", nodes=nodes)
            if roots and attempt == 0:
                self.ui.tap_node(roots[0], nodes=nodes, wait=1.0)
                continue
            dl = self.ui.find_nodes("Downloads", exact=True, nodes=nodes)
            if dl:
                # Prefer a clickable root/tab entry, not a breadcrumb label.
                target = self.ui.clickable_for(dl[-1], nodes)
                self.ui.tap_node(target, nodes=nodes, wait=1.3)
            elif roots:
                self.ui.tap_node(roots[0], nodes=nodes, wait=1.0)
            else:
                time.sleep(1.0)
        if not selected:
            for _ in range(2):
                if not self.adb.resumed().startswith(PKG):
                    self.adb.keyevent(4, wait=0.7)
            raise SkipTest(f"Could not locate {IMPORT_NAME} in document picker")
        time.sleep(1.2)
        # Some Android 11 DocumentsUI builds ignore touch taps on file rows
        # in headless emulators. Fall back to keyboard focus + Enter.
        if not self.adb.resumed().startswith(PKG):
            nodes = self.ui.dump()
            f_nodes = [
                n for n in self.ui.find_nodes(IMPORT_NAME, exact=True, nodes=nodes)
                if n.bounds[2] > n.bounds[0]
            ]
            if f_nodes:
                fx, fy = f_nodes[0].center
                for _ in range(16):
                    if self.adb.resumed().startswith(PKG):
                        break
                    nodes2 = self.ui.dump()
                    focus = [n for n in nodes2 if n.focused]
                    on_file = any(
                        n.bounds[0] <= fx <= n.bounds[2] and n.bounds[1] <= fy <= n.bounds[3]
                        for n in focus
                    )
                    if not on_file:
                        self.adb.keyevent(61, wait=0.25)
                    if on_file:
                        self.adb.keyevent(66, wait=2.8)
                        self.ui.invalidate()
                        break
        time.sleep(1.0)
        ts = self.ui.texts()
        if not self.is_locked(ts):
            # Some configurations clear the session before the picker's result;
            # wait a moment for the lock route.
            time.sleep(1.5)
            ts = self.ui.texts()
        if not self.is_locked(ts):
            raise UiError(f"Import return did not trigger PIN lock: resumed={self.adb.resumed()} texts={ts[:10]}")
        ts2 = self.enter_pin(self.pin)
        if not any("Import as…" in t for t in ts2) or not any(IMPORT_NAME in t for t in ts2):
            raise UiError(f"Pending import picker missing after unlock: {ts2[:12]}")
        self.adb.keyevent(4, wait=0.8)  # dismiss ModelImportTypePicker
        return "Picked file -> PIN lock -> unlock returned to Store with import type picker", ""

    def _ensure_plugins_open(self) -> list[Node]:
        self.go_home()
        self.open_drawer_item("Plugins")
        self.ui.wait_any(["Installed", "Store"], timeout=10)
        deadline = time.time() + 12
        while time.time() < deadline:
            ts = self.ui.texts()
            if any("Catalog" in t or "Could not load catalog" in t for t in ts):
                break
            if self.ui.find_nodes("Counter", exact=True) and self.ui.find_nodes("Install", exact=True):
                break
            time.sleep(0.8)
        ts = self.ui.texts()
        if any("Could not load catalog" in t for t in ts) or not self.ui.find_nodes("Install", exact=True):
            raise SkipTest(f"Plugin catalog unavailable/offline: {ts[:10]}")
        if self.ui.find_nodes("Counter", exact=True):
            return self.ui.dump()
        raise SkipTest(f"Counter plugin not listed in catalog: {ts[:12]}")

    def _install_button_for(self, plugin_name: str) -> tuple[Node, Node, list[Node]]:
        nodes = self.ui.dump()
        plugin_nodes = self.ui.find_nodes(plugin_name, exact=True, nodes=nodes)
        installs = self.ui.find_nodes("Install", exact=True, nodes=nodes)
        if not plugin_nodes or not installs:
            raise UiError(f"Install row for {plugin_name} not found")
        py = plugin_nodes[0].center[1]
        below = [n for n in installs if n.center[1] > py]
        if not below:
            raise UiError(f"No Install button below {plugin_name}")
        install = min(below, key=lambda n: n.center[1] - py)
        return plugin_nodes[0], install, nodes

    def t_plugin_duplicate_install(self) -> tuple[str, str]:
        nodes = self._ensure_plugins_open()
        _, install, nodes = self._install_button_for("Counter")
        target = self.ui.clickable_for(install, nodes)
        x, y = target.center
        self.adb.shell_cmd(f"for i in 1 2 3 4 5 6; do input tap {x} {y}; done", timeout=30)
        self.ui.invalidate()
        deadline = time.time() + 20
        while time.time() < deadline:
            ts = self.ui.texts()
            if any(t.startswith("Installed (") and t != "Installed (0)" for t in ts):
                break
            if any("Install failed" in t for t in ts):
                break
            time.sleep(1.0)
        if "PluginContainerActivity" in self.adb.resumed():
            self.adb.keyevent(4, wait=1.2)
            if "PluginContainerActivity" in self.adb.resumed():
                try:
                    self.ui.tap_text("Back to host", exact=True, timeout=4, wait=1.0)
                except UiError:
                    pass
        # Go to Installed tab and verify one copy, no staging error.
        if self.ui.find_nodes("Installed", exact=False):
            self.ui.tap_text("Installed", exact=False, timeout=8, wait=1.2)
        ts2 = self.ui.texts()
        joined = " ".join(ts2)
        if "Counter" not in joined or not any("Installed (" in t for t in ts2):
            raise UiError(f"Counter not installed after rapid taps: {ts2[:15]}")
        if "/data/user" in joined or "staging" in joined or "Install failed" in joined:
            raise UiError(f"Raw install/path error shown: {ts2[:20]}")
        m = re.search(r"Installed \((\d+)\)", joined)
        count = int(m.group(1)) if m else -1
        if count != 1:
            raise UiError(f"Expected exactly 1 installed plugin, got {count}: {ts2[:12]}")
        self._plugin_installed = True
        return "Six rapid Install taps created exactly one plugin; no staging/path error", ""

    def t_plugin_uninstall_confirm(self) -> tuple[str, str]:
        if not self._plugin_installed:
            raise SkipTest("Plugin was not installed earlier (catalog unavailable)")
        if "Uninstall" not in self.ui.texts():
            self.ui.tap_text("Installed", exact=False, timeout=8, wait=1.0)
        self.ui.wait_text("Uninstall", timeout=8, exact=True)
        self.ui.tap_text("Uninstall", exact=True, timeout=8, wait=0.9)
        ts = self.ui.texts()
        if not any("Uninstall Counter?" in t for t in ts):
            raise UiError(f"Uninstall confirmation dialog missing: {ts[:10]}")
        if not any("permanently" in t or "cannot be undone" in t.lower() for t in ts):
            raise UiError(f"Uninstall confirmation lacks data-loss warning: {ts[:10]}")
        self.ui.tap_text("Cancel", exact=True, timeout=6, wait=0.8)
        ts2 = self.ui.texts()
        if "Uninstall" not in ts2:
            raise UiError(f"Cancel closed/uninstalled plugin: {ts2[:12]}")
        return "Uninstall showed confirmation warning; Cancel kept Counter installed", ""

    def t_plugin_lock_bypass(self) -> tuple[str, str]:
        if not self._plugin_installed:
            raise SkipTest("Plugin was not installed earlier (catalog unavailable)")
        if "Uninstall" not in self.ui.texts():
            self.ui.tap_text("Installed", exact=False, timeout=8, wait=1.0)
        ts = self.ui.texts()
        open_label = "Resume" if "Resume" in ts else "Open"
        self.ui.wait_text(open_label, timeout=8, exact=True)
        self.ui.tap_text(open_label, exact=True, timeout=8, wait=1.8)
        r = self.adb.resumed()
        if "PluginContainerActivity" not in r:
            # allow a short transition
            time.sleep(1.0)
            r = self.adb.resumed()
        if "PluginContainerActivity" not in r:
            raise UiError(f"Plugin container did not open: resumed={r} texts={self.ui.texts()[:8]}")
        self.adb.keyevent(3, wait=0.7)
        time.sleep(0.8)
        self.adb.shell("monkey", "-p", PKG, "-c", "android.intent.category.LAUNCHER", "1", timeout=30)
        time.sleep(2.5)
        ts = self.ui.texts()
        r2 = self.adb.resumed()
        if "PluginContainerActivity" in r2 or not self.is_locked(ts):
            raise UiError(f"Plugin container bypassed app lock: resumed={r2} texts={ts[:10]}")
        ts2 = self.enter_pin(self.pin)
        if "PluginContainerActivity" in self.adb.resumed():
            raise UiError("Plugin container became active after unlock")
        return "Backgrounding plugin container + relaunch enforced PIN; unlock left container closed", ""

    def t_image_runtime(self) -> tuple[str, str]:
        self.go_home()
        self.open_drawer_item("Images")
        self.ui.wait_any(["Runtime —", "Runtime -"], timeout=12)
        ts = self.ui.texts()
        first = next((t for t in ts if "Runtime" in t), "")
        if "not downloaded" in first.lower():
            self.ui.tap_text("Download runtime", exact=True, timeout=8, wait=1.0)
        deadline = time.time() + 90
        last_ts: list[str] = ts
        while time.time() < deadline:
            time.sleep(2.5)
            last_ts = self.ui.texts()
            if any("Runtime — ready" in t for t in last_ts):
                return "Image runtime downloaded and initialised (Runtime — ready)", ""
            if any("Runtime — failed" in t for t in last_ts):
                if any("Retry initialization" in t for t in last_ts):
                    return "Image runtime failed cleanly with Retry on this ABI (expected on x86_64)", ""
                raise UiError(f"Runtime failed without retry control: {last_ts[:10]}")
            if any("Could not" in t or "failed" in t.lower() for t in last_ts) and not any("Runtime —" in t for t in last_ts):
                raise SkipTest(f"Runtime download unavailable (network?): {last_ts[:8]}")
        if any("Runtime — initializing" in t for t in last_ts):
            raise UiError(f"Runtime stuck at initializing: {last_ts[:8]}")
        raise SkipTest(f"Runtime download did not finish in 90s: {last_ts[:8]}")

    def t_panic_wipe_cleanup(self) -> tuple[str, str]:
        self.go_home()
        ts = self.background_relaunch(home_wait=0.8)
        if not self.is_locked(ts):
            raise UiError(f"Lock screen did not appear before panic entry: {ts[:8]}")
        self.ui.tap_digits(self.panic_pin, submit="Unlock")
        time.sleep(2.2)
        ts = self.ui.texts()
        if not any("Vault wiped" in t for t in ts):
            raise UiError(f"Panic PIN did not show Vault wiped: {ts[:8]}")
        # Inspect storage where run-as is available (debug APK).
        leftover = ""
        out = self.adb.shell_cmd(f"run-as {PKG} sh -c 'ls files/plugins 2>/dev/null'")
        if "package not debuggable" not in out.lower() and "unknown" not in out.lower():
            leftover = out.strip()
            if leftover:
                raise UiError(f"Plugin artifacts remain after panic wipe: {leftover[:200]}")
        self.adb.shell_cmd(f"rm -f /sdcard/Download/{IMPORT_NAME}")
        return f"Panic PIN showed Vault wiped; leftover plugin artifacts={leftover!r}", ""

    def t_panic_relaunch(self) -> tuple[str, str]:
        ts = self.ui.texts()
        if any("Restart" in t for t in ts):
            self.ui.tap_text("Restart", exact=True, timeout=6, wait=1.5)
        time.sleep(1.0)
        self.launch_app(2.0)
        try:
            self.wait_for_terms(timeout=20)
        except UiError:
            ts = self.ui.texts()
            raise UiError(
                f"After wipe relaunch did not show fresh onboarding: resumed={self.adb.resumed()} texts={ts[:10]}"
            )
        return "Relaunch after panic wipe opens fresh Terms/onboarding with no old PIN", ""

    # ── Suite / reports ──────────────────────────────────────────────────────

    def run(self) -> int:
        self.wait_for_device()
        self.read_device_info()
        print(
            f"Device: {self.info.manufacturer} {self.info.model} "
            f"Android {self.info.release} (API {self.info.sdk}) {self.info.abi} {self.info.size}"
        )
        install_error = self.install_apk()
        if install_error:
            res = CaseResult(
                id="COMPAT-01",
                title="APK is installable on this Android version",
                status="BLOCKED",
                notes=install_error,
                duration_ms=0,
            )
            self.results.append(res)
            print(f"[BLOCKED] COMPAT-01 {install_error}")
            self.write_reports()
            return 2
        self.read_device_info()
        print(f"Installed {PKG} version {self.info.package_version}")

        self.launch_app(3.0)
        # On fresh install the app must be on Terms; wait up to 15s for cold start.
        try:
            self.wait_for_terms(timeout=15)
        except UiError:
            pass
        self.run_case("ONBOARD-01", "Fresh install onboarding completes to Home", self.t_onboarding)
        self.run_case("AUTH-01", "Backgrounding app shows PIN lock and correct PIN unlocks", self.t_lock_after_background)
        self.run_case("AUTH-07", "Fast HOME -> relaunch within 200ms enforces PIN lock", self.t_fast_app_switch)
        self.run_case("ABOUT-01", "Terms opened from About returns to About with Back", self.t_about_terms_back)
        self.run_case("CREDITS-01", "Credits survives rotation and Back returns to chat", self.t_credits_rotation)
        self.run_case("PRIV-02", "Set panic PIN rejects the real app PIN", self.t_panic_duplicate)
        self.run_case("PRIV-02B", "Set distinct panic PIN succeeds", self.t_panic_set_distinct)
        self.run_case("PRIV-07", "Change PIN requires re-entry confirmation", self.t_change_pin_confirm)
        self.run_case("AUTH-09", "Real PIN unlocks while panic PIN is armed", self.t_real_pin_with_panic)
        self.run_case("HF-04", "Add Repository rejects invalid path with inline error", self.t_hf_invalid_repo)
        self.run_case("SRV-02", "Invalid port disables Start with validation message", self.t_server_port)
        self.run_case("STOR-05", "Voice models Browse opens Store filtered to voice repos", self.t_storage_voice_browse)
        self.run_case("STOR-04", "Vision models Browse opens Store filtered to VLM repos", self.t_storage_vision_browse)
        self.run_case("STOR-02", "Cache Clean opens confirmation and clears cache", self.t_storage_cache_clean)
        self.run_case("IMPORT-01", "Pending local import survives lock/unlock", self.t_import_after_lock)
        self.run_case("PLUG-05", "Rapid Install taps create one plugin with no path error", self.t_plugin_duplicate_install, online=True)
        self.run_case("PLUG-08", "Plugin Uninstall requires confirmation", self.t_plugin_uninstall_confirm, online=True)
        self.run_case("PLUG-04", "Backgrounded plugin container re-locks the app", self.t_plugin_lock_bypass, online=True)
        self.run_case("IMG-01", "Image runtime download resolves to ready or clean failure", self.t_image_runtime, online=True)
        self.run_case("PANIC-04", "Panic wipe removes plugin artifacts and shows Vault wiped", self.t_panic_wipe_cleanup)
        self.run_case("PANIC-03", "Relaunch after panic wipe starts fresh onboarding", self.t_panic_relaunch, allow_process_death=True)

        self.write_reports()
        failed = [r for r in self.results if r.status in ("FAIL",)]
        if failed:
            return 1
        return 0

    def write_reports(self) -> None:
        finished = _dt.datetime.now().isoformat(timespec="seconds")
        statuses = [r.status for r in self.results]
        summary = {
            "total": len(self.results),
            "pass": statuses.count("PASS"),
            "fail": statuses.count("FAIL"),
            "skip": statuses.count("SKIP"),
            "blocked": statuses.count("BLOCKED"),
        }
        payload = {
            "device": self.info.__dict__,
            "apk": str(self.apk),
            "profile": self.profile,
            "started_at": self.started_at,
            "finished_at": finished,
            "summary": summary,
            "results": [r.__dict__ for r in self.results],
        }
        (self.out_dir / "results.json").write_text(json.dumps(payload, indent=2), encoding="utf-8")

        with (self.out_dir / "results.csv").open("w", newline="", encoding="utf-8") as f:
            w = csv.writer(f)
            w.writerow(["id", "title", "status", "duration_ms", "notes", "screenshot", "log"])
            for r in self.results:
                w.writerow([r.id, r.title, r.status, r.duration_ms, r.notes, r.screenshot, r.log])

        md = [
            f"# ToolNeuron device QA — Android {self.info.release} (API {self.info.sdk})",
            "",
            f"- Device: {self.info.manufacturer} {self.info.model} ({self.info.abi}, {self.info.size})",
            f"- Serial: `{self.info.serial}`",
            f"- APK: `{self.apk.name}` version {self.info.package_version}",
            f"- Profile: {self.profile}",
            f"- Summary: {summary['pass']} PASS, {summary['fail']} FAIL, "
            f"{summary['skip']} SKIP, {summary['blocked']} BLOCKED",
            "",
            "| ID | Status | Test | Notes |",
            "|---|---|---|---|",
        ]
        for r in self.results:
            note = r.notes.replace("\n", " ").replace("|", "\\|")[:240]
            md.append(f"| {r.id} | {r.status} | {r.title} | {note} |")
        (self.out_dir / "report.md").write_text("\n".join(md) + "\n", encoding="utf-8")

        rows = "\n".join(
            f"<tr class=\"{html.escape(r.status.lower())}\"><td>{html.escape(r.id)}</td>"
            f"<td>{html.escape(r.status)}</td><td>{html.escape(r.title)}</td>"
            f"<td>{html.escape(r.notes)}</td><td>{r.duration_ms} ms</td></tr>"
            for r in self.results
        )
        html_doc = f"""<!doctype html><html><head><meta charset="utf-8">
<title>ToolNeuron QA — {html.escape(self.info.model)} API {html.escape(self.info.sdk)}</title>
<style>
body{{font-family:system-ui,sans-serif;margin:24px;color:#111}}
h1{{font-size:22px}} .meta{{background:#f3f4f6;padding:12px;border-radius:8px;line-height:1.6}}
table{{border-collapse:collapse;width:100%;margin-top:18px}} td,th{{border:1px solid #d1d5db;padding:7px 9px;vertical-align:top}}
th{{background:#1f4e78;color:#fff;text-align:left}} .pass{{background:#dcfce7}} .fail{{background:#fee2e2}}
.skip,.blocked{{background:#fef3c7}} code{{background:#f3f4f6;padding:1px 4px;border-radius:4px}}
</style></head><body>
<h1>ToolNeuron Device QA</h1>
<div class="meta">
<b>Device:</b> {html.escape(self.info.manufacturer)} {html.escape(self.info.model)} —
Android {html.escape(self.info.release)} (API {html.escape(self.info.sdk)}), {html.escape(self.info.abi)}, {html.escape(self.info.size)}<br>
<b>Serial:</b> <code>{html.escape(self.info.serial)}</code><br>
<b>APK:</b> <code>{html.escape(str(self.apk))}</code> — version {html.escape(self.info.package_version)}<br>
<b>Summary:</b> {summary['pass']} PASS, {summary['fail']} FAIL, {summary['skip']} SKIP, {summary['blocked']} BLOCKED<br>
<b>Finished:</b> {html.escape(finished)}
</div>
<table><thead><tr><th>ID</th><th>Status</th><th>Title</th><th>Notes</th><th>Duration</th></tr></thead>
<tbody>{rows}</tbody></table></body></html>"""
        (self.out_dir / "report.html").write_text(html_doc, encoding="utf-8")

        self._write_xlsx(payload)

        print(
            f"Summary: {summary['total']} cases, {summary['pass']} PASS, {summary['fail']} FAIL, "
            f"{summary['skip']} SKIP, {summary['blocked']} BLOCKED"
        )
        print(f"Reports: {self.out_dir}")

    def _write_xlsx(self, payload: dict) -> None:
        try:
            from openpyxl import Workbook  # type: ignore
            from openpyxl.styles import Alignment, Font, PatternFill
        except Exception:
            return
        wb = Workbook()
        ws = wb.active
        ws.title = "Device QA"
        info = self.info
        ws.append(["ToolNeuron Device QA", None, None, None, None, None])
        ws["A1"].font = Font(bold=True, size=13)
        ws.append(["Device", f"{info.manufacturer} {info.model} — Android {info.release} (API {info.sdk}), {info.abi}, {info.size}"])
        ws.append(["Serial", info.serial])
        ws.append(["APK", f"{self.apk.name} — version {info.package_version}"])
        ws.append(["Profile", self.profile])
        s = payload["summary"]
        ws.append(["Summary", f"{s['total']} cases — {s['pass']} PASS, {s['fail']} FAIL, {s['skip']} SKIP, {s['blocked']} BLOCKED"])
        for row in ws.iter_rows(min_row=2, max_row=6):
            row[0].font = Font(bold=True)
        ws.append([])
        hdr = ["ID", "Status", "Title", "Notes", "Duration (ms)", "Screenshot", "Log"]
        ws.append(hdr)
        hrow = ws.max_row
        fill = PatternFill("solid", fgColor="1F4E78")
        for c in range(1, len(hdr) + 1):
            cell = ws.cell(hrow, c)
            cell.font = Font(bold=True, color="FFFFFF")
            cell.fill = fill
            cell.alignment = Alignment(horizontal="center")
        for r in self.results:
            ws.append([r.id, r.status, r.title, r.notes, r.duration_ms, r.screenshot, r.log])
            sr = ws.max_row
            color = {"PASS": "C6EFCE", "FAIL": "FFC7CE", "SKIP": "FFEB9C", "BLOCKED": "FFEB9C"}.get(r.status, "FFFFFF")
            ws.cell(sr, 2).fill = PatternFill("solid", fgColor=color)
            ws.cell(sr, 2).font = Font(bold=True)
            ws.cell(sr, 4).alignment = Alignment(wrap_text=True, vertical="top")
        for col, width in zip("ABCDEFG", [16, 11, 52, 95, 14, 32, 32]):
            ws.column_dimensions[col].width = width
        ws.freeze_panes = f"A{hrow + 1}"
        ws.auto_filter.ref = f"A{hrow}:G{ws.max_row}"
        wb.save(self.out_dir / "report.xlsx")


def discover_device(adb_bin: str) -> str:
    proc = subprocess.run([adb_bin, "devices"], capture_output=True, text=True, timeout=30)
    serials = []
    for line in proc.stdout.splitlines()[1:]:
        parts = line.split()
        if len(parts) >= 2 and parts[1] == "device":
            serials.append(parts[0])
    if not serials:
        raise SetupError("No online adb device found. Connect a device or pass --serial.")
    if len(serials) > 1:
        raise SetupError(
            "Multiple adb devices online:\n  " + "\n  ".join(serials)
            + "\nPass --serial <id> to choose one."
        )
    return serials[0]


def main(argv: Optional[list[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="ToolNeuron portable ADB QA runner")
    parser.add_argument("--serial", help="adb device serial (auto-detected when exactly one device is online)")
    parser.add_argument("--apk", default="app/build/outputs/apk/debug/app-debug.apk", help="APK to install")
    parser.add_argument("--output-dir", default="qa-results", help="Directory for reports/logs/screenshots")
    parser.add_argument("--profile", choices=["core", "full"], default="full", help="core skips online plugin/runtime tests")
    parser.add_argument("--keep-data", action="store_true", help="Do not uninstall the app before installing (non-destructive install)")
    parser.add_argument("--pin", default=DEFAULT_PIN, help="6-digit test PIN created during onboarding")
    parser.add_argument("--panic-pin", default=PANIC_PIN, help="6-digit panic PIN set and used at the end")
    parser.add_argument("--adb", default=shutil.which("adb") or "adb", help="adb executable")
    args = parser.parse_args(argv)

    apk = Path(args.apk).resolve()
    out_dir = Path(args.output_dir).resolve()
    try:
        serial = args.serial or discover_device(args.adb)
        adb = Adb(serial, adb_bin=args.adb)
        qa = DeviceQA(
            adb=adb,
            apk=apk,
            out_dir=out_dir,
            profile=args.profile,
            fresh=not args.keep_data,
            pin=args.pin,
            panic_pin=args.panic_pin,
        )
        code = qa.run()
        return code
    except SetupError as exc:
        print(f"SETUP ERROR: {exc}", file=sys.stderr)
        return 2
    except KeyboardInterrupt:
        print("Interrupted", file=sys.stderr)
        return 130


if __name__ == "__main__":
    sys.exit(main())
