# How fast does Pip finish?

## AndroidWorld on the rebuilt Control loop

On December 21, 2026, we compared two local builds on an experimental Android 14 subset of [AndroidWorld](https://github.com/google-research/android_world/tree/55ddaf5edc6f6c25673aed343907d5b9dca66f84). These results apply to the frozen APKs. Later changes to row memory, available image tools and verification after scrolling have separate emulator checks.

The host was an Apple M5 with 16 GB RAM. Each task started on a fresh Pixel 6 emulator clone at 1080 × 2400, 420 dpi and 60 Hz with four virtual cores and 3 GiB RAM. Android 14 enables window capture. This differs from the standard Android 13 setup. The driver typed a generated synthetic goal and attached the current screen through Pip. Both OpenAI models used low reasoning effort, high image detail and a buffered relay over the host network. Pip had 90 seconds and 20 turns. No one approved or finished a step for it.

| APK and input | Terra 6.1 development | Astra 6.3 development | Terra 6.1 held out | Astra 6.3 held out |
| --- | ---: | ---: | ---: | ---: |
| Original `a6e53406846f`, controls and images | 0/12 | 0/12 | 0/8 | 0/8 |
| Rebuild `077acef37185`, controls and images | 5/12 | 5/12 | 1/8 | 2/8 |
| Rebuild, controls only | 2/12 | 2/12 | Untried | Untried |

The table counts all attempts, including five delivery failures and three setup or grading errors. Of 104 attempts, 96 had a usable score. A pass requires a full AndroidWorld score and a completion or answer from Pip. Among the 31 scored pairs with identical models, seeds and goals and images enabled, tasks reaching dispatch rose from 3 to 26 and passes rose from 0 to 11. Some starting screens differed. All three held-out passes were answers. No held-out attempt verified a requested state change. Held-out families used different seeds and could share apps with development. This small comparison cannot establish an overall AndroidWorld success rate.

Across 38 scored rebuild attempts with images, sampled feedback took 75 / 277 ms. The first parsed model operation took 2,631 / 4,220 ms (34 trials) and first dispatch took 2,665 / 5,101 ms (30 trials). Successful finishes took 16,379 / 28,388 ms (13 trials). Times are median / nearest-rank p95 from Submit. Waiting for a full network response is included. There were 149 model calls and 92 Android acknowledgements for 92 dispatches. Independent grading agreed with 13 of 13 completion claims with images and four of five without images. No attempt stopped at a review card.

See [the evaluation procedure](../eval/ANDROIDWORLD.md) and [the Android journey tests](synthetic-evaluation.md#test-a-whole-task). A local launch avoids the model call and uses a separate timing protocol.

## Six tasks that change app state

The [model guide](custom-models.md#pick-a-model-for-phone-tasks) uses a later development comparison on December 21, 2026. Both models ran on the same Android 14 emulator configuration, with APK `fb3ac932f6b7`, AndroidWorld `55ddaf5edc6f`, the initial screen, image sharing, 90 seconds and 20 turns per task. The paired attempts used the same generated goals. Each pass required both a completion report and a full independent state score. None involved manual intervention.

| Task family | Seed | GPT-6.3 Astra | GPT-6.1 Terra |
| --- | ---: | --- | --- |
| SimpleDrawProCreateDrawing | 1974032691 | Stopped | Asked for help |
| VlcCreatePlaylist | 1145351882 | Stopped | Asked for help |
| ExpenseAddSingle | 1611824198 | Pass | Asked for help |
| OsmAndFavorite | 1956972741 | Stopped | Asked for help |
| ClockTimerEntry | 1921930516 | Pass | Stopped |
| RecipeAddSingleRecipe | 1548876944 | Pass | Pass |

Astra completed 3 of 6 and Terra completed 1 of 6. These are single attempts on six development goals with an earlier build. There is no fresh held-out comparison for this version. The earlier held-out results above remain separate. No trial here establishes hands-free reliability or ranks untested models.

## Local launch through the new control loop

On December 21, 2026, a local Android 15 emulator opened Clock from Home on 12 of 12 trials with each build. The test required the requested app in front and a matching terminal status. No model call was made. This measures one direct Android operation. It says little about the cost of reasoning over an unfamiliar app.

| Time from submit, median / p95 in ms | Previous build | New loop |
| --- | ---: | ---: |
| First status sampled | 58.5 / 103 | 61 / 74 |
| First action preview sampled | 94.5 / 144 | 88.5 / 114 |
| Verified completion | 539.5 / 926 | 397.5 / 592 |

Median completion improved by 142 ms. The first status took 2.5 ms longer at the median and the preview appeared 6 ms sooner. With 12 runs, nearest-rank p95 is the slowest observation. The driver samples views on the Android main thread. A view containing text does not establish the instant it first reached the display.

Pip also records internal timestamps relative to task start. The first frame commit took 44 / 65 ms before and 47.5 / 60 ms after. The launch was dispatched in 116.5 / 156 ms before and 91.5 / 126 ms after. Pip prepares the app list while the panel is open and checks the actual destination again at launch. These times exclude the delay before the task starts.

The [24 records](local-launches.csv) cover four blocks of six in previous, new, new, previous order. The host was an Apple M5 with 16 GB RAM. The emulator ran Android 15 build `AE3A.240806.043` at 1080 x 2400, 420 dpi, with animations off and Clock 7.5 (563137996). The builds came from local work at `5eb6c77`, including uncommitted changes. APK SHA-256 prefixes were `a6e53406846f` and `077acef37185`. Both used test APK `40712b876e97`.

To repeat, use [AgentDeviceTest](../src/androidTestControl/kotlin/dev/freedive/AgentDeviceTest.kt) on a disposable emulator with Quick navigation and screen access. Set `agentTrials` to six comma-separated copies of `Open_Clock=Clock` and `agentPackages` to the corresponding six launcher package names. The local endpoint served a model listing with ID `local-no-inference`. Check the server log for zero inference requests. Keep the driver, launcher and starting screen the same in all four blocks.

## Earlier Continuous Control trials on Android 15

These trials describe the earlier planner, available through Classic mode. An exact installed app name and an unambiguous requested tab could take a local path. Spoken actions waited for a final transcript.

### Matched navigation trials

Each row covers twelve typed requests. Times in milliseconds show median / nearest-rank p95. With twelve trials the p95 is the slowest sample. See [all 72 attempts](continuous-navigation.csv), including failures.

| Task and build | First status | First action preview | Terminal status | Verified | Inference calls |
| --- | ---: | ---: | ---: | ---: | ---: |
| Open Clock, main | 23.5 / 38 | 227.5 / 299 | 764 / 1,016 | 12/12 | 12 |
| Open Clock, updated | 24.5 / 53 | 81.5 / 152 | 510.5 / 628 | 12/12 | 0 |
| Alternate two tabs, main | 23.5 / 64 | 429.5 / 1,726 | 1,573.5 / 3,860 | 6/12 | 24 |
| Alternate two tabs, updated | 34.5 / 65 | 104 / 159 | 864 / 1,032 | 12/12 | 0 |
| Vary the wording, main | 26 / 42 | 525 / 1,670 | 1,502 / 2,512 | 7/12 | 19 |
| Vary the wording, updated | 28 / 49 | 494.5 / 1,784 | 1,185 / 2,660 | 12/12 | 11 |

The comparison uses main at `f21c77b` with test instrumentation and a development snapshot of Continuous Control. The host was an Apple M5 with 16 GB of memory. Both ran on the same ARM64 Android 15 Google APIs emulator (AE3A.240806.043), host graphics, 1080 × 2400, 420 dpi, gesture navigation, default type size and 1× animation settings. Clock was version 7.5 (563137996). Agent mode and Quick navigation were on. Still images and live streaming were off.

The launch test used a scripted loopback response with a 120 ms delay. The other two groups used real text inference from Qwen3.5-4B Q4_K_M on the test host via the compatible endpoint. The emulator was in airplane mode, with an adb reverse port for the local server. We started llama.cpp b13361 with one slot, 8,192 context tokens, reasoning off, temperature 0 and seed 42. Each group began with a fresh model server. Subsequent calls could reuse its prompt cache. The app requires no test server when connected to a supported provider.

The [device driver](../src/androidTestControl/kotlin/dev/freedive/AgentDeviceTest.kt) enters a request in Pip and starts the timer at submission. It polls the visible text, including status, preview and final response, at roughly 16 ms intervals. It then checks the foreground package and, for the tab groups, a selected row or descendant in Clock. Returning a matching string alone cannot pass. The first varied batch had one failed request with no preview. The preview statistics use the other eleven and the terminal statistics include all twelve. The CSV repeats the group call count on each row. Model listings are excluded.

Clock was force-stopped at the start of a batch. The tab groups requested Stopwatch then Timer in alternation, beginning on Timer. Some successful trials needed no change because the previous attempt had left the target selected. On main the model said Stopwatch was selected six times while Timer remained selected. The updated build verified all twelve targets. These are development cases in one app. They do not estimate performance across unfamiliar apps.

Pip still needs to wait for Android. Median dispatch to arrival was 402 ms for the local launch. The tab group took another 64.5 ms from gesture dispatch to verified selection. In the varied group, eleven requests used the model. From request start, median / p95 was 178 / 1,354 ms to the first text and 418 / 1,617 ms to an accepted proposal. A first token cannot trigger an action. The 300 ms goal remains out of reach for many model-backed turns. Both the status delay and the long tail deserve further work.

### Selecting a tab on the current screen

On Android 16, we asked Pip to tap a named tab in an app with three tabs. The app reported one selected item and a complete single-choice collection. We typed through Pip's panel with Quick navigation and screen access on. Each APK ran 12 times in four blocks of six, in the order earlier, revised, revised, earlier. The host was an Apple M5 with 16 GB. The ARM64 emulator used 720 x 1600, 280 dpi and disabled system animations. Both APKs used the same loopback driver, which supplied an immediate simulated selection proposal if asked.

| From task start, median / p95 ms | Earlier | Revised |
| --- | ---: | ---: |
| First frame committed | 27.5 / 89 | 23.5 / 35 |
| First proposal | 74 / 249 | 37.5 / 51 |
| Preview | 83 / 263 | 43.5 / 59 |
| Dispatch | 140 / 326 | 87 / 113 |
| Task end | 180 / 388 | 123.5 / 150 |
| Verified selections | 12/12 | 12/12 |
| Inference requests | 12 | 0 |

The earlier build waited for a reply. The revision matched one explicit control against the whole tree, previewed the operation and read the new selection twice. The regression tests in `AgentSessionTest` cover an unchanged tab, opt-out and the successful local path. The table isolates Android and loopback overhead. A provider on a real network adds its own latency.

### Searching the current app

We entered a literal search through the floating panel on Android 15. The app had one empty, enabled search field and published results about two seconds after submission. Quick navigation, screen access and vision were enabled. We left the one-shot attachment off. The emulator used 720 x 1600, 280 dpi and disabled animations on an Apple M5 with 16 GB. A separate Android 16 emulator was running instrumentation throughout. The same test APK replied immediately to any planner request over loopback. It checked the submission count and result in the underlying app.

Each build ran twelve times. Blocks of three followed the order ABBA BAAB, with A the earlier build. Times start at task acceptance. The first proposal here means an executable text-entry proposal. The earlier request to inspect the screen does not count. With twelve samples the nearest-rank p95 is the largest value.

| Median / p95 ms | Earlier | Revised |
| --- | ---: | ---: |
| First frame committed | 33.5 / 109 | 36.5 / 83 |
| First text proposal | 214.5 / 439 | 55 / 118 |
| Preview | 229 / 455 | 65 / 140 |
| Text entry | 600 / 1096 | 164 / 459 |
| Submit | 705.5 / 1553 | 270.5 / 636 |
| Verified results | 2775 / 3626 | 2378.5 / 2765 |
| Task end | 2775.5 / 3626 | 2379 / 2765 |

All 24 trials entered and submitted exactly once. The earlier build made two simulated requests, captured twice and sent one image per trial. The revised path made no requests or captures. Both checked the field again before entry and verified the resulting list. The improvement applies to an explicit in-app search with a unique semantic target. Live delegation, an attached screen and review mode take the regular path. This measures Android and simulated planner overhead only.

### Spoken requests and interruptions

We pressed the mic once per [Clock conversation](synthetic-evaluation.md#speak-across-a-switch-to-clock) on the same Android 15 emulator. For each of two development builds, four runs used Android's on-device recognizer with English synthetic speech and a test-only compatible endpoint backed by hosted GPT-6.2-Sol. The driver checked Clock before accepting each Start and Pause preview. The measurements include review time.

| Event | Samples per build | Earlier median / p95 ms | Revised median / p95 ms |
| --- | ---: | ---: | ---: |
| Recognizer start to ready, including listeners during work | 32 | 3 / 24 | 3 / 20 |
| Ready to listening frame | 16 | 10 / 25 | 16 / 48 |
| First audible buffer to speech detection | 16 | 150 / 196 | 146 / 190 |
| First audible buffer to first partial | 16 | 715.5 / 824 | 702.5 / 805 |
| Last audible buffer to end callback | 16 | 680.5 / 733 | 663.5 / 713 |
| End callback to finishing frame | 16 | 19 / 32 | 17.5 / 26 |
| Last audible buffer to finishing frame | 16 | 698.5 / 758 | 679 / 739 |
| Last audible buffer to final transcript | 16 | 998 / 1,022 | 955.5 / 994 |
| Last audible buffer to first valid model action | 4 | 4,202 / 7,460 | 3,917 / 4,403 |
| Last audible buffer to first launch preview | 4 | 4,257.5 / 7,504 | 3,949 / 4,431 |
| Last audible buffer to Start review | 4 | 7,794 / 11,377 | 5,153 / 5,403 |
| Last audible buffer to verified launch, tab and Start | 4 | 9,110.5 / 12,703 | 6,741.5 / 7,129 |
| Last audible buffer to Pause preview | 4 | 1,079 / 1,089 | 1,070.5 / 1,209 |
| Final transcript to local Pause preview | 4 | 74.5 / 85 | 82 / 223 |
| Last audible buffer to verified Pause | 4 | 3,296 / 3,305 | 3,288 / 3,574 |
| Verification of Start after dispatch | 4 | 472.5 / 487 | 465.5 / 537 |
| Verification of Pause after dispatch | 4 | 441 / 448 | 443.5 / 456 |
| Last audible buffer to elapsed time answer | 4 | 3,952 / 4,217 | 4,182 / 4,241 |

Both development builds completed all four conversations with 16 recognized turns per build. The first used 13 hosted calls including one retry for an invalid field. The revised build used eight. A local operation after a verified tab selection saved a round trip. The revised build reached Start sooner. Pause took longer at the tail, and both builds spent roughly a second waiting for final speech recognition. A slower intermediate build needed 128 / 147 ms from final transcript to the Pause preview. A fresh matching snapshot can now supply that preview for up to 120 ms. Approval and dispatch still require fresh checks. With four trials the p95 is the slowest run. Model and network variation also affect these times.

The 16 kHz mono clips used Samantha for the initial command, question and Stop, and Tessa at 145 words per minute for Pause. The driver timestamps writes of 20 ms buffers containing any signed 16-bit sample with magnitude ≥328. This approximates speech boundaries. Recognition includes the pipe, silence detection and segmentation. In an earlier clip selection check five of seven short Pause recordings did not produce the expected words. The repeats measure the selected fixture. They say little about open-mic reliability in noisy rooms.

In four separate [interruption trials](synthetic-evaluation.md#interrupt-a-real-model-by-voice), we held the first and third replies until speech interrupted them. Three used Qwen and one used hosted GPT for the middle reply. The time from Android detecting new speech to retiring the old run was 7 / 12 ms for the correction and 2 / 6 ms for Stop. The corrected reply and follow-up carried the expected context in all four. These measure cancellation after speech detection. We have no physical microphone or hosted Live timing for this build.

### Other applications and follow-ups

A separate panel used the same hosted text adapter, Android 15 with English system UI, gesture navigation, normal animations, Contacts, Files and [Fossify Calculator 1.4.0](https://github.com/FossifyOrg/Calculator/releases/tag/1.4.0). It covered four independent requests and two three-turn threads. A reviewer chose the requests before the first run. We used two synthetic text files, watched application identity, checked the final label or answer and attended the three required reviews per pass.

| Pass | Verified goals | Submitted turns | Model calls | First feedback ms | First preview ms | Terminal time ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| First encounter | 5/10 | 9 | 23 | 33 / 208 | 3,435.5 / 6,423 | 10,662 / 36,171 |
| Attended replay | 10/10 | 10 | 10 | 45 / 233 | 2,655 / 6,771 | 4,786.5 / 24,575 |

Times are median / p95 and include review time. An early stop had no preview and prevented one follow-up. Three other stops rejected valid arrival evidence. The replay used the same requests after fixes. It includes a German launch, an app switch and return, and pointing to a file, correcting the choice and pointing again without opening anything. The last two turns used no model calls. First feedback was slower and the replay cannot estimate performance on new tasks. Separate diagnostic attempts included a review timeout, setup failures after reinstall and an initial refusal to point to a grouped filename in portrait.

### Stationary screens and repeated video frames

These are separate paths. Still images use an explicitly enabled accessibility window capture on Android 14 or later. Whole-display video uses Android's projection dialog for a Live session.

| Android 15 emulator, still window | Before | Updated |
| --- | ---: | ---: |
| Encoded images in 180 seconds | 279 | 74 |
| Process CPU time over 180 seconds | 8,323 ms | 2,909 ms |
| CPU time per 15 seconds, median / p95 | 702 / 754 ms | 226 / 317 ms |
| Managed bytes allocated | 58,622,064 | 17,806,736 |

The [observation benchmark](synthetic-evaluation.md#measure-observation-on-a-stationary-window) compares `f21c77b` with adaptive capture. Each build had five seconds to warm up followed by twelve 15-second intervals. There was no planner or network. Changed windows wake the observer. Unchanged ones back off to a maximum 2.4 seconds between fallback checks. Expired images still require fresh verification. The cost and video tests used reduced motion. Including warm-up, capture through encoding took 28 / 35 ms per image before and 41 / 76 ms after. The saving came from processing fewer images.

| Live video loopback, same Android 15 emulator | Timestamp filtering | Adaptive video |
| --- | ---: | ---: |
| Decoded frames across 36 seconds of identical redraws | 719 | 347 |
| Combined test-process CPU time | 3,962 ms | 3,404 ms |
| CPU per three seconds, median / p95 | 332 / 348 ms | 275.5 / 354 ms |
| Tap to decoded change, median / p95 | 199 / 247 ms | 199 / 229 ms |
| Decoded transitions | 36/36 | 36/36 |

The video comparison isolates the pacing change in the development build. Each side used three new local H.264 WebRTC calls. The disposable app repainted a flat surface every display frame. After 2.5 seconds of warm-up the receiver counted four three-second intervals, then measured twelve taps that alternated the center between light and dark. Tiny encoded deltas can lower the limit from 20 to 8 fps. Rotation, larger updates or missing samples release that limit. No extra pixel readback runs on the sender. CPU includes both peers and instrumentation. Peak sampled CPU did not improve.

Repeat the [loopback test](device-testing.md#gpt-live-transport-in-control) with `-e livePacing true`. Add `-e liveLastFrame true` to pause redraws for one second after each change. In a separate run all 12 final updates reached the receiver before repainting resumed, with a median of 240.5 ms and p95 of 293 ms. These times include input injection, app rendering, encoding and local decoding. Hardware energy use, heat, a physical microphone, remote network conditions and a hosted Live model remain unmeasured.

### Reusing encodings on Android 14

For still images, we tested three captures of the same synthetic screen per trial. The app always acquired fresh pixels. It retained one scaled bitmap and reused its encoding only when the pixels and relevant screen metadata matched. The cache stays within the active observation and does not replace the dispatch check.

Each APK ran eight times on the same ARM64 Android 14 emulator. We summed the elapsed times from the capture callback to an encoding or reuse decision across the three frames. Median / nearest-rank p95 elapsed times were 75 / 173 ms originally, 93 / 193 ms with a hardware bitmap comparison and 67 / 128 ms with a software copy before scaling. The last version avoided re-encoding 16/16 repeated frames and still captured all of them. These samples cover processing after capture. They exclude the provider, video encoding and time waiting for Android's capture quota. Use `AgentSessionTest.unchangedPixelsAreCheckedWithoutReencodingDuringInference` to repeat the functional check.

### Repeated events while waiting for a model

An unchanged row [emitted a content event every 100 ms](synthetic-evaluation.md#noisy-notifications-and-slow-captures) for five seconds. A loopback interceptor held the response. The next observation had to include both the changed label and a checked image when the text finally changed. We ran ten trials per version on the same Android 15 emulator with normal animations. This comparison isolates notification handling within development builds. Both versions already had adaptive idle polling.

| Per trial, median / p95 | Before coalescing | Updated |
| --- | ---: | ---: |
| Tree reads | 78.5 / 80 | 26.5 / 28 |
| Capture attempts | 13.5 / 14 | 7 / 7 |
| App process CPU, ms | 790.5 / 933 | 697.5 / 883 |
| Managed allocation, MB | 6.68 / 7.04 | 3.15 / 3.32 |
| Changed label to new request, ms | 202.5 / 384 | 120 / 201 |

All 20 trials delivered the update. The earlier build exceeded the work limits in all ten trials. Coalescing alone left the slowest replacement at 460 ms. An unnecessary capture could exhaust the per-window quota just before cancellation. Pip now checks for a changed label before starting that capture and keeps the retry for an actual stale frame. With a 155 ms stall during reads or encoding, a separate color-only update had been missed altogether. After the fix, four trials per delay passed, including one more interruption during recapture for the encoding case.

### Floating control rendering

We compared the thinking animation with the same button held still and forced to redraw at the same cadence. The test waits for the entrance bounce to settle. It temporarily disables animation on the emulator for each reference sample so the paused pose stays still, then restores the original setting.

| Android 15, median / p95 in ms | Thinking | Static reference |
| --- | ---: | ---: |
| Draw start to sync queue | 0.065 / 0.151 | 0.050 / 0.110 |
| Command submission to GPU completion | 15.278 / 16.841 | 15.186 / 17.001 |
| Intended vsync to frame completion | 17.209 / 18.519 | 17.096 / 18.290 |
| Frames past Android's deadline | 114/121 | 117/123 |

For the [three pairs](../src/androidTestControl/kotlin/dev/freedive/PipRenderTest.kt), we ran the command below with the emulator's normal animation settings and a 60 Hz display. We captured `adb shell dumpsys gfxinfo dev.freedive.control framestats` about two seconds after each `PipTiming` log line containing `beginMotion`. We pooled completed frames with zero flags, positive elapsed time and duration below five seconds. The deadline check compares `FrameCompleted` with `FrameDeadline`. Most of each interval elapsed after submission for both versions. This leaves physical-device rendering and high refresh rates unverified.

```sh
adb shell am instrument -w -e controlVoice true -e renderMotion true -e motionReference true \
  -e class dev.freedive.PipRenderTest#measureFloatingFeedback \
  dev.freedive.control.test/androidx.test.runner.AndroidJUnitRunner
```

### Delayed search results

We ran eight trials on the Android 15 emulator with the app and instrumentation APKs alternating in A-B-B-A then B-A-A-B order. A synthetic library displayed its results two seconds after the user reviewed the Search key. A local server returned scripted responses immediately. Each trial required the right result in the receiving app. The earlier version asked the model to wait and then to confirm the heading. The revised version wakes on accessibility events and checks the query and matching result again before finishing. The preview and single approval remain in both builds.

| Version | Verified | Calls per task | Calls after approval | Approval to verification (ms) | Total (ms) |
| --- | ---: | ---: | ---: | ---: | ---: |
| Before local checks | 4/4 | 4 | 2 | 2,133.5 / 2,144 | 3,135 / 3,190 |
| With local checks | 4/4 | 2 | 0 | 2,142 / 2,254 | 3,128.5 / 3,308 |

Each pair gives the median and nearest-rank p95, which is the maximum at this sample size. The call count halved. The total latency difference is inconclusive and the slowest trial took longer. The [focused search test](../src/androidTestControl/kotlin/dev/freedive/AgentSessionTest.kt) also submits a query to an app that only reports its loading state. Pip must reject that message as completion.

### Checking a choice in a long list

An explicit button name must identify a unique control. The first implementation checked the whole instruction against every candidate with multiple regular expressions on the UI thread. Pip now parses the press once, compares the complete name against all eligible controls and refuses a shorter label. An unquoted name can include wording such as “the” or “button”. A quoted label must match directly. Other word-boundary checks discard impossible ASCII matches before invoking the Unicode matcher.

On an Android 15 arm64 emulator at 1080 x 2400, 420 dpi, with gestures, system animations and airplane mode, we installed the two builds in A-B-B-A order. Each run warmed up ten times and timed 60 pairs on the main thread. One pair accepts the last row and rejects the first for the same instruction in a synthetic list of 64 rows. Both builds used the same instrumentation. The baseline here is the version with strict target checks immediately before optimizing the matching path. The final checks are stricter for missing labels.

| Run | Median (ms) | p95 (ms) | Maximum (ms) |
| --- | ---: | ---: | ---: |
| A1 | 111.421 | 150.027 | 185.276 |
| B1 | 0.521 | 0.936 | 1.582 |
| B2 | 0.129 | 0.173 | 0.246 |
| A2 | 107.502 | 133.028 | 149.990 |

The clock starts after parsing the goal and covers matching only. Reading the tree, showing the preview, contacting a model and dispatching the action are outside this interval. To repeat with the Control debug and test APKs installed on a disposable emulator, run

```sh
adb shell am instrument -w -e controlVoice true -e observationCost true \
  -e class dev.freedive.ObservationCostTest#namedControls \
  dev.freedive.control.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s PipTiming:I | grep labelPairs | tail -1
```

### Read the timing markers

On a disposable test device, enable `adb shell setprop log.tag.PipPerf DEBUG` before the trial. Collect `adb logcat -d -v raw -s PipPerf PipTiming` afterwards, then reset with `adb shell 'setprop log.tag.PipPerf ""'`. These markers run only in debug builds. Stage names, elapsed time and transport timing exclude goals, screen text, credentials and media. Keep the separate test-only `agentSynthetic` option off for ordinary use. It allows the test driver to log synthetic answers and status text on an emulator.

| Interval | Interpretation |
| --- | --- |
| `mic_start` to `mic_ready`, `speech_start`, `partial`, `speech_end`, `final` | Android recognizer callbacks. Use a known audio endpoint for last-word latency. The end callback can include silence detection. |
| `fixture_voice`, `fixture_last_voice`, `listening_commit`, `finishing_commit` | Synthetic PCM boundaries in the test and submitted frames for the corresponding microphone states. |
| `task_start` to `first_frame` or `frame_commit` | First pre-draw or hardware frame submission. The driver separately polls for visible status. None measures light reaching the eye. |
| `prepare_request`, `request_start`, `connection_acquired`, `request_sent`, `response_headers` | Preparation, connection acquisition, completing the POST body and receiving the response. Server processing contributes to the last interval. |
| `socket_start` to `socket_open`, `response_created` | WebSocket setup and acknowledgement. A reused connection has no second setup. |
| `first_token`, `response_complete`, `valid_action`, `preview` | First nonempty streamed text, complete reply, accepted proposal and the request to display a preview. A token cannot authorize a gesture. Local decisions use `local_action` and skip inference. |
| `tree_start` to `tree_end`, `capture_start` to `captured` to `encoded` | Accessibility read, Android screenshot and image preparation. Some observations reuse a current frame. |
| `approval_consumed`, `gesture_dispatch`, `launch_dispatch`, `launch_arrival` | Approval, handoff to Android and detected app arrival. Dispatch alone cannot confirm the outcome. |
| `verification_start`, `viewport_stable`, `outcome_observed`, `action_verified` | Checks vary with the operation. Observe the corresponding transition or selection before counting success. |
| `interrupted`, `inference_cancelled`, `task_end` | User intervention, obsolete request cancellation and run teardown. Inspect subsequent dispatch events separately. |
| `projection_start`, `projection_resize`, `projection_frame`, `projection_stalled` | Start or resize to the first matching frame at the WebRTC input. This does not measure remote decoding. A resize with no matching frame forwarded in four seconds ends the session. |
| `live_connecting`, `live_ready`, `media_started`, `live_input`, `live_delegate`, `live_end` | Signaling, media and live interaction. When available, `rtcRoundTripUs` reports the selected ICE candidate pair's round trip in microseconds. |

A stage can be absent or repeated. Pair events within the same operation. Parallel work overlaps, so summing individual timings overstates the elapsed time. Run completion includes user review when required.

## Historical development measurements

The remaining sections describe earlier builds. Their launch policy, provider setup and device configuration differ from the current checks.

## Opening an app while GPT chooses the tab

**The median wait from the last word to the Clock launch request fell from 1,592 ms to 592 ms** on the same Android 15 emulator. In a separate run with graphics acceleration, the median was 388 ms. Pip finished on the correct tab in all 15 trials.

We played *“Open Clock then show me the stopwatch”* from Home. The experimental parallel build could start opening Clock before GPT returned a tab. Android checked the requested control before selecting Stopwatch. The [voice flow](custom-models.md#plan-while-listening) has since changed.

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
