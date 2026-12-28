"""Run on a fresh English Android emulator with the typed APK. Set ANDROID_SERIAL if needed."""
import argparse
import os
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from collections import Counter


def shell(*args, timeout=20):
    serial = os.environ.get("ANDROID_SERIAL")
    device = ["-s", serial] if serial else ["-e"]
    return subprocess.check_output(
        ["adb", *device, "shell", *map(str, args)], timeout=timeout, text=True
    ).strip()


FOREGROUND_FILTER = r"""
        /^[[:space:]]*(topResumedActivity=|mResumedActivity: *)ActivityRecord/ {
            active = 1
            if (index($0, "FallbackHome")) boot = 1
            if (index($0, " dev.freedive/.MainActivity ")) target = 1
        }
        /mCurrentFocus=.* dev[.]freedive\/(dev[.]freedive)?[.]MainActivity[} ]/ { focused = 1 }
        /mKeyguardShowing=false/ { unlocked = 1 }
        /mKeyguardShowing=true|mKeyguardGoingAway=true/ { locked = 1 }
        /mCurrentFocus=.*Application Not Responding:/ { blocked = 1 }
        /mCurrentFocus=.*Application Not Responding: com[.]android[.]systemui/ { systemui = 1 }
        END {
            if (blocked) {
                print (systemui ? "system-ui-anr" : "anr")
                exit
            }
            print (boot ? "boot" : target ? (focused ? "target" : "none") : active ? "other" : "none"),
                  (locked ? "locked" : unlocked ? "unlocked" : "unknown")
        }"""


def wait_for_activity(*, launched):
    # Return only the foreground category and lock state from the emulator.
    query = """{
        dumpsys activity activities
        dumpsys window displays | grep 'mCurrentFocus='
    } | awk '""" + FOREGROUND_FILTER + "'"
    stage = "after launch" if launched else "before launch"
    deadline = time.monotonic() + 15
    state = "unknown"
    while (remaining := deadline - time.monotonic()) > 0:
        try:
            observed = shell(query, timeout=min(5, remaining))
        except (subprocess.TimeoutExpired, subprocess.CalledProcessError):
            observed = ""
        if observed in ("system-ui-anr", "anr"):
            raise AssertionError(f"Android error dialog {stage} ({observed})")
        known = re.fullmatch(r"(boot|target|other|none) (unlocked|locked|unknown)", observed)
        state = observed if known else "unknown"
        if state == "target unlocked" or (not launched and state == "other unlocked"):
            return
        time.sleep(.25)
    raise AssertionError(f"Android not ready {stage} ({state})")


def launch_typed(activity):
    wait_for_activity(launched=False)
    try:
        result = shell("am", "start", "-W", "-S", "-n", activity)
    except (subprocess.TimeoutExpired, subprocess.CalledProcessError):
        raise AssertionError("Android activity launch did not complete") from None
    if "Status: ok" not in result.splitlines():
        raise AssertionError("Android did not report a successful launch")
    print("Launch status OK.", flush=True)
    wait_for_activity(launched=True)
    print("Freedive resumed and unlocked.", flush=True)


def snapshot(package="dev.freedive", rotation=None, *, check=None):
    # Keep transient XML on the disposable emulator. Never print a UI dump.
    failures = Counter()
    deadline = time.monotonic() + 30
    # API 35's uiautomator dump waits for one second of idle time.
    while (remaining := deadline - time.monotonic()) > 1:
        xml = None
        try:
            xml = shell("""
                f=/data/local/tmp/freedive-$$.xml
                trap 'rm -f "$f"' EXIT
                uiautomator dump "$f" >/dev/null 2>&1 && test -s "$f" && cat "$f" || true
            """, timeout=min(15, remaining))
            tree = ET.fromstring(xml)
            current = int(tree.attrib["rotation"])
        except subprocess.TimeoutExpired:
            failures["UI read timed out"] += 1
            continue
        except subprocess.CalledProcessError:
            failures["UI read failed"] += 1
            time.sleep(.3)
            continue
        except (ET.ParseError, KeyError, ValueError):
            failures["no UI snapshot" if xml == "" else "invalid UI snapshot"] += 1
            time.sleep(.3)
            continue
        window = tree.find("node")
        if tree.tag != "hierarchy" or current not in range(4) or window is None:
            reason = "invalid UI snapshot"
        elif window.get("package") != package:
            category = {
                "com.android.systemui": "system UI",
                "com.android.permissioncontroller": "permission controller",
                "com.google.android.permissioncontroller": "permission controller",
                "com.android.launcher3": "launcher",
                "com.google.android.apps.nexuslauncher": "launcher",
            }.get(window.get("package"), "other")
            reason = f"app window unavailable ({category})"
        elif rotation is not None and current != rotation:
            reason = "rotation did not settle"
        else:
            nodes = [n for n in tree.iter("node") if n.get("package") == package]
            reason = check(nodes) if check else None
            if reason is None:
                return current, nodes
        failures[reason] += 1
    summary = ", ".join(f"{reason} x{n}" for reason, n in failures.items())
    raise AssertionError(f"Screen unavailable for {package} ({summary or 'read budget exhausted'})")


