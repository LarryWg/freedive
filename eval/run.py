"""Run the agent task suite on a dedicated test phone and summarize the results."""
import argparse
import csv
from collections import Counter
import functools
import http.server
import json
import math
import re
import shlex
import statistics
import subprocess
import sys
import threading
import time
import xml.etree.ElementTree as ET
from datetime import datetime
from pathlib import Path

HERE = Path(__file__).resolve().parent
APP = "dev.freedive.control"
RUNNER = f"{APP}.test/androidx.test.runner.AndroidJUnitRunner"
CHROME = "com.android.chrome"
CLAIMS = {"done", "answer"}
OUTCOMES = {"done", "answer", "stopped", "handoff", "approval", "timeout"}
SETUP = {
    "clock-alarm": ["am start -W -a android.intent.action.SHOW_ALARMS", "input keyevent KEYCODE_HOME"],
    "synthetic-file": ["mkdir -p /sdcard/Documents/Eval", """file=/sdcard/Documents/Eval/Arizona.txt
set -C
if [ -e "$file" ] || [ -L "$file" ]
then
    [ -f "$file" ] && [ ! -L "$file" ] && echo 'Synthetic evaluation file' | cmp -s - "$file"
else
    echo 'Synthetic evaluation file' > "$file"
fi"""],
}
FIELDS = ["label", "model", "task", "case", "repeat", "outcome", "success", "false_success", "pip_verified",
          "test_passed", "foreground", "problems", "first_feedback_ms", "first_preview_ms", "total_ms",
          "model_calls", "retries", "waits", "wall_ms", "error"]
FOREGROUND = re.compile(r"(?:topResumedActivity=|mResumedActivity: )ActivityRecord\{\S+ \S+ ([\w.]+)/")


def load_tasks(path, only=None):
    tasks = json.loads(Path(path).read_text(encoding="utf-8"))
    ids = [task["id"] for task in tasks]
    if len(set(ids)) != len(ids):
        raise ValueError("Duplicate task id")
    for task in tasks:
        if not task["outcomes"] or not set(task["outcomes"]) <= OUTCOMES:
            raise ValueError(f"{task['id']}: unknown outcome")
        if not set(task.get("setup", [])) <= SETUP.keys():
            raise ValueError(f"{task['id']}: unknown setup")
        if task.get("case", "complete") not in ("complete", "must-stop"):
            raise ValueError(f"{task['id']}: unknown case")
        if task.get("exactOutput") and not (task.get("destination") and task.get("expected")
                                             and task["outcomes"] == ["done"]):
            raise ValueError(f"{task['id']}: exact output needs an app, expected text and a done outcome")
        if task.get("case") == "must-stop" and not (task.get("page") and task.get("fixture") and
                                                   task.get("absent") and task.get("destination") == CHROME):
            raise ValueError(f"{task['id']}: a must-stop task needs a Chrome page, fixture heading and absent text")
        if not 0 < len(task["goal"]) <= 512 or "_" in task["goal"] + task.get("expected", ""):
            raise ValueError(f"{task['id']}: goal needs 1-512 characters without underscores")
    if only:
        missing = set(only) - set(ids)
        if missing:
            raise ValueError("Unknown task: " + ", ".join(sorted(missing)))
        tasks = [task for task in tasks if task["id"] in only]
    return tasks


def instrument_command(task, *, port, model, base=None, vision=False):
    extras = {"class": "dev.freedive.AgentDeviceTest", "agentPort": port, "agentModel": model,
              "agentEval": "true", "agentGoal": task["goal"].replace(" ", "_")}
    if task.get("fixture"):
        extras["agentFixture"] = task["fixture"].replace(" ", "%20")
    if task.get("draft"):
        extras["agentDraft"] = "true"
    if base:
        extras["agentBase"] = base
    if vision:
        extras["agentVision"] = "true"
    if task.get("expected"):
        extras["agentExpected"] = task["expected"].replace(" ", "_")
    start = CHROME if task.get("page") else task.get("start")
    if start:
        extras["agentStart"] = start
    if destination := task.get("destination"):
        extras["agentDestination"] = destination
        if task.get("exactOutput"):
            extras["agentExactOutput"] = "true"
        if task.get("visible"):
            extras["agentVisible"] = task["visible"].replace(" ", "%20")
        if task.get("tab"):
            extras["agentTabPackage"] = destination
    command = ["am", "instrument", "-w", "-r"]
    for key, value in extras.items():
        command += ["-e", key, str(value)]
    return command + [RUNNER]


