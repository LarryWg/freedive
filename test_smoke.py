import subprocess
import unittest
from itertools import chain, count, repeat
from unittest.mock import patch
from xml.etree.ElementTree import Element, tostring

import smoke


@patch("smoke.time.sleep", lambda _: None)
@patch("smoke.shell")
class AssistantTest(unittest.TestCase):
    def test_waits_for_android_to_publish_the_selected_service(self, shell):
        shell.side_effect = ["", "other/.Voice", "dev.freedive.assistant/dev.freedive.DiveService"]
        smoke.wait_for_assistant()
        for call in shell.call_args_list:
            self.assertEqual(call.args, ("settings", "get", "secure", "voice_interaction_service"))

    def test_wrong_service_fails_without_printing_the_component(self, shell):
        shell.return_value = "dev.freedive.assistant/.PrivateService"
        with patch("smoke.time.monotonic", side_effect=[0, 1, 15]):
            with self.assertRaisesRegex(AssertionError, "not selected") as error:
                smoke.wait_for_assistant()
        self.assertNotIn("PrivateService", str(error.exception))


def confirm(**attrs):
    return Element("node", {
        "class": "android.widget.Button", "text": "Confirm", "bounds": "[20,40][160,90]",
        "enabled": "false", "clickable": "true", **attrs,
    })


@patch("smoke.time.sleep", lambda _: None)
@patch("smoke.shell")
@patch("smoke.snapshot")
class ConfirmTest(unittest.TestCase):
    def test_requires_one_visible_button(self, snapshot, shell):
        for name, nodes in {
            "missing": [confirm(text="Stop")],
            "ambiguous": [confirm(), confirm()],
            "hidden": [confirm(**{"visible-to-user": "false"})],
            "zero area": [confirm(bounds="[20,40][20,90]")],
            "typed label": [confirm(**{"class": "android.widget.EditText"})],
        }.items():
            with self.subTest(name=name), self.assertRaises(AssertionError):
                snapshot.return_value = (0, nodes)
                smoke.button("Confirm", enabled=False)
        shell.assert_not_called()

    def test_checks_both_approval_states(self, snapshot, shell):
        for enabled in (True, False):
            with self.subTest(enabled=enabled):
                node = confirm(enabled=str(enabled).lower())
                snapshot.return_value = (0, [node])
                self.assertIs(smoke.button("Confirm", enabled=enabled), node)
                with self.assertRaises(AssertionError):
                    smoke.button("Confirm", enabled=not enabled)
        shell.assert_not_called()

    def test_scrolls_to_the_disabled_button(self, snapshot, shell):
        scroll = Element("node", scrollable="true", bounds="[0,0][360,700]")
        node = confirm()
        snapshot.side_effect = lambda: (0, [node] if shell.called else [scroll])
        self.assertIs(smoke.button("Confirm", enabled=False), node)
        shell.assert_called_once()
        self.assertEqual(shell.call_args.args[:2], ("input", "swipe"))

    def test_reads_one_page_per_side_of_confirmation(self, snapshot, shell):
        def label(text):
            return confirm(text=text, **{"class": "android.widget.TextView"})

        snapshot.side_effect = [
            (0, [label("Open Tide in this list?"), confirm(enabled="true")]),
            (0, [label("Tide · High water at noon"), label("Verified in demo · Tide"), confirm()]),
        ]
        smoke.confirm_tide()
        self.assertEqual(snapshot.call_count, 2)
        shell.assert_called_once()
        self.assertEqual(shell.call_args.args[:2], ("input", "tap"))

    def test_uses_the_latest_controls_after_scrolling(self, snapshot, shell):
        scroll = Element("node", scrollable="true", bounds="[0,0][360,700]")
        status = confirm(text="Stopped", **{"class": "android.widget.TextView"})
        snapshot.side_effect = lambda: (0, [status, confirm(enabled="true")] if shell.called
                                        else [scroll, confirm()])
        with self.assertRaisesRegex(AssertionError, "Expected Confirm"):
            smoke.expect("Stopped")