def bounds(node):
    match = re.fullmatch(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", node.get("bounds", ""))
    if not match:
        raise AssertionError("Invalid UI snapshot bounds")
    return tuple(map(int, match.groups()))


def visible(nodes, kind, text=None):
    matches = [n for n in nodes if n.get("class") == f"android.widget.{kind}"
               and (text is None or n.get("text") == text)]
    if len(matches) > 1:
        raise AssertionError(f"Ambiguous {kind}")
    if matches:
        left, top, right, bottom = bounds(matches[0])
        if left < right and top < bottom and matches[0].get("visible-to-user") != "false":
            return matches[0]
    return None


def find(kind, text=None, nodes=None):
    # Share a page between adjacent checks, never across an input or scroll.
    for direction in (0, 1, 1, -1, -1, -1, None):
        if nodes is None:
            _, nodes = snapshot()
        node = visible(nodes, kind, text)
        if node is not None:
            return node, nodes
        if direction is None:
            break
        scroll = next((n for n in nodes if n.get("scrollable") == "true"
                       and "Horizontal" not in n.get("class", "")), None)
        if scroll is None and direction:
            break
        if direction:
            left, top, right, bottom = bounds(scroll)
            x, y = (left + right) // 2, (top + bottom) // 2
            delta = direction * ((bottom - top) // 4)
            shell("input", "swipe", x, y + delta, x, y - delta, 300)
        nodes = None
        time.sleep(.3)
    raise AssertionError(f"Missing visible {kind} {text}")


def touch(node):
    left, top, right, bottom = bounds(node)
    shell("input", "tap", (left + right) // 2, (top + bottom) // 2)


def button(label, enabled=True, nodes=None):
    node, _ = find("Button", label, nodes)
    if node.get("enabled") != str(enabled).lower():
        raise AssertionError(f"Expected {label} enabled={enabled}")
    if enabled and node.get("clickable") != "true":
        raise AssertionError(f"{label} is not clickable")
    return node


def tap(label):
    touch(button(label))


def expect(status, ready=False, nodes=None):
    _, nodes = find("TextView", status, nodes)
    return button("Confirm", enabled=ready, nodes=nodes)


def command_field(node):
    return (node is not None and node.get("resource-id") == "dev.freedive:id/command"
            and node.get("enabled") == "true" and node.get("focusable") == "true"
            and "text" in node.attrib)


def input_text(node):
    # UI Automator can expose the empty field's hint as its text.
    text = node.attrib["text"]
    return "" if text == "Type a command" else text


def input_page(expected, stage, *, focused=True, previous=""):
    def check(nodes):
        field = visible(nodes, "EditText")
        if not command_field(field):
            return f"command input unavailable {stage}"
        if focused and field.get("focused") != "true":
            return f"command input unfocused {stage}"
        actual = input_text(field)
        if actual != expected:
            if not actual:
                state = "empty"
            elif previous and actual.startswith(previous):
                state = "stale"
            elif (expected or previous).startswith(actual):
                state = "partial"
            else:
                state = "changed"
            return f"command text mismatch {stage} ({state})"

    return snapshot(check=check)[1]


def type_command(command, preview=True, *, first=False):
    entry = "first entry" if first else "replacement"
    nodes = input_page("", "at startup", focused=False) if first else None
    field, _ = find("EditText", nodes=nodes)
    if not command_field(field):
        raise AssertionError("Command input unavailable before tap")
    previous = input_text(field)
    touch(field)
    input_page(previous, f"before typing {entry}")
    if previous:
        shell("input", "keyevent", "KEYCODE_MOVE_END", *(["KEYCODE_DEL"] * len(previous)))
        input_page("", "after clearing for replacement", previous=previous)
    shell("input", "text", command.replace(" ", "%s"))
    nodes = input_page(command, f"after typing {entry}", previous=previous)
    if not preview:
        return nodes
    shell("input", "keyevent", "KEYCODE_ENTER")


def confirm_tide():
    touch(expect("Open Tide in this list?", ready=True))
    _, nodes = find("TextView", "Tide · High water at noon")
    expect("Verified in demo · Tide", nodes=nodes)


def preview_reef():
    tap("Open Reef")
    expect("Open Reef in this list?", ready=True)


def check_rotation():
    previous = shell("wm", "user-rotation")
    if not re.fullmatch("free|lock [0-3]", previous):
        raise AssertionError("Could not read rotation policy")
    current, _ = snapshot()
    rotated = (current + 1) % 4
    try:
        shell("wm", "user-rotation", "lock", rotated)
        _, nodes = snapshot(rotation=rotated)
        button("Confirm", enabled=False, nodes=nodes)
    finally:
        try:
            if previous == "free":
                shell("wm", "user-rotation", "lock", current)
                snapshot(rotation=current)
        finally:
            shell("wm", "user-rotation", *previous.split())
    _, nodes = snapshot(rotation=current)
    if shell("wm", "user-rotation") != previous:
        raise AssertionError("Rotation policy was not restored")
    button("Confirm", enabled=False, nodes=nodes)


def check_handoff():
    before = shell("settings", "get", "global", "wifi_on")
    tap("Wi-Fi")
    touch(expect("Open Wi-Fi settings in Android?", ready=True))
    _, settings = snapshot("com.android.settings")
    if not any(n.get("text") in ("Internet", "Wi-Fi", "Wi‑Fi") for n in settings):
        raise AssertionError("Expected the Internet or Wi-Fi settings page")
    if shell("settings", "get", "global", "wifi_on") != before:
        raise AssertionError("Wi-Fi state changed")
    shell("input", "keyevent", "KEYCODE_BACK")
    expect("Handed off to Android. No change verified.")


def wait_for_assistant():
    # Android can publish the service after the role command returns.
    deadline = time.monotonic() + 15
    while (remaining := deadline - time.monotonic()) > 0:
        service = shell("settings", "get", "secure", "voice_interaction_service", timeout=remaining)
        if service == "dev.freedive.assistant/dev.freedive.DiveService":
            return
        time.sleep(.25)
    raise AssertionError("Freedive Assist was not selected in time")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check-assistant", action="store_true",
                        help="Check the selected voice service without running the typed demo.")
    args = parser.parse_args()
    if not any(shell("getprop", prop) == "1" for prop in ("ro.kernel.qemu", "ro.boot.qemu")):
        raise RuntimeError("Use a disposable emulator")
    if args.check_assistant:
        wait_for_assistant()
        print("Freedive Assist selected.")
        return
    print("Typed demo on emulator API", shell("getprop", "ro.build.version.sdk"), flush=True)
    activity = "dev.freedive/.MainActivity"
    launch_typed(activity)
    for i, command in enumerate(("open Tide", "Please open Tide")):
        type_command(command, first=i == 0)
        confirm_tide()

    tap("Where is Tide?")
    tide, nodes = find("TextView", "Tide")
    if tide.get("selected") != "true":
        raise AssertionError("Tide was not highlighted")
    expect("Found Tide. Use “Open it” to preview.", nodes=nodes)
    tap("Open it")
    confirm_tide()
    print("Typed commands, guidance, follow-up and detail checks passed.", flush=True)

    preview_reef()
    tap("Stop")
    expect("Stopped. No action pending.")
    preview_reef()
    nodes = type_command("Open Reef", preview=False)
    expect("Matched Reef. Tap Preview.", nodes=nodes)
    tap("Preview")
    expect("Open Reef in this list?", ready=True)
    shell("input", "keyevent", "KEYCODE_HOME")
    shell("am", "start", "-W", "--activity-single-top", "-n", activity)
    _, nodes = find("EditText", "Open Reef")
    expect("Session paused. Preview again.", nodes=nodes)
    preview_reef()
    check_rotation()
    print("Stop, edit, background and rotation checks passed.", flush=True)

    for command in ("open Ti", "delete Tide", "do not open Reef"):
        type_command(command)
        expect("No match. Try “Where is Tide?” or “Open camera”.")
    preview_reef()
    tap("Change list")
    touch(button("Confirm", enabled=False))
    expect("List changed. Preview again.")
    tap("Where is Tide?")
    expect("Multiple matches. Change the list and try again.")
    type_command("open Tide")
    expect("Multiple matches. Change the list and try again.")
    print("Missing, unsupported, negated, stale and ambiguous commands refused.", flush=True)
    check_handoff()
    print("Wi-Fi handoff passed.")


if __name__ == "__main__":
    main()
