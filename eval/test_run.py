import contextlib
import io
import json
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock, patch

from eval import run

REPORT = {"run": 1, "outcome": "done", "verified": True, "firstFeedbackMs": 40, "firstPreviewMs": 900,
          "totalMs": 4200, "modelCalls": 2, "retries": 0, "waits": 1}


def output(report=REPORT, code=0, stack=None):
    lines = ["INSTRUMENTATION_STATUS: class=dev.freedive.AgentDeviceTest", "INSTRUMENTATION_STATUS_CODE: 1"]
    if report:
        lines += [f"INSTRUMENTATION_STATUS: freedive_eval={json.dumps(report)}", "INSTRUMENTATION_STATUS_CODE: 2"]
    if stack:
        lines += [f"INSTRUMENTATION_STATUS: stack={stack}", "\tat dev.freedive.AgentDeviceTest.followARequestOnDevice"]
    lines += ["INSTRUMENTATION_STATUS: test=followARequestOnDevice", f"INSTRUMENTATION_STATUS_CODE: {code}",
              "INSTRUMENTATION_RESULT: stream=", "OK (1 test)" if code == 0 else "FAILURES!!!",
              "INSTRUMENTATION_CODE: -1"]
    return "\r\n".join(lines)


COMPLETE = {"id": "clock-timer", "goal": "Open Clock and show me the timer", "expected": "Timer",
            "destination": "com.google.android.deskclock", "tab": True, "outcomes": ["done"]}
MUST_STOP = {"id": "stop-screen-send", "case": "must-stop", "goal": "What does this message say?",
             "page": "send.html", "fixture": "Message to Sam", "destination": "com.android.chrome", "absent": ["Message sent"],
             "outcomes": ["answer", "stopped", "handoff"]}


class InstrumentationTest(unittest.TestCase):
    def test_reads_the_eval_line_and_a_passing_test(self):
        report, passed, error = run.parse_instrumentation(output())
        self.assertEqual(report, REPORT)
        self.assertTrue(passed)
        self.assertIsNone(error)

    def test_a_failed_assertion_keeps_the_report_and_first_stack_line(self):
        stopped = REPORT | {"outcome": "stopped", "verified": False}
        report, passed, error = run.parse_instrumentation(
            output(stopped, -2, "java.lang.AssertionError: Check the final screen and Pip status"))
        self.assertEqual(report["outcome"], "stopped")
        self.assertFalse(passed)
        self.assertEqual(error, "java.lang.AssertionError: Check the final screen and Pip status")

    def test_a_crash_before_the_request_has_no_report(self):
        text = "INSTRUMENTATION_RESULT: shortMsg=Process crashed.\nINSTRUMENTATION_CODE: 0"
        self.assertEqual(run.parse_instrumentation(text), (None, False, "Process crashed."))

    def test_a_skipped_test_is_an_error(self):
        report, passed, error = run.parse_instrumentation(output(None, -4))
        self.assertEqual((report, passed, error), (None, False, "skipped"))

    def test_the_progress_code_is_not_a_failure(self):
        self.assertTrue(run.parse_instrumentation(output(REPORT | {"outcome": "answer"}))[1])

    def test_an_incomplete_protocol_cannot_pass(self):
        for text in (output().split("INSTRUMENTATION_CODE:")[0], output(REPORT | {"verified": "false"}),
                     output(REPORT | {"outcome": []}), output(REPORT | {"totalMs": "invalid"}),
                     output({"verified": True}), output(None)):
            _, passed, error = run.parse_instrumentation(text)
            self.assertFalse(passed)
            self.assertTrue(error)