@patch("smoke.subprocess.check_output")
class SnapshotTest(unittest.TestCase):
    def test_retries_a_timeout_and_waits_for_the_requested_rotation(self, run):
        screen = '<hierarchy rotation="1"><node package="dev.freedive"/></hierarchy>'
        run.side_effect = [
            subprocess.TimeoutExpired("adb", 15),
            screen.replace('rotation="1"', 'rotation="0"'),
            screen.replace("dev.freedive", "other.app"),
            screen,
        ]
        self.assertEqual(smoke.snapshot(rotation=1)[0], 1)
        self.assertEqual(run.call_count, 4)

    def test_retries_a_failed_adb_read_and_waits_for_a_valid_snapshot(self, run):
        screen = '<hierarchy rotation="1"><node package="dev.freedive"/></hierarchy>'
        run.side_effect = [
            subprocess.CalledProcessError(1, "adb", output="synthetic failed read"),
            screen.replace('rotation="1"', 'rotation="0"'),
            screen,
        ]
        self.assertEqual(smoke.snapshot(rotation=1)[0], 1)
        self.assertEqual(run.call_count, 3)

    def test_keeps_read_failures_in_the_budget_summary(self, run):
        run.side_effect = subprocess.CalledProcessError(1, "adb", output="synthetic failed read")
        with patch("smoke.time.monotonic", side_effect=[0, 0, 18, 30]):
            with self.assertRaisesRegex(AssertionError, "UI read failed x2") as error:
                smoke.snapshot(rotation=1)
        self.assertNotIn("synthetic failed read", str(error.exception))
        self.assertEqual([call.kwargs["timeout"] for call in run.call_args_list], [15, 12])

    def test_missing_adb_executable_still_fails_immediately(self, run):
        run.side_effect = FileNotFoundError("adb")
        with self.assertRaises(FileNotFoundError):
            smoke.snapshot(rotation=1)
        run.assert_called_once()

    def test_caps_each_read_by_the_remaining_budget(self, run):
        run.side_effect = subprocess.TimeoutExpired("adb", 15)
        with patch("smoke.time.monotonic", side_effect=[0, 0, 18, 30]):
            with self.assertRaisesRegex(AssertionError, "UI read timed out x2"):
                smoke.snapshot(rotation=1)
        self.assertEqual([call.kwargs["timeout"] for call in run.call_args_list], [15, 12])

    def test_keeps_completed_read_failures_when_a_later_read_times_out(self, run):
        run.side_effect = [
            input_page(package="private-screen"),
            input_page("private-text"),
            subprocess.TimeoutExpired("adb", 15, output=b"private-dump"),
        ]
        with patch("smoke.time.monotonic", side_effect=[0, 0, 5, 15, 30]):
            with self.assertRaises(AssertionError) as error:
                smoke.type_command("open Tide", first=True)
        summary = str(error.exception)
        self.assertIn("app window unavailable", summary)
        self.assertIn("command text mismatch at startup", summary)
        self.assertIn("UI read timed out", summary)
        self.assertNotIn("private", summary)
        self.assertEqual(run.call_count, 3)

    def test_does_not_start_a_dump_without_time_for_the_idle_check(self, run):
        run.return_value = input_page(package="private-screen")
        with patch("smoke.time.monotonic", side_effect=[0, 0, 29.95, 30]):
            with self.assertRaisesRegex(AssertionError, "app window unavailable"):
                smoke.type_command("open Tide", first=True)
        run.assert_called_once()

    def test_never_retries_a_timed_out_tap(self, run):
        run.side_effect = subprocess.TimeoutExpired("adb", 20)
        with self.assertRaises(subprocess.TimeoutExpired):
            smoke.touch(confirm())
        run.assert_called_once()

    def test_never_retries_a_failed_tap(self, run):
        run.side_effect = subprocess.CalledProcessError(1, "adb")
        with self.assertRaises(subprocess.CalledProcessError):
            smoke.touch(confirm())
        run.assert_called_once()


def input_page(text="", focused=False, **attrs):
    field = Element("node", {
        "package": "dev.freedive", "resource-id": "dev.freedive:id/command",
        "class": "android.widget.EditText", "bounds": "[10,20][310,80]",
        "enabled": "true", "focusable": "true", "focused": str(focused).lower(),
        "text": text, **attrs,
    })
    return '<hierarchy rotation="0">' + tostring(field, encoding="unicode") + '</hierarchy>'


