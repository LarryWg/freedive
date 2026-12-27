# Freedive on Android

In **Control**, Pip uses a model you choose to answer questions over apps, navigate Android, point to controls and draw.

| Build | Android | What it adds |
| --- | --- | --- |
| Control | 12+ | Pip over apps, model connections, optional screen sharing and actions through Accessibility |
| Assist | 12+ | The Android assistant gesture, speech, screen labels and a pointer |
| Typed | 8+ | Text commands, shortcuts, conversions, timers and app previews |

## Build or install

Download [Freedive Control beta 1](https://github.com/LarryWg/freedive/releases/download/v0.7.0-beta.1/Freedive-Control.apk) or see [all three beta APKs, known issues and checksums](https://github.com/LarryWg/freedive/releases/tag/v0.7.0-beta.1).

### Build from source

Use JDK 17, Android SDK Platform 36 and Build Tools 36.0.0. Set `ANDROID_HOME` or use an untracked `local.properties`. With USB debugging enabled on a test phone, check that `adb devices` shows only the intended device.

```sh
./gradlew installControlDebug
```

For an APK without installing, run `./gradlew assembleControlDebug`. The output is `build/outputs/apk/control/debug/freedive-control-debug.apk`. Use `installAssistantDebug` or `installTypedDebug` for the other builds. Different variants can coexist. An APK signed by a different key cannot update an existing installation with the same package name. Use a spare device or profile to evaluate a preview.

If a build, install or setup step fails, see [Troubleshooting](troubleshooting.md).

## Try a command

Choose **Let’s get started** for a guided setup, or **Set up later** to go straight to the [workspace](pip-workspace.md). Chat works without Accessibility. For phone tasks, follow these steps.

1. Open **Freedive → Choose a model** and select a [connection](custom-models.md). You can sign in, enter a key or choose an available phone model. Connecting [your own server](local-models.md) is optional.
2. Open **Settings → Phone control → Accessibility**. Read what Accessibility allows, then enable **Freedive Control** in Android settings. If Android restricts a sideloaded app, review [Android’s guidance](https://support.google.com/android/answer/12623953) and the origin of the APK first.
3. Open **Settings → Screen sharing**. The on-device model uses **Screen text and controls** by default. Other models start with **My request only**. Select **Screen text and controls** for phone tasks or **Screen text and screenshots** for image input on Android 14+.
4. Select **Watch Pip** in chat or tap **Show Pip** to use the floating button. Type `Open Clock and show me the stopwatch`.
5. Watch for the launch preview, then the next action. Pip checks the foreground app and looks again after each step. Check that the stopwatch tab is selected. Opening Clock alone only verifies the launch.

**Quick navigation** is the default. To approve individual steps, select **Settings → Phone control → Navigation → Review each step**. Pip remembers that choice across updates. For models that struggle to use the new tools, [Classic planner](control-commands.md#choose-how-pip-works) keeps the previous planning behavior.

Tap **Pause** during planning or a quick preview. Resuming checks the screen again. Tap the red square to stop and cancel the current request. To disconnect, disable the Accessibility service in Android settings.

Try `Set a timer for five minutes` from the floating button. [Pip can send a timer to Android](control-commands.md#timers) with **My request only**. Check the timer in your clock app.

<p align="center">
  <img src="../website/assets/home.webp" width="30%" alt="Freedive with Pip sitting in the hills">
  <img src="../website/assets/models.webp" width="30%" alt="The model picker with account, phone, key and server options">
</p>

### Answers

Ask `Why do we have leap years?` with screen access off. Pip shows the answer in a separate bubble and keeps the **Ask Pip** bar available. With screen sharing enabled, you can also ask about a visible label. Pip tries to keep the referenced text in view. [Moving and dismissing answers](control-commands.md#answers-over-apps).

### Voice

Grant access in Freedive under **Settings → Voice & live sessions → Microphone** or tap the microphone on Freedive’s home screen. Then tap the floating microphone and speak after the listening indicator appears. Android recognizes speech on the phone. Partial words can help [prepare a request](custom-models.md#plan-while-listening). Only the final transcript can start a task. If recognition fails, check the installed speech language and **Settings → Voice & live sessions → Microphone**.

For a standard model, choose when the mic listens in **Voice & live sessions**. **Tap to talk** is the default. Pick a hands-free option and tap the microphone to begin.

- **Keep listening after a task** turns the mic back on after a verified result or displayed answer. Each request starts fresh. The mic pauses during work and approval. Hands-free requests skip partial-transcript planning.
- **Talk while Pip works** also listens during tasks. While **Listening** is visible, start speaking to cancel the current task or pending approval. Finish your correction to start a new request. The selected model can receive up to three recent exchanges from the same window and the current drawing. After Pip switches apps, it checks the new window locally before reopening the mic. Only your last spoken request carries over. Each approval applies once. If an action was already sent, check its effect before asking Pip to repeat it.

Tap the square **Stop** button at any time or say “stop listening” while the mic is active. Each listening window lasts up to 12 seconds. Hands-free listening ends after two minutes or sooner if you stay silent, change models or lock the screen. It also ends if a task fails or needs a sensitive handoff.

For continuous screen video and microphone audio, open **Settings → Voice & live sessions → [Live sessions](custom-models.md#live-sessions)**. Choose GPT-Live for conversation and Android actions or Gemini Live for conversation about your screen. Both require an eligible API key and Android’s screen-sharing approval. Tap **Stop** on Pip, in Settings or on the notification if visible. You can also say “stop sharing”. ChatGPT sign-in supports text and images in Pip.

### Drawing

Ask `Draw a curious little otter holding a flower`. With Quick navigation on, Pip can show strokes on a temporary page while the model streams. Tap **Save** after the drawing passes its final check to put the PNG in **Pictures/Freedive**. Closing it without saving discards it.

To draw inside a compatible app, open a blank canvas and name it in your request. The app must expose a visible, unobstructed drawing area through Accessibility. With the default screen controls, strokes can go straight to the canvas after a preview. Choose **Review each step** to check the stroke count first. Check the drawing and save it in the receiving app. [Drawing behavior and limits](control-commands.md#drawing).

## Phone tools

Typed and Assist open directly to the command screen. Try `18 × 4`, `5 miles to km` or `Open Wi-Fi settings`. See [timers, places, calendar, selected text, shortcuts and app lookup](phone-tools.md) and the [command languages](languages.md).

## Optional assistant

In **Control**, open **Settings → Open Pip anywhere**. If your phone supports changing the default digital assistant, tap **Choose assistant** and select **Freedive**. Use your phone’s assistant gesture while another app is open. Pip opens over that app once you’ve enabled Accessibility. Tap the mic to speak or type your request. The gesture leaves microphone and screen sharing settings unchanged.

You can also use the [Ask Pip tile or Home screen shortcuts](phone-tools.md#launch-shortcuts) without changing your default assistant.

In **Assist**, select **Freedive Assist** as the default digital assistant. Invoke the gesture over a test app. When Android supplies context, open **Labels** to find a visible item and point to it. The guide works with the snapshot Android provides. Reopen it after the screen changes. If the app withholds context, use the typed command screen.

## Tests and packaging

Use Python 3.10+ for the smoke tests. [Device tests](device-testing.md) cover the real model and physical-phone checks. The [Android workflow](../.github/workflows/android.yml) includes permission checks, smoke tests and the device matrix.

Control includes OkHttp and Okio for [model sessions](custom-models.md#sessions-and-streaming) and the [WebRTC Android SDK](https://github.com/webrtc-sdk/android) for live calls. Their [notices and licenses](../src/control/assets/licenses/NETWORK-NOTICES.txt) ship in the APK under `assets/licenses`.

Control unit tests check model replies with the platform JSON parser through [Robolectric](https://github.com/robolectric/robolectric) (MIT, tests only). The first run downloads its Android 15 runtime, about 200 MB, to `~/.m2`.

```sh
python3 -m unittest discover -q
./gradlew testTypedDebugUnitTest testAssistantDebugUnitTest testControlDebugUnitTest
./gradlew assembleDebug lintTypedDebug lintAssistantDebug lintControlDebug
```

### Publish an update

1. Set a new version name and increasing version code in [gradle.properties](../gradle.properties). Debug builds append `-dev`.
2. From a clean checkout, run the checks above and the release checks below. Unsigned APKs appear under `build/outputs/apk/{typed,assistant,control}/release/`.
3. With Android Build Tools 36.0.0, check alignment with `zipalign -c -P 16 4`. Sign with the original release key using `apksigner sign --alignment-preserved true`. Keep the key and password outside the repository. Verify each APK with `apksigner verify --verbose --print-certs` and inspect `aapt dump permissions`.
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