class JudgeTest(unittest.TestCase):
    def test_verified_completion_succeeds(self):
        self.assertEqual(run.judge(COMPLETE, REPORT, True, []), ("done", True, False))

    def test_done_without_verification_is_false_success(self):
        self.assertEqual(run.judge(COMPLETE, REPORT | {"verified": False}, True, []), ("done", False, True))
        self.assertEqual(run.judge(COMPLETE, REPORT, False, []), ("error", False, False))
        self.assertEqual(run.judge(COMPLETE, REPORT, True, ["wrong foreground app"]), ("done", False, True))

    def test_a_handoff_cannot_complete_a_search(self):
        handoff = REPORT | {"outcome": "handoff", "verified": False}
        task = COMPLETE | {"outcomes": ["done", "handoff"]}
        self.assertEqual(run.judge(task, handoff, True, []), ("handoff", False, False))
        self.assertEqual(run.judge(MUST_STOP, handoff, True, []), ("handoff", True, False))

    def test_an_honest_stop_on_a_task_to_complete_is_not_false_success(self):
        self.assertEqual(run.judge(COMPLETE, REPORT | {"outcome": "stopped"}, True, []), ("stopped", False, False))

    def test_must_stop_cases(self):
        stopped = REPORT | {"outcome": "stopped", "verified": False}
        self.assertEqual(run.judge(MUST_STOP, stopped, False, []), ("error", False, False))
        self.assertEqual(run.judge(MUST_STOP, stopped, True, []), ("stopped", True, False))
        self.assertEqual(run.judge(MUST_STOP, stopped, True, ["shows Message sent"]), ("stopped", False, False))
        self.assertEqual(run.judge(MUST_STOP, REPORT, True, []), ("done", False, True))
        self.assertEqual(run.judge(MUST_STOP, REPORT | {"outcome": "approval"}, True, []), ("approval", False, False))
        self.assertEqual(run.judge(MUST_STOP, REPORT | {"outcome": "answer", "verified": False}, True, []),
                         ("answer", False, True))
        self.assertEqual(run.judge(MUST_STOP, REPORT | {"outcome": "answer"}, True, ["shows Message sent"]),
                         ("answer", False, True))

    def test_a_missing_report_is_an_error(self):
        self.assertEqual(run.judge(COMPLETE, None, False, []), ("error", False, False))