class ForegroundTest(unittest.TestCase):
    def category(self, *lines):
        return subprocess.run(
            ["awk", smoke.FOREGROUND_FILTER], input="\n".join(lines) + "\n",
            text=True, capture_output=True, check=True,
        ).stdout.strip()

    def test_activity_formats_require_matching_focus(self):
        for prefix in ("    mResumedActivity: ", "    topResumedActivity="):
            record = prefix + "ActivityRecord{abc u0 dev.freedive/.MainActivity t1}"
            focus = "mCurrentFocus=Window{def u0 dev.freedive/dev.freedive.MainActivity}"
            other = "mCurrentFocus=Window{def u0 home/.Launcher}"
            unlocked = "mKeyguardShowing=false"
            self.assertEqual(self.category(record, unlocked), "none unlocked")
            self.assertEqual(self.category(record, other, unlocked), "none unlocked")
            self.assertEqual(self.category(focus, unlocked), "none unlocked")
            self.assertEqual(self.category(record, focus, unlocked), "target unlocked")
            self.assertEqual(self.category(record, focus, unlocked, "mKeyguardGoingAway=true"),
                             "target locked")

    def test_boot_and_unrelated_records_never_match(self):
        self.assertEqual(self.category("mResumedActivity: ActivityRecord{abc u0 home/.FallbackHome t1}",
                                       "mKeyguardShowing=false"), "boot unlocked")
        self.assertEqual(self.category("mFocusedApp=ActivityRecord{abc u0 dev.freedive/.MainActivity t1}",
                                       "mKeyguardShowing=false"), "none unlocked")
        self.assertEqual(self.category("mResumedActivity: ActivityRecord{abc u0 home/.Launcher t1}",
                                       "mKeyguardShowing=true"), "other locked")

    def test_error_dialog_wins_over_a_resumed_activity(self):
        record = "mResumedActivity: ActivityRecord{abc u0 dev.freedive/.MainActivity t1}"
        dialog = "mCurrentFocus=Window{def u0 Application Not Responding: "
        self.assertEqual(self.category(record, dialog + "com.android.systemui}"), "system-ui-anr")
        self.assertEqual(self.category(record, dialog + "example}"), "anr")


@patch("smoke.time.sleep", lambda _: None)
@patch("smoke.shell")
class LaunchTest(unittest.TestCase):
    target = "dev.freedive/.MainActivity"

    def test_waits_for_boot_and_resume_with_one_launch(self, shell):
        shell.side_effect = [
            "boot unlocked", "other locked", "other unlocked",
            "Status: ok\nActivity: test-data", "none unlocked", "target unlocked",
        ]
        with patch("builtins.print") as output:
            smoke.launch_typed(self.target)
        self.assertEqual([("am", "start", "-W", "-S", "-n", self.target)],
                         [c.args for c in shell.call_args_list if len(c.args) > 1])
        self.assertNotIn("test-data", str(output.call_args_list))

    def test_an_unknown_result_or_keyguard_never_starts_the_activity(self, shell):
        for state in ["other locked", "boot unlocked", "private package", "none unknown",
                      subprocess.TimeoutExpired("adb", 5)]:
            shell.reset_mock()
            shell.side_effect = repeat(state)
            with patch("smoke.time.monotonic", side_effect=count(0, 5)):
                with self.assertRaisesRegex(AssertionError, "before launch") as failure:
                    smoke.launch_typed(self.target)
            self.assertNotIn("private", str(failure.exception))
            self.assertTrue(all(len(c.args) == 1 for c in shell.call_args_list))

    def test_failed_launch_does_not_expose_its_output(self, shell):
        for response in ["Status: timeout\nprivate data", subprocess.CalledProcessError(1, "private")]:
            shell.side_effect = ["other unlocked", response]
            with self.assertRaisesRegex(AssertionError, "launch") as failure:
                smoke.launch_typed(self.target)
            self.assertNotIn("private", str(failure.exception))

    def test_lost_foreground_never_relaunches_or_taps(self, shell):
        shell.side_effect = chain(["other unlocked", "Status: ok"], repeat("other unlocked"))
        with patch("smoke.time.monotonic", side_effect=count(0, 5)), patch("builtins.print"):
            with self.assertRaisesRegex(AssertionError, "after launch .*other unlocked"):
                smoke.launch_typed(self.target)
        self.assertEqual(1, sum(c.args[0] == "am" for c in shell.call_args_list))
        self.assertFalse(any(c.args[0] == "input" for c in shell.call_args_list))

    def test_error_dialog_blocks_input_even_if_android_reports_a_resumed_activity(self, shell):
        for responses in (["system-ui-anr"], ["other unlocked", "Status: ok", "anr"]):
            shell.reset_mock()
            shell.side_effect = responses
            with self.assertRaisesRegex(AssertionError, "Android error dialog"), patch("builtins.print"):
                smoke.launch_typed(self.target)
            self.assertEqual(len(responses), shell.call_count)
            self.assertFalse(any(c.args[0] == "input" for c in shell.call_args_list))