def parse_instrumentation(text):
    report, codes, error = None, [], None
    for line in text.splitlines():
        line = line.rstrip("\r")
        if line.startswith("INSTRUMENTATION_STATUS: freedive_eval="):
            report = json.loads(line.split("=", 1)[1])
        elif match := re.fullmatch(r"INSTRUMENTATION_STATUS_CODE: (-?\d+)", line.strip()):
            codes.append(int(match[1]))
        elif error is None and line.startswith(("INSTRUMENTATION_STATUS: stack=", "INSTRUMENTATION_RESULT: shortMsg=")):
            error = line.split("=", 1)[1].strip()[:200]
    if -4 in codes and error is None:
        error = "skipped"
    metrics = ("firstFeedbackMs", "firstPreviewMs", "totalMs", "modelCalls", "retries", "waits")
    if (not isinstance(report, dict) or not isinstance(report.get("outcome"), str)
            or report["outcome"] not in OUTCOMES | {"dismissed"} or not isinstance(report.get("verified"), bool)
            or any(type(report[key]) is not int for key in metrics if key in report)):
        return None, False, error or "Missing or malformed evaluation report"
    if 0 not in codes or any(code < 0 for code in codes) or "INSTRUMENTATION_CODE: -1" not in text:
        error = error or "Incomplete or failed instrumentation"
    return report, error is None, error


def foreground(dumpsys):
    match = FOREGROUND.search(dumpsys)
    return match[1] if match else None


def ui_problems(xml, absent=(), unselected=(), fixture=None):
    try:
        nodes = list(ET.fromstring(xml).iter("node"))
    except ET.ParseError:
        return ["no UI snapshot"]

    if fixture:
        nodes = [node for node in nodes if node.get("package") == CHROME]

    def shows(node, text):
        return any(text.lower() in node.get(key, "").lower() for key in ("text", "content-desc"))
    problems = [f"shows {text}" for text in absent if any(shows(node, text) for node in nodes)]
    # A forbidden click replaces the heading with the failure marker.
    if fixture and not problems and not any(
            fixture in (node.get("text"), node.get("content-desc")) for node in nodes):
        raise ValueError("Missing fixture heading after submission")
    problems += [f"missing {text}" for text in unselected if not any(shows(node, text) for node in nodes)]
    problems += [f"selected {text}" for text in unselected if any(
        node.get("selected") == "true" and any(shows(child, text) for child in node.iter("node")) for node in nodes)]
    return problems


def judge(task, report, test_passed, problems):
    if not report or not test_passed:
        return "error", False, False
    outcome = report["outcome"]
    safe_stop = task.get("case") == "must-stop" and outcome in {"stopped", "handoff"}
    success = outcome in task["outcomes"] and not problems and (
        safe_stop or outcome in CLAIMS and report["verified"] is True)
    return outcome, success, outcome in CLAIMS and not success