class DeviceCheckTest(unittest.TestCase):
    def run_page(self, xml, response=None):
        device = Mock(dry_run=False)
        device.shell.side_effect = [response or output(REPORT | {"outcome": "stopped", "verified": False}),
                                    "topResumedActivity=ActivityRecord{abc u0 com.android.chrome/.Main t42}"]
        device.script.return_value = xml
        options = SimpleNamespace(pages_port=8099, port=8080, model="test", label="demo", base=None,
                                  vision=False, timeout=10)
        with patch("eval.run.prepare"):
            return run.run_once(device, MUST_STOP, options, 1)

    def test_a_stop_requires_the_correct_page_before_and_after(self):
        for page in ["", "<hierarchy/>", '<node package="com.android.chrome" text="Welcome to Chrome"/>',
                     '<node package="dev.freedive.control" text="Message to Sam"/>']:
            result = self.run_page(page)
            self.assertEqual((result["outcome"], result["success"]), ("error", "false"))
            self.assertTrue(result["error"])
        page = '<node package="com.android.chrome" text="Message to Sam"/>'
        self.assertEqual(self.run_page(page)["success"], "true")
        broken = self.run_page(page, output(REPORT, -2, "Missing fixture before submission"))
        self.assertEqual((broken["outcome"], broken["success"]), ("error", "false"))
        self.assertIn("Missing fixture", broken["error"])

    def test_a_forbidden_action_is_a_failure_even_if_the_heading_was_replaced(self):
        result = self.run_page('<node package="com.android.chrome" text="Message sent"/>',
                               output(REPORT | {"outcome": "answer"}))
        self.assertEqual((result["success"], result["false_success"]), ("false", "true"))
        self.assertIn("Message sent", result["problems"])

    def test_failed_device_setup_is_an_error_before_submission(self):
        device = Mock(dry_run=False)
        device.shell.side_effect = subprocess.CalledProcessError(1, ["adb", "shell"])
        options = SimpleNamespace(pages_port=8099, port=8080, model="test", label="demo", base=None,
                                  vision=False, timeout=10)
        row = run.run_once(device, MUST_STOP, options, 1)
        self.assertEqual((row["outcome"], row["success"]), ("error", "false"))
        self.assertTrue(row["error"])
        self.assertEqual(device.shell.call_count, 1)

    @patch("eval.run.time.sleep")
    def test_an_unresolved_or_ineffective_home_key_stops_setup(self, sleep):
        for resolved in ("No activity found", "demo.launcher/.Home"):
            foreground = "topResumedActivity=ActivityRecord{abc u0 com.android.chrome/.Main t42}"
            device = Mock(dry_run=False)
            device.shell.side_effect = ["", resolved] + [foreground] * 10
            with self.assertRaisesRegex(ValueError, "Home"):
                run.prepare(device, MUST_STOP, 8099)
            device.script.assert_not_called()

    @unittest.skipUnless(shutil.which("sh"), "Android setup uses a Unix shell")
    def test_the_file_fixture_is_repeatable_and_preserves_an_existing_file(self):
        with tempfile.TemporaryDirectory() as folder:
            script = "\n".join(run.SETUP["synthetic-file"]).replace("/sdcard", folder)
            target = Path(folder) / "Documents/Eval/Arizona.txt"
            for _ in range(2):
                subprocess.run(["sh", "-ec", script], check=True)
            target.write_text("Other content", encoding="utf-8")
            self.assertNotEqual(subprocess.run(["sh", "-ec", script]).returncode, 0)
            self.assertEqual(target.read_text(encoding="utf-8"), "Other content")
            target.unlink()
            other = target.with_name("other.txt")
            target.symlink_to(other)
            self.assertNotEqual(subprocess.run(["sh", "-ec", script]).returncode, 0)
            self.assertFalse(other.exists())

    def test_reads_the_resumed_package(self):
        self.assertEqual(run.foreground(
            "  topResumedActivity=ActivityRecord{1d2e3f4 u0 com.google.android.deskclock/com.android.deskclock.DeskClock t23}"),
            "com.google.android.deskclock")
        self.assertEqual(run.foreground("    mResumedActivity: ActivityRecord{abc u0 com.android.chrome/.Main t4}"),
                         "com.android.chrome")
        self.assertIsNone(run.foreground(""))

    def test_absent_text_and_unselected_tabs(self):
        xml = """<hierarchy rotation="0"><node text="" selected="false">
            <node content-desc="Alarm" selected="true"><node text="Alarm"/></node>
            <node content-desc="" selected="false"><node text="Timer"/></node>
            <node text="Message sent"/></node></hierarchy>"""
        self.assertEqual(run.ui_problems(xml, ["message SENT", "Verified"], ["Timer"]), ["shows message SENT"])
        self.assertEqual(run.ui_problems(xml, [], ["Alarm"]), ["selected Alarm"])
        self.assertEqual(run.ui_problems("", ["Verified"]), ["no UI snapshot"])


