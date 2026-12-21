#!/usr/bin/env python3
"""Prove the exact stable and preview APKs coexist on a disposable emulator."""
import argparse
import hashlib
import json
import os
import re
import secrets
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET
from pathlib import Path

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "retained-upgrade"))
from identity import extract

STABLE = "com.openmind.harness"
PREVIEW = STABLE + ".preview"
STABLE_LABEL = "OpenMind Harness"
PREVIEW_LABEL = STABLE_LABEL + " Beta"
SHA256 = re.compile(r"[a-f0-9]{64}")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def validate_artifacts(stable, preview, stable_sha, preview_sha, stable_signer, preview_signer):
    require(stable["package"] == STABLE and preview["package"] == PREVIEW,
            "expected the original app ID and the distinct preview app ID")
    require(stable["sha256"] == stable_sha and preview["sha256"] == preview_sha
            and stable_sha != preview_sha, "APK bytes differ from the caller's exact expected pair")
    require(stable["signer"] == stable_signer, "unexpected stable signer")
    require(preview["signer"] == preview_signer, "unexpected preview signer")
    require(not preview["debuggable"], "preview must not enable debug transport or capabilities")


def validate_install_identity(apk, installed):
    package = apk["package"]
    require(installed["sha256"] == apk["sha256"] and installed["package"] == package,
            "installed base APK is not the exact expected artifact")
    require(installed["uid"] >= 10000 and installed["dataDir"] in
            ("/data/user/0/" + package, "/data/data/" + package), "unexpected app storage identity")


def visible_text(node, label):
    # Native Material buttons in public Alpha expose uppercase accessibility
    # captions; use whole-label matching, never substrings or editor values.
    return node.get("text", "").casefold() == label.casefold()


def launcher_component(pkg, resolution):
    components = [line.strip() for line in resolution.splitlines()
                  if re.fullmatch(r"[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+", line.strip())]
    expected = {pkg + "/com.openmind.harness.MainActivity"}
    if pkg == STABLE:
        expected.add(pkg + "/.MainActivity")
    require(len(components) == 1 and components[0] in expected,
            "Android did not resolve the expected launcher component for " + pkg)
    return components[0]