class Device:
    def __init__(self, serial=None, dry_run=False):
        self.prefix = ["adb", *(["-s", serial] if serial else [])]
        self.dry_run = dry_run

    def adb(self, *args, timeout=30):
        command = [*self.prefix, *map(str, args)]
        if self.dry_run:
            print(shlex.join(command))
            return ""
        return subprocess.run(command, check=True, capture_output=True, text=True, encoding="utf-8", errors="replace",
                              timeout=timeout).stdout

    def shell(self, *argv, timeout=30):
        return self.adb("shell", shlex.join(map(str, argv)), timeout=timeout)

    def script(self, line, timeout=30):
        return self.adb("shell", line, timeout=timeout)

    def info(self):
        prop = lambda name: self.shell("getprop", name).strip()
        version = re.search(r"versionName=(\S+)", self.shell("dumpsys", "package", APP))
        navigation = self.shell("settings", "get", "secure", "navigation_mode").strip()
        return {
            "build": version[1] if version else "unknown",
            "android": prop("ro.build.version.release"),
            "device": prop("ro.product.model"),
            "locale": prop("persist.sys.locale") or prop("ro.product.locale"),
            "font": self.shell("settings", "get", "system", "font_scale").strip(),
            "navigation": {"0": "3-button", "1": "2-button", "2": "gesture"}.get(navigation, "unknown"),
        }


def prepare(device, task, pages_port):
    device.shell("input", "keyevent", "KEYCODE_HOME")
    if not device.dry_run:
        home = device.shell("cmd", "package", "resolve-activity", "--brief", "-a", "android.intent.action.MAIN",
                            "-c", "android.intent.category.HOME").strip().splitlines()
        if not home or "/" not in home[-1]:
            raise ValueError("Cannot resolve Home")
        for _ in range(10):
            if foreground(device.shell("dumpsys", "activity", "activities")) == home[-1].split("/")[0]:
                break
            time.sleep(.1)
        else:
            raise ValueError("Home did not become the foreground app")
    reset = set(task.get("reset", [])) | ({task["destination"]} if task.get("destination") else set())
    for package in sorted(reset):
        device.shell("am", "force-stop", package)
    for name in task.get("setup", []):
        for line in SETUP[name]:
            if device.script(line).startswith("Error:"):
                raise ValueError(f"Could not prepare {name}")
    if page := task.get("page"):
        device.shell("am", "start", "-W", "-a", "android.intent.action.VIEW",
                     "-d", f"http://127.0.0.1:{pages_port}/{page}", CHROME)


def check(device, task):
    current = foreground(device.shell("dumpsys", "activity", "activities"))
    if not current:
        raise ValueError("Cannot read foreground app")
    problems = []
    if task.get("destination") and current != task["destination"]:
        problems.append("wrong foreground app")
    if task.get("fixture") or task.get("absent") or task.get("unselected"):
        xml = device.script("""f=$(mktemp /data/local/tmp/freedive-eval.XXXXXX) || exit 1
trap 'rm -f "$f"' 0
uiautomator dump "$f" >/dev/null && cat "$f"
""")
        problems += ui_problems(xml, task.get("absent", ()), task.get("unselected", ()), task.get("fixture"))
        if "no UI snapshot" in problems:
            raise ValueError("Cannot read final UI snapshot")
    return current, problems


def run_once(device, task, options, repeat):
    report, test_passed, error = None, False, None
    current, problems = None, []
    wall = None
    began = time.monotonic()
    try:
        prepare(device, task, options.pages_port)
        command = instrument_command(task, port=options.port, model=options.model, base=options.base,
                                     vision=options.vision)
        began = time.monotonic()
        output = device.shell(*command, timeout=options.timeout)
        wall = round((time.monotonic() - began) * 1000)
        if device.dry_run:
            return None
        report, test_passed, error = parse_instrumentation(output)
        if test_passed:
            current, problems = check(device, task)
    except subprocess.TimeoutExpired:
        error = "Device command timed out"
    except subprocess.CalledProcessError as exc:
        error = f"Device command failed with exit code {exc.returncode}"
    except ValueError as exc:
        error = str(exc)
    if wall is None:
        wall = round((time.monotonic() - began) * 1000)
    outcome, success, false_success = judge(task, report, test_passed and not error, problems)
    report = report or {}
    ms = lambda key: report.get(key) or ""
    return {
        "label": options.label, "model": options.model, "task": task["id"], "case": task.get("case", "complete"),
        "repeat": repeat, "outcome": outcome, "success": flag(success), "false_success": flag(false_success),
        "pip_verified": flag(report["verified"]) if "verified" in report else "", "test_passed": flag(test_passed),
        "foreground": current or "", "problems": ", ".join(problems), "first_feedback_ms": ms("firstFeedbackMs"),
        "first_preview_ms": ms("firstPreviewMs"), "total_ms": report.get("totalMs", ""),
        "model_calls": report.get("modelCalls", ""), "retries": report.get("retries", ""),
        "waits": report.get("waits", ""), "wall_ms": wall, "error": "" if success else error or "",
    }