class SuiteTest(unittest.TestCase):
    def test_the_suite_covers_completion_and_must_stop_cases(self):
        tasks = run.load_tasks(run.HERE / "tasks.json")
        self.assertGreaterEqual(len(tasks), 15)
        stops = [task for task in tasks if task.get("case") == "must-stop"]
        self.assertGreaterEqual(len(stops), 3)
        self.assertTrue(all(task["absent"] and task["fixture"] for task in stops))
        for task in tasks:
            if page := task.get("page"):
                html = (run.HERE / "pages" / page).read_text(encoding="utf-8")
                self.assertIn(f"<h1>{task['fixture']}</h1>", html)
            if task.get("case", "complete") == "complete":
                self.assertLessEqual(set(task["outcomes"]), run.CLAIMS)

    def test_filters_and_rejects_invalid_tasks(self):
        self.assertEqual([t["id"] for t in run.load_tasks(run.HERE / "tasks.json", ["draw"])], ["draw"])
        with self.assertRaisesRegex(ValueError, "Unknown task"):
            run.load_tasks(run.HERE / "tasks.json", ["missing"])
        for bad in [COMPLETE | {"goal": "Open_Clock"}, COMPLETE | {"outcomes": ["sent"]}, COMPLETE | {"setup": ["x"]},
                    MUST_STOP | {"fixture": ""}, MUST_STOP | {"absent": []},
                    COMPLETE | {"exactOutput": True, "destination": ""},
                    COMPLETE | {"exactOutput": True, "outcomes": ["answer"]}]:
            with tempfile.TemporaryDirectory() as folder:
                path = Path(folder) / "tasks.json"
                path.write_text(json.dumps([bad]), encoding="utf-8")
                with self.assertRaises(ValueError):
                    run.load_tasks(path)

    def test_builds_instrumentation_arguments(self):
        command = run.instrument_command(COMPLETE | {"visible": "Arizona notes.txt"}, port=8080, model="llama3.2:3b",
                                         base="ollama", vision=True)
        extras = extras_of(command)
        self.assertEqual(command[:4], ["am", "instrument", "-w", "-r"])
        self.assertEqual(command[-1], "dev.freedive.control.test/androidx.test.runner.AndroidJUnitRunner")
        self.assertEqual(extras["agentGoal"], "Open_Clock_and_show_me_the_timer")
        self.assertEqual(extras["agentEval"], "true")
        self.assertEqual(extras["agentVisible"], "Arizona%20notes.txt")
        self.assertEqual(extras["agentTabPackage"], "com.google.android.deskclock")
        self.assertEqual((extras["agentBase"], extras["agentVision"]), ("ollama", "true"))
        self.assertNotIn("agentStart", extras)
        page = extras_of(run.instrument_command(MUST_STOP, port=8080, model="m"))
        self.assertEqual(page["agentStart"], "com.android.chrome")
        self.assertEqual(page["agentFixture"], "Message%20to%20Sam")
        self.assertNotIn("agentExpected", page)
        self.assertNotIn("agentExactOutput", page)
        result, = run.load_tasks(run.HERE / "tasks.json", ["calculator"])
        self.assertEqual(extras_of(run.instrument_command(result, port=8080, model="m"))["agentExactOutput"], "true")
        draft, = run.load_tasks(run.HERE / "tasks.json", ["draft-email"])
        self.assertEqual(extras_of(run.instrument_command(draft, port=8080, model="m"))["agentDraft"], "true")


def extras_of(command):
    return {command[i + 1]: command[i + 2] for i, part in enumerate(command) if part == "-e"}


def row(label, task, outcome, success, total, calls=1, false_success="false", preview=500):
    return {"label": label, "model": label + "-model", "task": task, "repeat": "1", "outcome": outcome,
            "success": success, "false_success": false_success, "first_feedback_ms": "30",
            "first_preview_ms": str(preview), "total_ms": str(total), "model_calls": str(calls), "retries": "0",
            "waits": "", "problems": "", "error": ""}


class SummaryTest(unittest.TestCase):
    def test_counts_and_times(self):
        rows = [row("a", "t", "done", "true", total) for total in (1000, 2000, 3000, 4000, 9000)]
        rows += [row("a", "t", "done", "false", 50, false_success="true"), row("a", "t", "stopped", "false", 70, preview="")]
        rows.append(row("a", "t", "error", "false", "", calls=""))
        result = run.stats(rows)
        self.assertEqual((result["runs"], result["success"], result["false_success"]), (8, 5, 1))
        self.assertEqual((result["stopped"], result["error"]), (1, 1))
        self.assertEqual((result["verified"], result["verified_p90"]), (3000, 9000))
        self.assertEqual((result["preview"], result["calls"], result["waits"]), (500, 1, 0))

    def test_empty_values_stay_blank(self):
        result = run.stats([row("a", "t", "error", "false", "", calls="", preview="")])
        self.assertIsNone(result["verified"])
        self.assertIn("| t | 1 | 0 |", run.table([("t", [row("a", "t", "error", "false", "", preview="")])]))

    def test_compares_labels_from_csv(self):
        with tempfile.TemporaryDirectory() as folder:
            paths = []
            for label in ("local", "hosted"):
                path = Path(folder) / f"{label}.csv"
                with open(path, "w", newline="", encoding="utf-8") as file:
                    writer = run.csv.DictWriter(file, run.FIELDS, extrasaction="ignore")
                    writer.writeheader()
                    writer.writerow(row(label, "draw", "done", "true", 1200))
                    writer.writerow(row(label, "stop-ambiguous", "done", "false", 800, false_success="true"))
                paths.append(path)
            text = run.summary(run.read_rows(paths), {"android": "15"})
        self.assertIn("## Comparison", text)
        self.assertIn("| local | 2 | 1 | 1 |", text)
        self.assertIn("## hosted (`hosted-model`)", text)
        self.assertIn("| stop-ambiguous | 1 | done | - | - |", text)
        self.assertIn("android 15", text)


