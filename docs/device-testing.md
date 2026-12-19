# What ran on a phone

The [36-second launch film](https://larrywg.github.io/freedive/#film) shows model selection and stopping on a physical Pixel 9 in Firebase Test Lab. Clock, the answer card, the email draft and the 22-stroke whale ran on an Android 15 emulator. The edit trims setup and waiting, preserves the drawing speed and replaces device audio with music and sound effects. For timing, see the [separate, instrumented comparison](performance.md).

## Across apps in 0.6.0

These are individual trials on an Android 15 emulator with synthetic data. Freedive Control sent requests through a local adapter to GPT-6.2-Sol in Codex, signed in with ChatGPT and with tools disabled. The times run from submitting the goal to the checked result. They include model calls and app startup. They are not a comparison with another product or a measurement of GPT-Live.

| Starting screen | Request | Observed result |
| --- | --- | --- |
| Contacts | Busca Arizona en la app Files | Files showed the matching nested file `Arizona.txt` after 15.87 s. |
| Settings | Can you search Files for Heather | The model received the goal without Settings controls. It searched Files and verified `Heather.txt` in 17.17 s. |
| Photos | Bring up my address book | Android resolved the contacts app. The foreground app was checked in 4.08 s. |
| Calendar | Open my email | Gmail opened in 4.63 s. There was no recipient or message. |
| Contacts | Where is the Camera app | GPT requested the icon directly. Pip checked it in All Apps in 6.06 s and left Camera closed. |
| Contacts | Look in Files under Downloads and tell me which month my climbing schedule is for | Pip opened Files and answered “August” from the filename in 8.04 s. On an earlier try, Files still had a search open. Pip asked before clearing it. The tester closed the old search before this run. |
| Files | Can you look inside Seeds and tell me what is in there | An earlier build mistook a folder for an app. After a change to the model instructions, GPT inspected the screen, opened the folder and reported the two visible filenames in 13.51 s. Pip discarded an early answer while the list was loading. |
| Contacts | Open the Cloud Marbles app | The test app name did not exist. GPT asked for clarification. The retry included the goal and launch failure, with no screen, foreground app or installed-app list. |
| Files | Open my contacts and see if I have any saved here | GPT requested the contacts app by purpose and checked “No contacts yet”. A separate request, “Actually go back to where I was”, returned to Downloads without an approval prompt. |
| Contacts | Show me my queue in AntennaPod | On the first launch of AntennaPod 3.13.0, GPT chose the app and then selected Queue from its visible controls. Pip verified the tab in 8.44 s. |
| Home | Show me my subscriptions in AntennaPod | The [uncut 24-second recording](https://github.com/LarryWg/freedive/releases/download/v0.6.0/Freedive-AntennaPod.mp4) includes typing, both model calls and the result. AntennaPod opened on Queue. Pip moved to Subscriptions and checked the new screen. |
| Home | Point to my texting app | Pip pointed to Messages without opening it. |
| Photos | Describe the first picture here including the background color | With screenshot sharing enabled, GPT identified the white character, cursor and purple background. The first attempt saw the backup prompt. The tester dismissed it. |

On an Android 12 emulator we added 64 temporary launcher entries and asked *“Find the Maps icon for me”* from Contacts. Android scrolled through All Apps and Pip pointed to Maps in 7.18 s. We checked the visible icon separately after the action. The model received one request containing the goal.

For the AntennaPod recording, the test tapped Pip on Home, entered the request and pressed Enter. All further actions came from the model. The recording build allowed capture of Pip’s overlays. The clip runs at original speed without audio.

**Incomplete YouTube search.** Android asked about notifications on first launch. After the tester dismissed the prompt, the emulator’s YouTube app returned a server error and later required an update. GPT retried the same query in the browser. Chrome and Firefox each required setup. FOSS Browser redirected the search to Invidious, which showed glassblowing videos after Pip stopped checking. We could not verify a result in YouTube.

Separate Android 12 and 15 tests used controlled replies to check gestures, keyboard dismissal, keeping a draft intact across Home, stale app identities, delayed speech, cancellation and a row disappearing mid-read. The temporary row failure recovered. A persistent gap blocked dispatch. On Android 15 we made a destination unavailable during approval and separately paused a launch preview. In both cases the next request omitted the previous app and its screen. These cases exercise Android behavior independently of model quality.

On both Android versions we reproduced three Live issues with synthetic voice events. A late first word could move a task into a different app, an old fragment could interrupt the next request and the cursor disappeared as soon as the call resumed listening. After the fixes, the app rejected the first task and completed the second. We verified that the cursor stayed visible, then cleared on Stop, an app change, new speech or timeout.

## What the model did

The test entered the prompts and operated the controls a person would use to set up Pip, move or close an answer, save a drawing, pause and stop. Each command began at Home, except the lap time question, which followed the Clock task. Neither the app to open nor the controls to tap were supplied by the test as separate instructions. The model received the user's words, the names of matching apps, and the screen context allowed for the task.

| Request or control | Result on the phone |
| --- | --- |
| [Open Clock, then show me the stopwatch](https://larrywg.github.io/freedive/#voice) | Android recognized the words from Home. Pip opened Clock, tapped Stopwatch and checked the selected tab. The new voice recording uses the 0.5.0 Control build with capture and test audio enabled. |
| [What is a lap time?](https://larrywg.github.io/freedive/#answer) | A short definition appeared over Clock. The test dragged the card and verified its new position. |
| [Search for glass frogs](https://larrywg.github.io/freedive/#search) | From Home, Pip launched a Google search. Android verified the result heading and the recording shows the images. |
| Why do bees dance? | Pip answered on Home and the card could be moved and dismissed. |
| Draw a sleepy kitten hugging a pink heart | Pip drew 26 distinct strokes from a live model response and saved the image. |
| [Where is the timer in Clock?](https://larrywg.github.io/freedive/#point) | The pearl cursor moved to Timer and left the tab untouched. |
| Draw a whale among the stars | In a separate Pixel 9 run, Pip drew 23 strokes and the phone confirmed a save. |
| [Pause and stop](https://larrywg.github.io/freedive/#stop) | The harness paused a request for a rocket, checked the Resume control, stopped it and verified the return to Home. |

### How the recording differs from a normal install

The recording builds allowed the test phone to capture Pip’s windows. The published APKs keep screen capture protection enabled. The recording used an empty test phone with screen text enabled and app screenshots disabled.

We used [Caramel-2 by Cloudy](https://github.com/naklecha/caramel-2) for the synthetic Clock request. [Android speech recognition](https://developer.android.com/reference/android/speech/RecognizerIntent#EXTRA_AUDIO_SOURCE) received the sample as audio, without a typed transcript. You can hear it in the [voice demo](https://larrywg.github.io/freedive/#voice). This checks recognition and the resulting command. It doesn't test the phone’s microphone.

The voice scene uses GPT-6.2-Sol Ultrafast through a signed-in Codex session. During the 0.4.0 tests the harness selected Qwen3.5-4B with reasoning off for Clock navigation, the lap time question and search. It selected GPT-6.2-sol with low reasoning for the second question, pointing and ink. A temporary test endpoint streamed requests to a running llama.cpp server or a persistent [Codex app server](https://developers.openai.com/codex/app-server/) with tools disabled. It accepted only synthetic test prompts. The models ran off the phone. The regular app uses your selected model directly, never depends on the recording server and does not switch providers on its own.

### What failed along the way

One physical run caught Clock inserting a weather row while Pip prepared to select Stopwatch. The target check stopped the tap. Seven of eight scenarios passed, including both drawings, two questions and search. On another run a model tried to end the request on Home. Pip rejected that claim. The new version omits unrelated launcher content during an explicit app launch and requests a new decision when late rows rebuild an otherwise recognizable menu.

A separate Android test app recreated its controls and inserted a weather row during inference. The app logged one click on the new Explore button after the change. A second check confirmed the selected tab in the receiving app. Tests also cover duplicate labels, changed editors and window changes.

The 0.4.0 Pixel recordings predate the final menu fix. The same goal passed on the Android 15 emulator with the fix. The Calculator clip uses the earlier physical walkthrough, trimmed between inputs.

## GPT-Live transport in Control

On Android 12 and 15 ARM64 emulators, two WebRTC peers in the same test process exchanged H.264 screen video, audio packets and control events. The test received decoded frames, opened Clock and stopped a second request before Contacts opened. Android’s screen share dialog was real. The test supplied transcripts, delegation events and planner replies. It used no API key, no live speech and no external inference. This measures neither GPT-Live response speed nor Skydive performance.

To repeat, use an empty emulator with networking on and the Control debug and test APKs installed. Enable Freedive Control in Accessibility and grant the app microphone access. Run the following command, then choose **Entire screen** in the emulator’s share dialog.

```sh
adb shell am instrument -w -e liveLoopback true -e class dev.freedive.LiveLoopbackTest dev.freedive.control.test/androidx.test.runner.AndroidJUnitRunner
```

## Live sessions in 0.5.0

The [GPT](https://larrywg.github.io/freedive/#run) and [Qwen](https://larrywg.github.io/freedive/#qwen) recordings show the Android 15 emulator at normal speed. The recording build enabled capture and timing logs. The harness supplied Caramel-2 audio to Android speech recognition, entered the other goals and checked the results. It did not choose the model’s actions. In these comparisons a new male voice repeats the words from the original synthetic sample. We kept every frame and timestamp. These recordings do not test a phone microphone.

The Android app sent screen changes and partial transcripts over a WebSocket to a test adapter on a Mac. Screenshots were off. The GPT adapter forwarded requests for generation to a signed-in Codex session with tools disabled. It received live updates but only passed the referenced context to GPT at generation time. The Qwen adapter used llama.cpp on the Mac and could run and discard speculative predictions. Neither adapter is part of the APK. We have not verified these sessions against the hosted OpenAI Realtime service.

The spoken request started on Home. Android heard *“Open Clock, then show me the stopwatch.”* Pip prepared the launch while listening, checked the final words and verified the tab in Clock. One model reply covered both actions. Times below start when the agent received the final transcript, excluding speech and recognition. These individual trials include development builds with different fixes. They cannot establish a ranking or a typical time.

| Model | First preview | Verified Stopwatch |
| --- | ---: | ---: |
| GPT-6.2-Sol Ultrafast, first run | 3.684 s | 4.976 s |
| GPT-6.2-Sol Ultrafast, second run | 2.566 s | 3.639 s |
| GPT-6.2-Sol Ultrafast, third run | 1.975 s | 2.802 s |
| GPT-6.2-Sol Ultrafast, new film take | 2.645 s | 4.483 s |
| Qwen3.5-4B Q4_K_M | 0.237 s | 1.246 s |

Most of the gap came before the first response. From the start of the model request, the adapter saw the first text after 2.561 seconds in the third GPT run and 0.380 seconds in the Qwen run. The complete replies took 2.641 and 0.730 seconds respectively. These clocks can start before the final transcript, which explains why a preview in the table can appear sooner.

The Codex process stayed open, but each request started a fresh conversation and reached the hosted model. Qwen ran on a Mac with reasoning off and could start work on partial input. The comparison includes those setup differences. It cannot isolate model speed.

The [voice benchmark](performance.md#voice-navigation) separates the effect of preparing the GPT conversation early from the changes in Android. A [second test](performance.md#opening-an-app-while-gpt-chooses-the-tab) measures how quickly Pip can open a named app while GPT works on the next step.

The uncut Live GPT recording shows the third run. Nine goals passed. The YouTube results were visible but Pip could not verify the video rows from Chrome’s accessibility data. It stopped and asked for help. The [separate search clip](https://larrywg.github.io/freedive/#youtube) comes from the [standard GPT run](https://github.com/LarryWg/freedive/releases/download/v0.5.0/Freedive-GPT-Standard.mp4) with Live mode off. All ten goals passed there. Both recordings include the pause and stop checks. A search checks the results page without playing a video. The email demo copies an unsent draft.

## Signed APKs

For 0.6.0 we installed the published 0.5.0 APKs on Android 12 and 15 emulators and upgraded each one in place. All six combinations kept their original install times and launched. The signing certificates matched 0.5.0. Each of the debug and release builds passed 805 unit tests.

On a signed Android 15 Control candidate, a request from Files opened Android’s Bluetooth settings. From there, the next request revealed the Drive icon in the launcher without opening Drive. The GPT adapter received only the goal for each request. These runs used empty test devices. The [Camera recording](https://github.com/LarryWg/freedive/releases/download/v0.6.0/Freedive-Find-Camera.mp4) shows a typed request at original speed without audio. It used a 0.6.0 recording build on an Android 15 emulator with overlay capture enabled, before the final Live fixes.

### Previous builds

On an Android 15 emulator, all three signed APKs upgraded from 0.3.0 through 0.4.0, 0.4.1 and 0.4.2 to 0.5.0. Android retained the first install times and each app reached its launcher activity. All 800 release unit tests passed. We also ran 100 focused Android tests for streaming, sign-in flows with simulated providers, cancellation, ink, same-length edits and spoken drafts. Live account sign-in in the Android app, Gemini Nano inference, microphone pickup and YouTube playback remain unverified end to end.

We also tested the signed Control APK without the recording harness. We chose the custom Realtime server in the model picker and enabled Agent mode and Live mode with images off. From Home, *“Show me the Timer tab in Clock”* used one GPT reply. Android reported Timer selected and the connection closed. On versions of Clock without a verifiable tab group, Pip can request another turn with the visible controls.

### Tabs inside a named app

With 0.4.0 and Qwen3.5-4B, *“Show me the Alarm tab in Clock”* could result in a model trying to select a tab on Home. Android refused those attempts. The same thing happened with *“Show me the Favorites tab in Trails”* in an independent test app.

In 0.4.1, the model first sees the exact app named in a tab request. It can open that app or decline. After launch, it receives the new screen. Six requests in Clock and four in Trails passed on the emulator, including a tab that was already selected. UI Automator checked the foreground package and selected tab. We repeated both original failures from Home on the signed APK with the regular model picker and no instrumentation APK. Clock showed Alarm, and Trails logged one tap on Favorites.

These are additional checks, separate from the [48 timing trials](performance.md).

### Requests and interruptions in 0.4.2

From Home, *“Can you switch to the Timer tab in Clock”* used to be treated as a question. In the signed 0.4.2 app we picked GPT-6.2-Sol through a custom server connected to a signed-in Codex session. GPT chose to open Clock and select Timer. UI Automator confirmed the selected tab. This exercise used the emulator and did not test the phone’s ChatGPT sign-in flow.

Model choice and server load matter. Two signed attempts with Qwen3.5-2B on the CPU opened Clock but left it on the Clock tab. A CPU run with Qwen3.5-4B timed out under heavy load. We excluded these checks from the separate GPU timing comparison.

Ordinary questions skip the app lookup. We also removed the drawing surface mid-stream and during playback in Android tests. Pip ended both runs and ignored the late results.

### Does the drawing stream?

A 0.4.1 recording build ran the full nine-scenario sequence on an Android 15 emulator. We logged the first draw call with a visible stroke and the moment the client returned a complete, validated drawing. The first line of the kitten appeared 12.16 seconds before the full reply, and the first line of the whale appeared 11.05 seconds before it. Both drawings saved as 2048 × 2048 PNGs. The amount of overlap varies with the drawing, connection and model.

For the earlier Pixel 9 walkthrough, including [Calculator](https://larrywg.github.io/freedive/#math), the signed preview and its separate emulator checks, see the [0.3.0 test record](https://github.com/LarryWg/freedive/blob/v0.3.0/docs/device-testing.md).

## Drawing in a second app

On a physical Pixel 8a running Android 15, the test selected a server and a model through the picker and went Home. The only request was *“Draw a mountain cabin and pine trees on the canvas in Slate.”* Pip opened Slate, found its canvas and proposed 24 strokes. The harness approved that one edit. It supplied no coordinates.

Slate is a separate test sketchpad. It draws only the touch events it receives. It recorded all 24 strokes, 908 movement and lift samples and zero cancellations. The [original Pixel recording](https://github.com/LarryWg/freedive/releases/download/v0.4.0/24-strokes.mp4) shows the earlier cursor.

The [current 30-second cut](https://larrywg.github.io/freedive/#cabin) shows a separate run with GPT-6.2-Sol Ultrafast on an Android 15 emulator. We asked for a cozy mountain cabin with two pine trees, then tapped **Allow once**. Slate logged 26 completed strokes, 860 movement and lift samples and zero cancellations. The edit trims typing and waiting. The drawing plays at 1× and the counter follows Slate’s pen lifts.

The general test expected **Done** and reported a failure when Pip asked us to check the canvas. We verified this drawing using the recording and Slate’s touch log.

For an external canvas, Pip reports that Android sent the strokes and asks you to check the canvas. Other apps can interpret gestures differently.

## Test with your own model

Use a disposable Android 12+ phone with synthetic data, USB debugging and an English UI. Run a model server on your computer that supports Chat Completions and model listing. The example assumes port 8080 and an advertised model ID of `my-model`. Check `adb devices` first and target your test device.

```sh
./gradlew installControlDebug installControlDebugAndroidTest
adb reverse tcp:8080 tcp:8080
```

Enable **Freedive Control** in the phone’s Accessibility settings. Leave Quick navigation enabled and the floating panel closed. The test selects the server through the model picker and enables sharing of visible text. Supply a goal and an expected result. Use a dedicated phone with synthetic data. This example starts in Contacts and checks that Android Files is visible at the end. Substitute the launcher package names on your test device.

```sh
adb shell am instrument -w \
  -e class dev.freedive.AgentDeviceTest \
  -e agentPort 8080 -e agentModel my-model \
  -e agentStart com.google.android.contacts -e agentGoal Open_Files \
  -e agentDestination com.google.android.documentsui \
  dev.freedive.control.test/androidx.test.runner.AndroidJUnitRunner
```

Omit `agentStart` to begin on Home. For a file search, put a synthetic `Arizona.txt` in a subfolder and try `-e agentGoal Busca_Arizona_en_la_app_Files -e agentVisible Arizona.txt`. Underscores become spaces in the goal and `agentExpected` (Pip’s displayed evidence). Use `%20` for spaces in `agentVisible`, which checks a visible label inside `agentDestination`. Use `-e agentVision true` only on a supported test phone with an image-capable model and synthetic screens.

Remove the USB mapping when finished, disconnect the test model and restore the Accessibility setting.

```sh
adb reverse --remove tcp:8080
```

## Repeatable regression suite

Run the [host tests](ANDROID.md#tests-and-packaging) first. The [device workflow](../.github/workflows/android.yml) shows the exact runner arguments. The suite uses simulated speech and controlled model replies to reproduce delays, rate limits, invalid actions and interruptions. Keep real secrets out of test packages and recordings.

[Agent test](../src/androidTestControl/kotlin/dev/freedive/AgentDeviceTest.kt) · [Stop and resume tests](../src/androidTestControl/kotlin/dev/freedive/AgentSessionTest.kt) · [Drawing interruption test](../src/androidTestControl/kotlin/dev/freedive/PipInkGuardTest.kt) · [Evaluation protocol](RESEARCH.md#evaluation-protocol) · [Agent evaluation](evaluation.md)