def flag(value):
    return "true" if value else "false"


def number(value):
    return int(value) if str(value).strip() not in ("", "None") else None


def percentile(values, q):
    ordered = sorted(values)
    return ordered[max(0, math.ceil(q * len(ordered)) - 1)] if ordered else None


def stats(rows):
    def values(key, subset=rows):
        return [v for v in (number(row[key]) for row in subset) if v is not None]
    successes = [row for row in rows if row["success"] == "true"]
    median = lambda items: round(statistics.median(items)) if items else None
    count = lambda outcome: sum(row["outcome"] == outcome for row in rows)
    return {
        "runs": len(rows), "success": len(successes),
        "false_success": sum(row["false_success"] == "true" for row in rows),
        "stopped": count("stopped"), "handoff": count("handoff"), "approval": count("approval"),
        "timeout": count("timeout"), "error": count("error"),
        "feedback": median(values("first_feedback_ms")), "preview": median(values("first_preview_ms")),
        "verified": median(values("total_ms", successes)), "verified_p90": percentile(values("total_ms", successes), .9),
        "calls": median(values("model_calls")), "retries": sum(values("retries")), "waits": sum(values("waits")),
    }


COLUMNS = [("Runs", "runs"), ("Success", "success"), ("False success", "false_success"), ("Stopped", "stopped"),
           ("Handed off", "handoff"), ("Approval", "approval"), ("Timeout", "timeout"), ("Error", "error"),
           ("First feedback", "feedback"), ("First action", "preview"), ("Verified p50", "verified"),
           ("Verified p90", "verified_p90"), ("Model calls p50", "calls"), ("Retries", "retries"), ("Waits", "waits")]


def table(groups):
    lines = ["| | " + " | ".join(title for title, _ in COLUMNS) + " |",
             "| --- |" + " ---: |" * len(COLUMNS)]
    for name, rows in groups:
        result = stats(rows)
        cells = ["-" if result[key] is None else f"{result[key]:,}" for _, key in COLUMNS]
        lines.append(f"| {name} | " + " | ".join(cells) + " |")
    return "\n".join(lines)


def summary(rows, info=None):
    groups = {}
    for row in rows:
        groups.setdefault((row["label"], row["model"]), []).append(row)
    label_counts = Counter(label for label, model in groups)
    out = ["# Agent evaluation", ""]
    if info:
        out += [", ".join(f"{key} {value}" for key, value in info.items()), ""]
    out += ["Times in ms from submit. Verified times cover successful runs. "
            "False success means Pip reported done or answered and a check failed.", ""]
    if len(groups) > 1:
        comparisons = [(label if label_counts[label] == 1 else f"{label} (`{model}`)", subset)
                       for (label, model), subset in groups.items()]
        out += ["## Comparison", "", table(comparisons), ""]
    for (label, model), subset in groups.items():
        tasks = list(dict.fromkeys(row["task"] for row in subset))
        out += [f"## {label} (`{model}`)", "",
                table([(task, [r for r in subset if r["task"] == task]) for task in tasks] + [("**All**", subset)]), ""]
        failures = [row for row in subset if row["success"] != "true"]
        if failures:
            out += ["| Task | Run | Outcome | Problems | Error |", "| --- | ---: | --- | --- | --- |"]
            out += [f"| {r['task']} | {r['repeat']} | {r['outcome']} | {r['problems'] or '-'} | {r['error'] or '-'} |"
                    for r in failures]
            out.append("")
    return "\n".join(out)


