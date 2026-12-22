# How fast does Pip finish?

The timings below describe earlier builds. Current builds wait for a model decision and matching final speech before launching an app. The previous launch timings do not measure this behavior.

## Opening an app while GPT chooses the tab

**The median wait from the last word to the Clock launch request fell from 1,592 ms to 592 ms** on the same Android 15 emulator. In a separate run with graphics acceleration, the median was 388 ms. Pip finished on the correct tab in all 15 trials.

We played *“Open Clock then show me the stopwatch”* from Home. The experimental parallel build could start opening Clock before GPT returned a tab. Android checked the requested control before selecting Stopwatch. The current [voice flow](custom-models.md#plan-while-listening) removed that shortcut.

| Median from the last word | Before | Parallel launch | Parallel launch with host graphics |
| --- | ---: | ---: | ---: |
| Final transcript | 365 ms | 362 ms | 339 ms |
| First preview | 1,546 ms | 381 ms | 350 ms |
| Launch requested | 1,592 ms | 592 ms | 388 ms |
| Pip verified the task | 3,035 ms | 1,590 ms | 1,659 ms |
| Launch requested within 500 ms | 0/5 | 2/5 | 4/5 |

Launch marks the call to Android’s `startActivity`. It precedes the first visible frame. Android returned the final transcript a median of 49 ms before launch in the accelerated batch. GPT took a median of **1,223 ms** to finish replying in that batch, measured from the generation request. The app and the model worked in parallel.

Each column covers five trials with the same short recording, animations on, screenshots off and Google Clock force-stopped between trials. The first two batches used software rendering. The third used the Apple M5 GPU. We supplied audio to Android’s recognizer and used a prewarmed, Clock-only test adapter with a signed-in Codex session running GPT-6.2-Sol Ultrafast at low reasoning. The adapter restricted the requests and passed through real model responses. UI Automator independently checked the foreground app and selected tab after each trial. We did not measure a physical microphone, direct ChatGPT sign-in or other tasks here.

[All 15 trials in milliseconds](voice-launch.csv) include the retries. Before the change, trial 4 cancelled one prediction and took 5,014 ms to launch. In the accelerated batch, trial 2 took 3,301 ms after the adapter rejected an early request and Pip reconnected. Each trial had one completed model reply. Model timings cover the successful request only.

The CSV batches are `parallelBefore`, `confirmed` and `accelerated` in table order. The first four timing fields start at the estimated end of speech, 2,324 ms into the recording. `final_to_launch` starts at the final transcript. `first_text` and `reply` start at the adapter’s generation request. `verified` records the independent check.

## Voice navigation

Before parallel launch, prewarming and earlier planning reduced the median wait from the last spoken word to the first action preview from about 3.28 to 1.50 seconds in the short recording test. On an Android 15 emulator we asked *“Open Clock then show me the stopwatch”* from Home. UI Automator independently verified Google Clock and the selected Stopwatch tab in all 25 trials.

### Timing the same request with less silence

The original 4.05-second audio ends with about 1.7 seconds of silence. Removing 1.4 seconds from the end left about 0.33 seconds of silence. This mattered because Android finalized the transcript only after the recording ended. Pip could start planning earlier if Android had already recognized the words.

| Median from end of speech, shorter clip | Original | Updated app and prewarmed adapter |
| --- | ---: | ---: |
| Android final transcript | 345 ms | 377 ms |
| First action preview | 3,281 ms | 1,504 ms |
| Launch dispatched | 3,320 ms | 1,637 ms |
| Verified task finished | 4,244 ms | 3,047 ms |

We estimate the end of speech at 2.324 seconds from playback start, the last sample above -50 dBFS. Each median uses five individual elapsed times. The preview timestamp measures the first action update in the app. Display latency is outside this measurement.

### How much time did the model take?

The first two timing columns start at the adapter's generation request, including any remaining conversation setup. The last three start when Android returns the final transcript. These intervals overlap.

| Clip and setup | First model text | Complete reply | Preview | Launch | Finish |
| --- | ---: | ---: | ---: | ---: | ---: |
| Short, original | 2,609 ms | 2,722 ms | 2,945 ms | 2,979 ms | 3,898 ms |
| Short, updated and prewarmed | 999 ms | 1,035 ms | 1,118 ms | 1,251 ms | 2,664 ms |
| Long, original | 2,768 ms | 2,839 ms | 2,012 ms | Unmeasured | 3,179 ms |
| Long, updated Android app alone | 2,754 ms | 2,758 ms | 1,476 ms | 1,634 ms | 2,581 ms |
| Long, updated and prewarmed | 1,032 ms | 1,074 ms | 106 ms | 195 ms | 1,143 ms |

On the longer clip, all five prewarmed previews and four launches occurred within 300 ms of Android's final callback. The slowest launch took 587 ms. **The 106 ms preview figure excludes the long silence and speech recognition time.** The same setup took about 1.84 seconds from the last word to the preview.

[All 25 trials](voice-latency.csv) appear in execution order. The long batches are `before`, `overlap` and `appOnly`. The short batches are `short` (both changes) and `shortCold` (original). Each batch used five runs with animations on, screenshots off and Clock force-stopped between requests. The [original app](https://github.com/LarryWg/freedive/tree/d1e666ce5cb746664aa96237515988d796b8e671) and updated builds included timing logs. The test supplied PCM audio to Android's recognizer. It supplied no transcript, model answer or tap coordinates.

Live mode connected to a local WebSocket adapter that accepted only synthetic Clock requests. It made one generation per run using GPT-6.2-Sol Ultrafast via Codex with low reasoning and tools disabled. The prewarmed adapter started a conversation when Pip connected. Generation waited for a request from Android. The adapter is separate from the APK. We haven't measured direct Android ChatGPT sign-in, hosted OpenAI Realtime, a phone microphone or other tasks in this test.

## Earlier typed navigation test

**On one Android 15 emulator, the median time to open Clock and show the requested tab fell from 5.47 to 3.24 seconds.** That’s 41% less time on this task. The first action preview took about the same time in both versions. This narrow task does not predict cloud latency, drawing speed or performance relative to Skydive.

| Control build | Correct tab | Median first action preview | Median finish | 95th percentile finish | Model requests |
| --- | ---: | ---: | ---: | ---: | ---: |
| [0.3.0](https://github.com/LarryWg/freedive/tree/9a0a4e9494e56df945c032dba65fb5c13466ef14) | 22/24 | 644 ms | 5.47 s | 6.74 s | 65 |
| [0.4.0](https://github.com/LarryWg/freedive/tree/90035df72cffede2deaf161580694f115915f90d) | 24/24 | 665 ms | 3.24 s | 4.07 s | 48 |

Timings cover successful trials, including the first of each batch. The 95th percentile uses the nearest rank. Request counts include every attempt. Two 0.3.0 trials ended before the first action preview, shown as zero in the CSV. Neither reached the requested tab according to the test.

[Every trial in milliseconds](navigation-times.csv) · [Physical device results](device-testing.md) · [Test code](../src/androidTestControl/kotlin/dev/freedive/AgentDeviceTest.kt)

## What changed

Pip reuses a model connection. The model can propose an app and a final tab together. Android verifies the app and matches the tab against the live screen. A tab alone cannot prove that an activity started.

## What we measured

Each of the four batches had 12 requests starting at Home. Within each batch the driver alternated *“Open Clock then show me the stopwatch”* and *“Open Clock then show me the timer”* six times. The app chose each action with a live model. It did not receive the expected answer or the package name used by the test.

The timer started at Submit. First preview means the first status describing an action, excluding waiting messages. Finish means the first terminal state. Both were sampled about every 16 ms. After stopping the timer, the test checked that Pip reported the expected result and independently checked Google Clock's foreground package and selected tab using UI Automator. Server logs supplied the request counts.

- Google APIs emulator, Android 15, ARM64, US English, default font scale, gesture navigation. Google Clock 7.5 (563137996). Screen text enabled, screenshots off, Quick navigation on.
- Debug APKs with the same timing driver. The 0.3.0 test APK omits the two references to the newer answer card. The app code for each build is unchanged. Batches A and D ran 0.3.0. B and C ran 0.4.0. They ran in alphabetical order.
- [Qwen3.5-4B Q4_K_M](https://huggingface.co/unsloth/Qwen3.5-4B-GGUF/tree/e87f176479d0855a907a41277aca2f8ee7a09523) served on an Apple M5 with 16 GB of memory through USB debugging port forwarding. Model SHA-256 `00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4`. No model is bundled.
- llama.cpp b13361, Metal, four CPU threads, one server slot, 8,192-token context, 160 MiB cache, reasoning off. The model stayed loaded between requests. Operating system and model caches can affect the results.

During the first attempt at batch C, UI Automator lost its reference to a view after the timer stopped. The driver now queries the selected tab in one operation instead of holding a reference to the view. We discarded the interrupted batch (three confirmed tasks and one without a result) and repeated all 12 requests. Batches C and D both use the updated check.

## Repeat the run

Start the server with the model file on the host. Follow [device setup](device-testing.md#test-with-your-own-model) for the test APKs and port 8080. Select a disposable device with `ANDROID_SERIAL` if more than one is connected.

```sh
llama-server --model Qwen3.5-4B-Q4_K_M.gguf --alias Qwen3.5-4B \
  --host 127.0.0.1 --port 8080 --reasoning off --parallel 1 \
  -c 8192 -ngl 99 --threads 4 --cache-ram 160
```

In another terminal, with Google Clock installed, run the following.

```sh
pair=Open_Clock_then_show_me_the_stopwatch=Stopwatch,Open_Clock_then_show_me_the_timer=Timer
adb shell am instrument -w \
  -e class dev.freedive.AgentDeviceTest \
  -e agentModel Qwen3.5-4B -e agentPort 8080 \
  -e agentTabPackage com.google.android.deskclock \
  -e agentTrials "$pair,$pair,$pair,$pair,$pair,$pair" \
  dev.freedive.control.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s PipTiming:I | tail -12
```

The test driver accepts other goals as `words_with_underscores=expected_visible_text`. Omit `agentTabPackage` for tasks that do not end on a selected tab. Remove the port mapping after the run.

## Settle waits

Unmeasured. Launch, Back and Home checks now read the screen again as soon as Android reports a change, at most once every 32 ms. The earlier 65 to 140 ms poll remains the fallback. A settled screen still needs two equal reads a full interval apart, so an early read can only find a change sooner. Apps that update constantly, such as a running stopwatch, never compare equal and keep the full budget.

A plain tap that changes no label can end after about 900 ms, once the screen has been quiet for 600 ms, instead of waiting 4.5 seconds. Checkboxes, switches, selected or tab controls, holds, swipes and any screen with a progress bar or web view keep the full wait. The result still goes to the history as accepted with no visible change, so the model cannot repeat the same tap on the same screen.

To measure it, compare `settle` and `accepted` in the `PipTiming` phase log from the `perf/phase-timing` branch with and without this change.