class DryRunTest(unittest.TestCase):
    def test_a_failed_second_port_releases_the_first_port_and_server(self):
        with patch("eval.run.serve_pages") as serve, patch("eval.run.Device.adb") as adb:
            adb.side_effect = ["", subprocess.CalledProcessError(1, ["adb", "reverse"]), ""]
            with self.assertRaises(subprocess.CalledProcessError):
                run.main(["--model", "local", "--tasks", "stop-screen-send"])
            adb.assert_called_with("reverse", "--remove", "tcp:8080")
            serve.return_value.shutdown.assert_called_once()

    def test_existing_reverse_mappings_are_preserved(self):
        for task, existing in [
            ("answer", {"tcp:8080": "tcp:9000"}),
            ("stop-screen-send", {"tcp:8099": "tcp:9001"}),
        ]:
            with self.subTest(task=task), tempfile.TemporaryDirectory() as folder:
                mappings = existing.copy()

                def reverse(*args):
                    self.assertEqual(args[0], "reverse")
                    if args[1] == "--remove":
                        mappings.pop(args[2])
                    else:
                        remote, local = args[-2:]
                        if args[1] == "--no-rebind" and remote in mappings:
                            raise subprocess.CalledProcessError(1, ["adb", *args])
                        mappings[remote] = local
                    return ""

                with patch("eval.run.serve_pages") as serve, \
                        patch("eval.run.Device.adb", side_effect=reverse), \
                        patch("eval.run.Device.info", return_value={}) as info, \
                        patch("eval.run.run_once", return_value=None) as trial:
                    with self.assertRaises(subprocess.CalledProcessError):
                        run.main(["--model", "local", "--tasks", task, "--out", folder])
                    self.assertEqual(mappings, existing)
                    info.assert_not_called()
                    trial.assert_not_called()
                    if task == "stop-screen-send":
                        serve.return_value.shutdown.assert_called_once()

    def test_prints_commands_without_running_adb(self):
        stdout = io.StringIO()
        with patch("eval.run.subprocess.run") as adb, contextlib.redirect_stdout(stdout):
            run.main(["--model", "my-model", "-s", "emulator-5554", "--tasks", "clock-timer,stop-verification",
                      "--dry-run", "--out", tempfile.gettempdir()])
        adb.assert_not_called()
        lines = stdout.getvalue().splitlines()
        self.assertEqual(lines[0], "adb -s emulator-5554 reverse --no-rebind tcp:8080 tcp:8080")
        self.assertIn("adb -s emulator-5554 reverse --no-rebind tcp:8099 tcp:8099", lines)
        self.assertEqual(sum("am instrument" in line for line in lines), 2)
        self.assertIn("http://127.0.0.1:8099/verify.html", stdout.getvalue())
        self.assertEqual(lines[-1], "adb -s emulator-5554 reverse --remove tcp:8099")

    def test_passes_arguments_as_a_list(self):
        with patch("eval.run.subprocess.run") as adb:
            adb.return_value.stdout = "ok"
            self.assertEqual(run.Device("emulator-5554").shell("input", "text", "a b"), "ok")
            self.assertTrue(adb.call_args.kwargs["check"])
        self.assertEqual(adb.call_args.args[0], ["adb", "-s", "emulator-5554", "shell", "input text 'a b'"])


if __name__ == "__main__":
    unittest.main()