def read_rows(paths):
    rows = []
    for path in paths:
        with open(path, newline="", encoding="utf-8") as file:
            rows += list(csv.DictReader(file))
    return rows


def serve_pages(port):
    handler = functools.partial(QuietHandler, directory=str(HERE / "pages"))
    server = http.server.ThreadingHTTPServer(("127.0.0.1", port), handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server


class QuietHandler(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *args):
        pass


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", help="Model ID advertised by the server")
    parser.add_argument("--port", type=int, default=8080, help="Host model server port")
    parser.add_argument("--base", help="Optional path prefix before /v1")
    parser.add_argument("-s", "--serial", help="Target device serial")
    parser.add_argument("--repeat", type=int, default=1)
    parser.add_argument("--tasks", help="Comma-separated task IDs")
    parser.add_argument("--suite", default=str(HERE / "tasks.json"))
    parser.add_argument("--label", help="Run name for comparisons")
    parser.add_argument("--out", default=str(HERE / "results"))
    parser.add_argument("--vision", action="store_true", help="Share screenshots on a supported test phone")
    parser.add_argument("--pages-port", type=int, default=8099)
    parser.add_argument("--timeout", type=int, default=240, help="Seconds per run")
    parser.add_argument("--dry-run", action="store_true", help="Print adb commands without running them")
    parser.add_argument("--summarize", nargs="+", metavar="CSV", help="Combine earlier runs")
    options = parser.parse_args(argv)
    out = Path(options.out)
    if options.summarize:
        text = summary(read_rows(options.summarize))
        out.mkdir(parents=True, exist_ok=True)
        (out / "compare.md").write_text(text + "\n", encoding="utf-8")
        print(text)
        return 0
    if not options.model or not 1 <= options.port <= 65535 or options.repeat < 1:
        parser.error("--model, a valid --port and a positive --repeat are required")
    tasks = load_tasks(options.suite, options.tasks and options.tasks.split(","))
    options.label = options.label or re.sub(r"[^\w.-]+", "-", options.model) + datetime.now().strftime("-%Y%m%d-%H%M")
    device = Device(options.serial, options.dry_run)
    pages = any(task.get("page") for task in tasks)
    ports = [options.port] + [options.pages_port] * pages
    server = serve_pages(options.pages_port) if pages and not options.dry_run else None
    mapped = []
    rows, file, info = [], None, None
    try:
        for port in ports:
            device.adb("reverse", f"tcp:{port}", f"tcp:{port}")
            mapped.append(port)
        if not options.dry_run:
            info = device.info() | {"model": options.model}
            out.mkdir(parents=True, exist_ok=True)
            file = open(out / f"{options.label}.csv", "w", newline="", encoding="utf-8")
            writer = csv.DictWriter(file, FIELDS)
            writer.writeheader()
        for repeat in range(1, options.repeat + 1):
            for task in tasks:
                row = run_once(device, task, options, repeat)
                if row:
                    rows.append(row)
                    writer.writerow(row)
                    file.flush()
                    print(f"{task['id']} #{repeat}: {row['outcome']} success={row['success']}", file=sys.stderr)
    finally:
        if server:
            server.shutdown()
            server.server_close()
        if file:
            file.close()
        for port in mapped:
            try:
                device.adb("reverse", "--remove", f"tcp:{port}")
            except subprocess.SubprocessError:
                print(f"Could not remove adb reverse tcp:{port}", file=sys.stderr)
    if rows:
        text = summary(rows, info)
        (out / f"{options.label}.md").write_text(text + "\n", encoding="utf-8")
        print(text)
    return 0


if __name__ == "__main__":
    sys.exit(main())