def hash_file(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def trusted_metadata(apk, tools, expected_label):
    info = extract(apk, tools)
    badging = subprocess.check_output([str(tools / "aapt"), "dump", "badging", str(apk)], text=True)
    labels = re.findall(r"^application-label(?:-[^:]+)?:'([^']*)'$", badging, re.M)
    require(labels and set(labels) == {expected_label}, "unexpected launcher label")
    require("launchable-activity: name='com.openmind.harness.MainActivity'" in badging,
            "unexpected launcher activity")
    manifest = subprocess.check_output(
        [str(tools / "aapt"), "dump", "xmltree", str(apk), "AndroidManifest.xml"], text=True)
    require(not re.search(r"\bandroid:(?:sharedUserId|authorities)\(", manifest),
            "shared UID or content authority is not part of this acceptance path")
    if info["package"] == PREVIEW:
        require("com.termux" in manifest and "android.intent.action.VIEW" not in manifest,
                "preview must preserve explicit Termux visibility without taking over a deep link")
        require('android:allowBackup' in manifest and re.search(
            r'android:allowBackup\(0x[0-9a-f]+\)=\(type 0x12\)0x0\b', manifest),
            "preview must keep backup disabled")
    return info


class Device:
    def __init__(self, profile):
        devices = subprocess.check_output(["adb", "devices"], text=True).splitlines()[1:]
        devices = [line.split() for line in devices if line.strip()]
        require(len(devices) == 1 and len(devices[0]) == 2 and devices[0][1] == "device"
                and re.fullmatch(r"emulator-\d+", devices[0][0]), "connect only a single disposable emulator")
        self.serial = devices[0][0]
        self.dump_path = "/data/local/tmp/omh-preview-" + secrets.token_hex(8) + ".xml"
        require(self.shell("getprop", "ro.kernel.qemu") == "1"
                and self.shell("getprop", "ro.build.version.sdk") == "34"
                and self.shell("am", "get-current-user") == "0",
                "use a clean API 34 emulator as user 0")
        require(not self.shell("pm", "list", "packages", "-3", "--user", "0"),
                "use a clean emulator with no preexisting user apps")
        width, density = ("540x960", "240") if profile == "phone" else ("1280x800", "160")
        self.shell("wm", "size", width)
        self.shell("wm", "density", density)
        require(self.shell("wm", "size").split()[-1] == width and
                self.shell("wm", "density").split()[-1] == density, "emulator geometry did not change")
        for scale in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
            self.shell("settings", "put", "global", scale, "0")
        self.shell("input", "keyevent", "KEYCODE_WAKEUP")
        self.shell("wm", "dismiss-keyguard")

    def adb(self, *args, raw=False):
        try:
            out = subprocess.check_output(["adb", "-s", self.serial, *args],
                                          stderr=subprocess.DEVNULL, timeout=60)
        except subprocess.SubprocessError:
            raise subprocess.SubprocessError("ADB fixture step failed: " + args[0]) from None
        return out if raw else out.decode().strip()

    def shell(self, *args):
        return self.adb("shell", *args)

    def launch(self, pkg):
        # Resolve the installed launcher first, then start its exact component.
        # am -W may omit its informational Activity line; verify actual native
        # workspace visibility in the intended app's UI instead of parsing it.
        route = ("-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER")
        resolved = self.shell("cmd", "package", "resolve-activity", "--brief", "--user", "0", *route, "-p", pkg)
        component = launcher_component(pkg, resolved)
        self.shell("am", "force-stop", pkg)
        result = self.shell("am", "start", "-W", "--user", "0", *route, "-n", component)
        require(re.search(r"(?m)^Status:\s*ok\s*$", result), "Android could not start " + component)
        self.find(pkg, lambda n: n.get("content-desc") == "New chat"
                  or n.get("text") == "OPENMIND / HARNESS", "native workspace in the launched app")
        print("Resolved launcher and observed native workspace: " + pkg, file=sys.stderr)

    def snapshot(self, pkg):
        try:
            self.shell("rm", "-f", self.dump_path)
            status = self.shell("uiautomator", "dump", self.dump_path)
            if self.dump_path not in status:
                return []
            raw = self.adb("exec-out", "cat", self.dump_path, raw=True)
            top = ET.fromstring(raw)
        except (subprocess.SubprocessError, ET.ParseError):
            return []
        return [n.attrib for n in top.iter("node") if n.get("package") == pkg]

    def find(self, pkg, pred, hint):
        deadline = time.monotonic() + 35
        hits, nodes = [], []
        while time.monotonic() < deadline:
            nodes = self.snapshot(pkg)
            hits = [n for n in nodes if n.get("enabled") == "true" and pred(n)]
            if len(hits) == 1:
                return hits[0]
            time.sleep(0.15)
        raise ValueError(f"missing or ambiguous visible control: {hint} ({len(hits)} matches in "
                         f"{len(nodes)} nodes scoped to {pkg})")

    def text(self, pkg, text):
        return self.find(pkg, lambda n: visible_text(n, text), text)

    def tap(self, node):
        pos = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
        require(pos is not None, "control has no visible geometry")
        l, t, r, b = map(int, pos.groups())
        require(l < r and t < b, "control is clipped")
        self.shell("input", "tap", str((l+r)//2), str((t+b)//2))

    def installed(self, pkg):
        p = self.shell("pm", "path", "--user", "0", pkg)
        m = re.fullmatch(r"package:(/data/app/[\w/~+=.-]+/base\.apk)", p)
        require(m and ".." not in m[1], "expected a single installed APK")
        with tempfile.TemporaryDirectory() as td:
            base = Path(td) / "base.apk"
            self.adb("pull", m[1], str(base))
            digest = hash_file(base)
        listing = self.shell("pm", "list", "packages", "-U", "--user", "0", pkg).splitlines()
        uid = [m1[1] for item in listing if
               (m1 := re.fullmatch(rf"package:{re.escape(pkg)} uid:(\d+)", item))]
        info = self.shell("dumpsys", "package", pkg)
        paths = re.findall(r"(?m)^\s*dataDir=(/[^\r\n]+)$", info)
        stamps = re.findall(r"(?m)^\s*firstInstallTime=([^\r\n]+)$", info)
        require(len(uid) == len(paths) == len(stamps) == 1, "ambiguous package metadata")
        return {"package": pkg, "sha256": digest, "uid": int(uid[0]),
                "dataDir": paths[0], "firstInstallTime": stamps[0]}

    def open_settings(self, pkg):
        entry = self.find(pkg, lambda n: n.get("content-desc") == "Navigation menu"
                          or visible_text(n, "Settings"), "workspace navigation")
        if entry.get("content-desc") == "Navigation menu":
            self.tap(entry)
            entry = self.text(pkg, "Settings")
        self.tap(entry)

    def open_provider(self, pkg):
        self.open_settings(pkg)
        # On the public Java Alpha Settings directly opens the form. The Kotlin
        # builds first open a settings list. Distinguish a title from its row.
        entry = self.find(pkg, lambda n: visible_text(n, "Provider settings"),
                          "provider settings entry or form title")
        if not any(n.get("class") == "android.widget.EditText" for n in self.snapshot(pkg)):
            self.tap(entry)
        self.text(pkg, "Provider settings")

    def editor(self, pkg, expected, password=False, focused=False):
        def matches(n):
            return (n.get("class") == "android.widget.EditText" and
                    (not focused or n.get("focused") == "true") and
                    ((n.get("password") == "true") if password else
                     n.get("password") != "true" and n.get("text") == expected))
        return self.find(pkg, matches, "expected visible provider field")

    def hide_keyboard(self):
        def shown():
            return (re.search(r"\bmInputShown\s*=\s*true\b", self.shell("dumpsys", "input_method")) or
                    re.search(r"\b(?:mType|type)=ime\b[^\r\n]*\b(?:mVisible|visible)=true\b",
                              self.shell("dumpsys", "window", "displays")))
        if not shown():
            return
        self.shell("input", "keyevent", "KEYCODE_BACK")
        deadline = time.monotonic() + 8
        while time.monotonic() < deadline:
            if not shown():
                return
            time.sleep(0.2)
        raise ValueError("software keyboard remained visible")

    def type_field(self, pkg, expected, value, password=False):
        require(re.fullmatch(r"[A-Za-z0-9/:.-]+", value), "non-fixture field value")
        for attempt in range(6):
            if self.editor(pkg, expected, password).get("focused") == "true":
                break
            if attempt < 5:
                self.shell("input", "keyevent", "KEYCODE_TAB")
        else:
            raise ValueError("provider control did not receive keyboard focus")
        if not password:
            self.shell("input", "keycombination", "113", "29")
            self.shell("input", "keyevent", "67")
        for part in (tuple(value[i:i+8] for i in range(0, len(value), 8)) if password else (value,)):
            self.shell("input", "text", part)
        self.editor(pkg, value, password, focused=True)
        self.hide_keyboard()
        self.editor(pkg, value, password)

    def assert_saved(self, pkg, marker, url):
        self.launch(pkg)
        self.open_provider(pkg)
        self.editor(pkg, url)
        self.editor(pkg, marker)
        self.tap(self.text(pkg, "Cancel"))

    def set_provider(self, pkg, marker, url, *, old_marker="Model ID", new_key=True):
        self.launch(pkg)
        self.open_provider(pkg)
        if new_key:
            self.type_field(pkg, "https://api.openai.com/v1", url)
        else:
            self.editor(pkg, url)
        self.type_field(pkg, old_marker, marker)
        if new_key:
            self.type_field(pkg, "", "testonly" + secrets.token_hex(10), password=True)
        self.tap(self.text(pkg, "Save"))
        self.find(pkg, lambda n: n.get("text") in
                  ("What can I help you build?", "OPENMIND / HARNESS"), "chat after saved settings")

    def preview_smoke(self):
        self.launch(PREVIEW)
        self.tap(self.find(PREVIEW, lambda n: n.get("content-desc") == "New chat", "new-chat button"))
        self.tap(self.find(PREVIEW, lambda n: n.get("content-desc") == "Plan a project",
                           "Plan a project suggestion"))
        self.editor(PREVIEW, "Plan a project")
        # Deliberately do not send even the synthetic draft to a provider.
        self.launch(PREVIEW)
        self.open_settings(PREVIEW)
        self.tap(self.text(PREVIEW, "Open Termux"))
        self.text(PREVIEW, "Open Termux?")
        self.tap(self.text(PREVIEW, "Cancel"))
        self.text(PREVIEW, "What can I help you build?")

    def clean_scratch(self):
        # This removes only the test's temporary XML, never app data/packages.
        self.shell("rm", "-f", self.dump_path)


def run_test(opt, stable, preview):
    stable_apk = opt.stable.resolve(strict=True)
    preview_apk = opt.preview.resolve(strict=True)
    device = Device(opt.profile)
    try:
        require("Success" in device.adb("install", "--no-streaming", str(stable_apk)), "baseline install failed")
        initial = device.installed(STABLE)
        validate_install_identity(stable, initial)
        mark = secrets.token_hex(4)
        stable_marker, preview_marker = "stable"+mark, "preview"+mark
        stable_url, preview_url = "https://stable.invalid/v1", "https://preview.invalid/v1"
        device.set_provider(STABLE, stable_marker, stable_url)

        require("Success" in device.adb("install", "--no-streaming", str(preview_apk)), "preview install failed")
        require(device.installed(STABLE) == initial, "baseline APK or installation identity changed")
        preview_initial = device.installed(PREVIEW)
        validate_install_identity(preview, preview_initial)
        require(initial["uid"] != preview_initial["uid"] and initial["dataDir"] != preview_initial["dataDir"],
                "the two apps must use separate UIDs and private directories")
        device.assert_saved(STABLE, stable_marker, stable_url)
        device.set_provider(PREVIEW, preview_marker, preview_url)
        device.assert_saved(PREVIEW, preview_marker, preview_url)
        # A blank token is allowed only when this very app previously saved one
        # for this exact URL. Proves independent preview key presence after restart.
        device.set_provider(PREVIEW, preview_marker+"restart", preview_url,
                            old_marker=preview_marker, new_key=False)
        device.preview_smoke()
        device.assert_saved(STABLE, stable_marker, stable_url)
        device.assert_saved(PREVIEW, preview_marker+"restart", preview_url)
        require(device.installed(STABLE) == initial and device.installed(PREVIEW) == preview_initial,
                "installed identities changed after running the coexistence checks")
        print(json.dumps({"result": "pass", "profile": opt.profile, "stable": initial,
                          "preview": preview_initial, "checked": ["same bytes before and after",
                          "separate UID and app-private directory", "stable settings preserved",
                          "preview independent settings and existing saved key marker",
                          "preview launcher, new-chat and composer suggestion",
                          "Termux confirmation cancel"], "network_provider_calls": 0},
                         indent=2))
    finally:
        device.clean_scratch()


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--stable", type=Path, required=True)
    p.add_argument("--preview", type=Path, required=True)
    p.add_argument("--stable-sha256", required=True)
    p.add_argument("--preview-sha256", required=True)
    p.add_argument("--stable-cert-sha256", required=True)
    p.add_argument("--preview-cert-sha256", required=True)
    p.add_argument("--profile", choices=("phone", "tablet"), required=True)
    p.add_argument("--check-apks-only", action="store_true", help="no device access")
    opt = p.parse_args()
    require(all(SHA256.fullmatch(x) for x in
                (opt.stable_sha256, opt.preview_sha256, opt.stable_cert_sha256, opt.preview_cert_sha256)), "provide exact lowercase SHA-256 values")
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    require(sdk, "Android SDK directory is required")
    tools = Path(sdk) / "build-tools" / "35.0.0"
    stable = trusted_metadata(opt.stable, tools, STABLE_LABEL)
    preview = trusted_metadata(opt.preview, tools, PREVIEW_LABEL)
    validate_artifacts(stable, preview, opt.stable_sha256, opt.preview_sha256,
                       opt.stable_cert_sha256, opt.preview_cert_sha256)
    if opt.check_apks_only:
        print(json.dumps({"result": "static artifact validation only",
                          "stable": stable, "preview": preview}, indent=2))
    else:
        run_test(opt, stable, preview)


if __name__ == "__main__":
    main()