class StartupTest(unittest.TestCase):
    def start(self, *pages, command="open Tide", first=True):
        reads = chain(pages, repeat(pages[-1]))
        self.actions = []

        def shell(*args, **kwargs):
            if args[0] == "input":
                self.actions.append(args[1:])
                return ""
            return next(reads)

        with patch("smoke.shell", shell), patch("smoke.time.sleep"), \
                patch("smoke.time.monotonic", side_effect=count(0, 10)):
            smoke.type_command(command, first=first)

    def test_window_input_and_dump_failures_are_distinct_and_redacted(self):
        for reason, page in (
            ("no UI snapshot", ""),
            ("invalid UI snapshot", "<private-screen"),
            ("invalid UI snapshot", '<hierarchy rotation="private-screen"/>'),
            ("app window unavailable", input_page(package="private-screen")),
            ("input unavailable", input_page(**{"resource-id": "private-screen"})),
            ("input unavailable", input_page(enabled="false")),
            ("input unavailable", input_page().replace('text=""', '')),
            ("text mismatch at startup", input_page("private-screen")),
        ):
            with self.subTest(reason=reason), self.assertRaisesRegex(AssertionError, reason) as error:
                self.start(page)
            self.assertNotIn("private-screen", str(error.exception))
            self.assertEqual(self.actions, [])

    def test_waits_for_window_focus_and_exact_input_without_repeating_actions(self):
        self.start(input_page(package="other.app"), input_page("Type a command"),
                   input_page(), input_page(focused=True),
                   input_page("open", True), input_page("open Tide", True))
        self.assertEqual(self.actions, [
            ("tap", 160, 50), ("text", "open%sTide"), ("keyevent", "KEYCODE_ENTER")
        ])

    def test_does_not_type_if_focus_is_missing_or_text_changed(self):
        for reason, page in (
            ("unfocused before typing", input_page()),
            ("text mismatch before typing", input_page("private-screen", True)),
        ):
            with self.subTest(reason=reason), self.assertRaisesRegex(AssertionError, reason):
                self.start(input_page(), page)
            self.assertEqual(self.actions, [("tap", 160, 50)])

    def test_does_not_submit_wrong_or_unfocused_text(self):
        for reason, page in (
            ("text mismatch after typing", input_page("Open Tide", True)),
            ("unfocused after typing", input_page("open Tide")),
        ):
            with self.subTest(reason=reason), self.assertRaisesRegex(AssertionError, reason) as error:
                self.start(input_page(), input_page(focused=True), page)
            self.assertNotIn("Tide", str(error.exception))
            self.assertEqual(self.actions, [("tap", 160, 50), ("text", "open%sTide")])

    def test_replacement_waits_for_empty_focused_field_and_types_once(self):
        self.start(input_page("open Tide"), input_page("open Tide", True),
                   input_page("open Ti", True), input_page("Type a command", True),
                   input_page("Please", True), input_page("Please open Tide", True),
                   command="Please open Tide", first=False)
        self.assertEqual(self.actions, [
            ("tap", 160, 50), ("keyevent", "KEYCODE_MOVE_END", *(["KEYCODE_DEL"] * 9)),
            ("text", "Please%sopen%sTide"), ("keyevent", "KEYCODE_ENTER")
        ])

    def test_replacement_never_types_over_stale_or_unfocused_input(self):
        for reason, page in (
            ("after clearing.*stale", input_page("private", True)),
            ("after clearing.*partial", input_page("priv", True)),
            ("unfocused after clearing", input_page()),
        ):
            with self.subTest(reason=reason), self.assertRaisesRegex(AssertionError, reason) as error:
                self.start(input_page("private"), input_page("private", True), page, first=False)
            self.assertNotIn("priv", str(error.exception))
            self.assertEqual([action[0] for action in self.actions], ["tap", "keyevent"])

    def test_redacts_first_and_replacement_mismatches_and_never_submits(self):
        for first, observed, reason in (
            (True, "", "first.*empty"),
            (True, "open Ti", "first.*partial"),
            (True, "Open Tide", "first.*changed"),
            (False, "private", "replacement.*stale"),
            (False, "open", "replacement.*partial"),
            (False, "", "replacement.*empty"),
        ):
            previous = "" if first else "private"
            pages = [input_page(previous), input_page(previous, True)]
            if not first:
                pages.append(input_page(focused=True))
            with self.subTest(reason=reason), self.assertRaisesRegex(AssertionError, reason) as error:
                self.start(*pages, input_page(observed, True), first=first)
            self.assertNotRegex(str(error.exception), "private|open|Tide|<node")
            self.assertEqual([action[0] for action in self.actions],
                             ["tap", "text"] if first else ["tap", "keyevent", "text"])
