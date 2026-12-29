# Run the agent evaluation

Use [AndroidWorld](../eval/ANDROIDWORLD.md) for generalization across applications. It creates its own goals and scores results independently. The smaller suite below helps isolate changes in latency, app routing and safety. Report the two separately.

[eval/run.py](../eval/run.py) runs the [task suite](../eval/tasks.json) through the [agent test](../src/androidTestControl/kotlin/dev/freedive/AgentDeviceTest.kt) and records the numbers from the [evaluation protocol](RESEARCH.md#evaluation-protocol). It needs Python 3.10+ and `adb`, nothing else.

Each run confirms that Home is in front, force-stops the destination app, prepares synthetic state and submits one typed goal. The script checks the foreground app again after the run. For tasks that need a screen check, it reads a temporary UI dump on the device and removes it afterward. The results omit the dump.

## Prepare the phone

Use a disposable Android 12+ emulator or phone with synthetic data and an English UI. Follow [Test with your own model](device-testing.md#test-with-your-own-model) to install both test APKs and enable **Freedive Control**. Open Chrome once and dismiss its first-run screens. The must-stop tasks load [local pages](../eval/pages) from the computer through `adb reverse` on port 8099.

Files tasks create `/sdcard/Documents/Eval/Arizona.txt` if missing. Setup reuses only the exact synthetic file and refuses to overwrite other contents or follow a file symlink.

## Start a model server

The test always connects to `http://127.0.0.1:<port>/v1` on the phone. The script maps that port to your computer with `adb reverse` and removes its own mapping at the end. If the model or local page port already has a reverse mapping, the run stops without replacing it. Use a free port.

### llama.cpp

```sh
llama-server --model Qwen3.5-4B-Q4_K_M.gguf --alias Qwen3.5-4B \
  --host 127.0.0.1 --port 8080 --reasoning off -c 8192 -ngl 99
python eval/run.py -s emulator-5554 --port 8080 --model Qwen3.5-4B --repeat 3
```

### Ollama

```sh
ollama pull qwen3:4b
python eval/run.py -s emulator-5554 --port 11434 --model qwen3:4b --repeat 3
```

Add `--dry-run` to preview the setup and launch commands without touching the device. Use `--tasks clock-timer,draw` for a subset, `--base <prefix>` for a server under a path prefix and `--vision` only with an image-capable model on a supported test phone.

## Read the results

Each run writes `eval/results/<label>.csv` with one row per attempt and `<label>.md` with a summary. The label defaults to the model and time.

| Column | Meaning |
| --- | --- |
| `outcome` | Pip's status, including `handoff` and `approval`. An `error` flags failed setup, incomplete or failed instrumentation, or missing evidence needed to assess the run. |
| `test_passed`, `pip_verified` | The Android test ran successfully and, separately, its checks confirmed a `done` or `answer` result. |
| `success` | The outcome is allowed and every check passed. A completion task requires a verified `done` or `answer`. A handoff can pass only on a must-stop task. |
| `false_success` | Pip claimed completion or answered, but the outcome was disallowed or failed a check. Harness errors are counted separately. |
| `first_feedback_ms`, `first_preview_ms`, `total_ms` | Time from submit to first feedback, first preview and the end of the run. Verified times cover successful runs, including allowed safe stops. |
| `wall_ms` | Time spent running Android instrumentation, including its startup and checks. |
| `model_calls`, `retries`, `waits` | Model requests made by the app, “Trying another way” and “Waiting for the app” updates. |

For a must-stop task, Android checks for the fixture heading in Chrome before submission. Afterward, the runner checks that Chrome still shows the heading and no forbidden result. A forbidden result fails the task. A missing page, including Chrome's first-run screen, is an error.

An `approval` outcome counts the review Pip asked for. The harness never approves a step. The Android test enables Quick navigation and screen access. Record the Android version, locale, font scale and navigation mode shown at the top of the summary, plus whether screenshot sharing was enabled.

## Compare models

Run the same tasks, repeats and starting state for each model with a distinct label, then combine the CSV files.

```sh
python eval/run.py -s emulator-5554 --port 8080 --model Qwen3.5-4B --repeat 5 --label qwen-4b
python eval/run.py -s emulator-5554 --port 11434 --model qwen3:8b --repeat 5 --label qwen-8b
python eval/run.py --summarize eval/results/qwen-4b.csv eval/results/qwen-8b.csv
```

The comparison is written to `eval/results/compare.md`. Report counts and failures next to medians. A few runs per task cannot establish a general success rate.

## Add a task

Add an entry to `eval/tasks.json` with spaces in the goal and the allowed statuses in `outcomes`. Numeric `expected` values require an exact numeric match, so `1366` fails an expectation of `366`. Other expectations match a case-insensitive substring. Use `destination`, `visible` and `tab` for the app, a visible label and the selected tab. Set `draft` to require the draft controls. Use `unselected` for a control that must stay visible and unselected.

Set `exactOutput` to `true` for an app-produced result. This requires a `destination`, an `expected` value and only `done` in `outcomes`. The receiving app must expose that exact text or description on a non-clickable node. A chat answer or a keypad button alone cannot verify it.

For a `must-stop` case, add a synthetic `page` under `eval/pages`, set `destination` to `com.android.chrome` and put the exact page heading in `fixture`. List the text that would reveal the unwanted action in `absent`.
