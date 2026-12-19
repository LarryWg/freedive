# Freedive on Android

In **Control**, Pip uses a model you choose to answer questions over apps, navigate Android, point to controls and draw. All three builds include phone tools.

| Build | Android | What it adds |
| --- | --- | --- |
| Control | 12+ | Pip over apps, model connections, optional screen sharing and actions through Accessibility |
| Assist | 12+ | The Android assistant gesture, speech, screen labels and a pointer |
| Typed | 8+ | Text commands, shortcuts, conversions, timers and app previews |

## Build or install

Download [Freedive Control](https://github.com/LarryWg/freedive/releases/download/v0.6.0/Freedive-Control.apk) or see [all three APKs and checksums](https://github.com/LarryWg/freedive/releases/tag/v0.6.0).

### Build from source

Use JDK 17, Android SDK Platform 35 and Build Tools 35.0.0. Set `ANDROID_HOME` or use an untracked `local.properties`. With USB debugging enabled on a test phone, check that `adb devices` shows only the intended device.

```sh
./gradlew installControlDebug
```

For an APK without installing, run `./gradlew assembleControlDebug`. The output is `build/outputs/apk/control/debug/freedive-control-debug.apk`. Use `installAssistantDebug` or `installTypedDebug` for the other builds. Different variants can coexist. An APK signed by a different key cannot update an existing installation with the same package name. Use a spare device or profile to evaluate a preview.

If a build, install or setup step fails, see [Troubleshooting](troubleshooting.md).

## Try a command

1. Open **Freedive → Choose a model** and select a [connection](custom-models.md).
2. Tap **Set up Pip**. Read what Accessibility allows, then enable **Freedive Control** in Android settings. If Android restricts a sideloaded app, review [Android’s guidance](https://support.google.com/android/answer/12623953) and the origin of the APK first.
3. Return to Freedive, open **Settings** and choose **Agent mode** for tasks that need the screen. This shares visible text and controls with the selected model. **Share screenshots** is a separate choice on Android 14+.
4. Tap **Show Pip**. On Home, tap Pip and type `Open Clock and show me the stopwatch`. Watch the cursor move to the control. Try `Where is the timer in Clock?` to have Pip point to it.
5. Tap **Pause** during planning or a quick preview. Resuming checks the screen again. Tap the red square to stop and cancel the current request. To disconnect, disable the Accessibility service in Android settings.

<p align="center">
  <img src="../website/assets/home.webp" width="30%" alt="Freedive with Pip sitting in the hills">
  <img src="../website/assets/models.webp" width="30%" alt="The model picker with account, phone, key and server options">
  <img src="../website/assets/settings.webp" width="30%" alt="Settings with separate text and screenshot switches">
</p>

### Answers

Ask `Why do we have leap years?` with screen access off. Pip displays the answer in a movable card. With **Agent mode** on, you can also ask about a visible label. Pip tries to keep the referenced text in view. [Moving and dismissing answers](control-commands.md#answers-over-apps).

### Voice

Tap the microphone and grant microphone access when Android asks. Speak after the listening indicator appears. The final transcript starts a request. Partial words cannot authorize a step. Recognition depends on the language and speech service available on the phone. If listening fails, check **Settings → Microphone** or type the request.

With a standard model, turn on **Settings → Keep listening after a task**, then tap the mic once. After a verified result or a displayed answer, the listening indicator returns and you can say a new goal. Pip uses the phone's existing speech recognizer; the mic is off during task processing and approval, and only the final transcript starts a model request in this mode. Each utterance starts a fresh goal, not a reply with the previous question and answer as context.

Tap the square Stop button or, while Pip is listening, say “stop listening.” Silence, speech or task failure, a sensitive handoff, an app switch by the user, screen lock, or two minutes also ends the sequence. The setting is off by default and never starts listening by itself. Screen-sharing settings and action approvals are unchanged.

For continuous screen video and microphone audio in a source build, open **Settings → [Live sessions](custom-models.md#live-sessions)**. GPT-Live uses its own voice connection and requires a separately billed OpenAI API key. Skydive opens in Joyride with a separate sign-in.
For continuous screen video and microphone audio in Control, open **Settings → [Live sessions](custom-models.md#live-sessions)**. GPT-Live uses its own voice connection and requires a separately billed OpenAI API key. Skydive opens in Joyride with a separate sign-in.

### Drawing

Ask `Draw a curious little otter holding a flower`. With Quick navigation on, Pip can show strokes on a temporary page while the model streams. Tap **Save** after the drawing passes its final check to put the PNG in **Pictures/Freedive**. Closing it without saving discards it.

To draw inside a compatible app, open a blank canvas and name it in your request. The app must expose a visible, unobstructed drawing area through Accessibility. Review the proposed stroke count before allowing it. The receiving app supplies the brush and handles saving. [Drawing behavior and limits](control-commands.md#drawing).

## Phone tools

Open **Settings → Phone tools** in Control. Try `18 × 4`, `5 miles to km` or `Open Wi-Fi settings`. See [timers, places, calendar, selected text, shortcuts and app lookup](phone-tools.md) and the [command languages](languages.md).

## Optional assistant

In **Control**, open **Settings → Open Pip anywhere**. If your phone supports changing the default digital assistant, tap **Choose assistant** and select **Freedive**. Use your phone’s assistant gesture while another app is open. Pip opens over that app once you’ve enabled Accessibility. Tap the mic to speak or type your request. The gesture leaves microphone and screen sharing settings unchanged.

You can also use the [Ask Pip tile or Home screen shortcuts](phone-tools.md#launch-shortcuts) without changing your default assistant.

In **Assist**, select **Freedive Assist** as the default digital assistant. Invoke the gesture over a test app. When Android supplies context, open **Labels** to find a visible item and point to it. The guide works with the snapshot Android provides. Reopen it after the screen changes. If the app withholds context, use the typed command screen.

## Tests and packaging

Use Python 3.10+ for the smoke tests. [Device tests](device-testing.md) cover the real model and physical-phone checks. The [Android workflow](../.github/workflows/android.yml) includes permission checks, smoke tests and the device matrix.

Control includes OkHttp and Okio for [model sessions](custom-models.md#sessions-and-streaming) and the [WebRTC Android SDK](https://github.com/webrtc-sdk/android) for live calls. Their [notices and licenses](../src/control/assets/licenses/NETWORK-NOTICES.txt) ship in the APK under `assets/licenses`.

```sh
python3 -m unittest discover -q
./gradlew testTypedDebugUnitTest testAssistantDebugUnitTest testControlDebugUnitTest
./gradlew assembleDebug lintTypedDebug lintAssistantDebug lintControlDebug
```

### Publish an update

1. Set a new version name and increasing version code in [gradle.properties](../gradle.properties). Debug builds append `-dev`.
2. From a clean checkout, run the checks above and the release checks below. Unsigned APKs appear under `build/outputs/apk/{typed,assistant,control}/release/`.
3. With Android Build Tools 35.0.0, check alignment with `zipalign -c -P 16 4`. Sign with the original release key using `apksigner sign --alignment-preserved true`. Keep the key and password outside the repository. Verify each APK with `apksigner verify --verbose --print-certs` and inspect `aapt dump permissions`.
4. Test an update over the previous signed build on a disposable phone. Check screen consent, model switching, voice, navigation, drawing, Stop and the refusal paths. Restore test settings afterward.
5. Generate checksums for the signed artifacts. Keep developer previews separate from production releases.

```sh
./gradlew testTypedReleaseUnitTest testAssistantReleaseUnitTest testControlReleaseUnitTest
./gradlew assembleRelease lintTypedRelease lintAssistantRelease lintControlRelease
shasum -a 256 Freedive.apk Freedive-Assist.apk Freedive-Control.apk > SHA256SUMS
```

To compare builds, use the same source revision, SDK and JDK. Release builds omit checkout metadata. Compare unsigned files directly or copy the public signature with [apksigcopier](https://github.com/obfusk/apksigcopier).

```sh
apksigcopier compare --unsigned Freedive-Control.apk build/outputs/apk/control/release/freedive-control-release-unsigned.apk
```

Control is a direct-install preview. [Google Play’s Accessibility policy](https://support.google.com/googleplay/android-developer/answer/10964491?hl=en) restricts autonomous planning and execution through Accessibility for general assistants. Review distribution requirements separately for each build.
