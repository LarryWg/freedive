# Troubleshooting

Find the step that failed and try the fix in that section. Use a test phone or emulator with synthetic data while you debug. For setup steps, see the [Android guide](ANDROID.md).

## Check your tools

| Tool | How to check |
| --- | --- |
| JDK 17 | `java -version` prints 17. `./gradlew --version` shows the JVM Gradle uses. |
| Android SDK Platform 35 and Build Tools 35.0.0 | `platforms/android-35` and `build-tools/35.0.0` exist under your SDK folder. |
| adb | `adb devices` lists only the phone or emulator you intend to use. |
| Python 3.10+ | Needed only for the smoke tests. Run `python3 --version`, or `py -3 --version` on Windows. |

## The build fails

### Gradle can’t find Java 17

The build requests a Java 17 toolchain and does not download one. Install JDK 17 and point `JAVA_HOME` at it, then open a new terminal.

```sh
export JAVA_HOME=/path/to/jdk-17
```

In PowerShell, use `$env:JAVA_HOME = "C:\path\to\jdk-17"` for the current window. To keep it, set `JAVA_HOME` in Windows environment variables.

### Gradle can’t find the Android SDK

Set `ANDROID_HOME` to your SDK folder, or create `local.properties` in the repository root. Git ignores this file.

```properties
sdk.dir=/path/to/Android/sdk
```

On Windows, use forward slashes, such as `sdk.dir=C:/Users/you/AppData/Local/Android/Sdk`.

Install the packages with `sdkmanager` from the SDK’s `cmdline-tools/latest/bin` folder.

```sh
sdkmanager "platforms;android-35" "build-tools;35.0.0" platform-tools
```

### sdkmanager splits package names on Windows

From PowerShell, recent `sdkmanager` versions can split a package name at `;` even when you quote it. Use slash paths instead.

```powershell
sdkmanager platforms/android-35 build-tools/35.0.0 platform-tools
```

### Running Gradle on Windows

Use `gradlew.bat`, or `.\gradlew` in PowerShell. The tasks are the same as in the [Android guide](ANDROID.md#build-from-source).

```powershell
.\gradlew installControlDebug
```

The first build downloads Gradle 8.11.1, the Android Gradle plugin and the dependencies, including the WebRTC SDK. It needs a network connection and can take several minutes. Later builds reuse the Gradle cache.

## Set up an emulator

### Turn on acceleration

On Windows, turn on **Windows Hypervisor Platform** in Windows Features and restart. Linux needs KVM. macOS uses its built-in hypervisor. Check the result with the emulator from your SDK folder.

```sh
emulator -accel-check
```

### Create an Android 15 emulator

The [device workflow](../.github/workflows/android.yml) uses a Google APIs x86_64 image with the Pixel 6 profile. On an Apple silicon Mac, use `arm64-v8a` instead of `x86_64`.

```sh
sdkmanager "system-images;android-35;google_apis;x86_64" emulator
avdmanager create avd -n freedive-35 -k "system-images;android-35;google_apis;x86_64" -d pixel_6
emulator -avd freedive-35
```

In PowerShell, wrap the first two commands in `cmd /c '…'` as shown above.

On a disposable emulator, you can turn on the service and microphone from adb. This replaces any other enabled Accessibility services.

```sh
adb shell settings put secure enabled_accessibility_services dev.freedive.control/dev.freedive.ControlService
adb shell settings put secure accessibility_enabled 1
adb shell pm grant dev.freedive.control android.permission.RECORD_AUDIO
```

### Some screens appear black while mirroring

Freedive allows screenshots, mirroring and recording of all its windows, including Pip’s floating controls, API key forms and account screens. Pause sharing before entering credentials or opening private content.

Android, browsers and other apps control their own capture restrictions. If one of those screens appears black, complete that step directly on the phone.

## Install problems

| What you see | Why | What to do |
| --- | --- | --- |
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | The release APK and your source build use different signing keys but the same package name. | Uninstall the existing app first, then install again. Uninstalling removes its settings. Turn on Accessibility again afterward. |
| `INSTALL_FAILED_OLDER_SDK` | Control and Assist need Android 12 or later. | Use an Android 12+ phone or emulator. Typed runs on Android 8+. |
| Android says the Accessibility setting is restricted | Android limits Accessibility for some sideloaded apps. | Check where the APK came from, then follow [Android’s guidance](https://support.google.com/android/answer/12623953). |

Each build has its own package, so the builds can coexist.

| Build | Package |
| --- | --- |
| Control | `dev.freedive.control` |
| Assist | `dev.freedive.assistant` |
| Typed | `dev.freedive` |

```sh
adb uninstall dev.freedive.control
```

## Pip doesn’t appear

- If the main button says **Enable screen controls** instead of **Show Pip**, the service is off. Tap it and turn on **Freedive Control** in Accessibility. **Settings → Phone control → Accessibility** shows **Connected** when it works.
- *Pip couldn’t open. Check Accessibility in Android Settings.* means the service disconnected or Android refused the overlay. Turn **Freedive Control** off and on again.
- Pip hides when the screen turns off or locks. Unlock the phone and tap **Show Pip**.
- After you uninstall and reinstall, Android turns the service off. Enable it again.

## Voice doesn’t work

Pip uses Android’s on-device speech recognizer. You can always type instead.

| Message | What to do |
| --- | --- |
| Microphone off. Type a command instead. | Tap the mic again and allow access when Android asks. |
| Enable the microphone in App info › Permissions. | Android stopped asking. Open **Settings → Voice & live sessions → Microphone** and allow it in App info. |
| Enable Speak in Freedive first, or type here. | Pip was opened over another app without microphone access. Allow it in **Settings → Voice & live sessions → Microphone**. |
| On-device voice is unavailable. Type a command instead. | The phone or emulator image has no on-device recognizer. Type, or try another device. |
| Install this language pack in your phone’s voice settings, or type. | Download the language in Android’s speech settings or type your request. |
| No speech detected. Try again. | Speak after the listening indicator appears. |

The emulator hears your computer’s microphone only when **Virtual microphone uses host audio input** is on in its extended controls.

## Choosing a model fails

| Message | What to do |
| --- | --- |
| Check the key and server address. Custom URLs must end in /v1. HTTP works only on 127.0.0.1 without a key. | Use HTTPS, or `http://127.0.0.1:<port>/v1` with no key. `localhost`, `10.0.2.2` and LAN addresses need HTTPS. Leave out query strings. |
| No models found. Check the server and key or enter a model ID. | The picker calls `GET /models` under the base URL. Check that the server is running and supports it, or type the model ID. |
| Could not reach the model. Check the server and network. | Check the network and the address. For a server on your computer, see below. |
| The provider rejected the API key. | The server returned 401. Check or replace the key. |
| The provider does not allow this request. | The server returned 403. Check model and account access. |
| Usage limit reached. | The server returned 429 or reported a quota. Wait, or check your credits. |
| The model is temporarily unavailable. Try again later. | The server returned a 5xx error or is overloaded. |
| The model timed out. No action taken. | Try again, or pick a smaller or faster model. |
| Gemini Nano is unavailable on this phone right now. | ML Kit doesn’t report the model as ready. Freedive never starts a download. Choose another provider. |
| Access expired or was denied. Sign in again or choose another model. | Sign in to the account again. |

To use a model server on your computer, forward its port to the phone and connect to `127.0.0.1`. The **Ollama** and **LM Studio** options use ports 11434 and 1234. A custom server can use any port. This works the same way on an emulator. See [Test with your own model](device-testing.md#test-with-your-own-model).

```sh
adb reverse tcp:11434 tcp:11434
```

Keys, the model selection and screen consent stay in memory. If Android ends the app, choose the model again. See [Connect a server](custom-models.md#connect-a-server).

## A setting is greyed out or missing

| Setting | Requirement |
| --- | --- |
| **Screen sharing** | Choose a model first. Remote models start with **My request only**. The on-device model uses **Screen text and controls** by default. |
| **Screen text and screenshots** | Open **Screen sharing** on Android 14 or later. Pick a model with image input. Check the model list if support is unknown. |
| **Keep listening after a task** | Choose a standard chat model and allow the microphone. Listening ends after silence, an unsuccessful task or two minutes. |
| **Talk while Pip works** | Select this option under **Voice & live sessions**. Speak to interrupt. Pip waits for the final words before starting a new request. |
| **Live mode** | Select a supported Realtime conversation model or a custom `realtime/` model and allow screen text in **Screen sharing**. This sends transcripts and selected screen context. |
| **Plan while listening** | Sign in with ChatGPT, allow screen text, choose **Quick navigation** and select **Tap to talk**. You must enable partial transcript sharing again after turning off hands-free listening. |
| **Live sessions** | Use a regular OpenAI or Gemini chat model with that provider’s API key, allow screen text and grant Android screen and mic access for each call. ChatGPT sign-in cannot start a video call. |

See [model capabilities](custom-models.md) and [Live sessions](custom-models.md#live-sessions) for data sharing, billing and which connections can perform actions. After a dropped video call, check what happened in the app before starting a new session.

If Pip asks for screen access, open **Settings → Screen sharing**, check the recipient and choose **Screen text and controls**. Then ask again.

## Pip stops early

Each run has [fixed limits](control-commands.md#limits). Pip stops after 20 decisions or four minutes. Touching the screen outside Pip’s bar ends the run and any Live session, and Pip returns to its button.

| Message | Why | What to do |
| --- | --- | --- |
| Reached the limit for this run. Try a smaller goal. | The run used 20 decisions or four minutes. | Split the goal into smaller requests. |
| The app or target changed. Start again when ready. | The window changed, focus moved, a field was edited or the target moved. | Keep the app in front and don’t type during the run. |
| Pip could not safely read this screen. | The screen has a password or private field, or Android marks it as sensitive. | Continue in the app yourself. |
| The app needs your consent or verification. Continue there. | The screen shows a sign-in, consent or verification step. | Complete it yourself, then ask again. |
| No progress. Try a different route. | Retries ran out or the model repeated a step. | Name the app or control more directly. |
| Pip couldn’t understand the reply. Please try again. | The model returned something other than one valid action. | Choose a model that returns strict JSON. For local servers, try **Disable thinking**. |
| I couldn’t find a safe first step. Which app or control should I use? | The model didn’t identify a safe starting action. | Name the destination or choose a visible control. |
| I couldn’t confirm where or what to search. Name the app and the search terms. | The proposed query, destination or selected tab doesn’t match the request. | Specify where to search and check the current tab. |
| This step is read-only. Ask for a new action on the screen you want to use. | A question or a one-time document read didn’t authorize a change. | Return to the app and request the action explicitly. |
| I couldn’t verify that this control is safe to use. Check it in the app. | The proposed control failed a safety check. | Check the action and its effects before continuing yourself. |
| The list didn’t move. I stopped before scrolling it again. | A search proposed scrolling the same stationary area. | Identify another list or search field. |
| Pip could not verify the result. Check the app. | The outcome couldn’t be confirmed. | Check the app. |
| Finish this step in the app. I left the control untouched. | Quick navigation stopped before a step that needs review. | Complete the step yourself. To review individual steps on a new run, choose **Phone control → Navigation → Review each step**. |
| Choose a default timer app on this phone first. | Android couldn’t identify a suitable app for the timer. | Check your clock app and choose a default timer app. |
| Preview expired. Try again. | With Quick navigation off, the review expired after 25 seconds. | Ask again, check the preview and tap **Confirm step**. |
| Kept on device. Try one clear goal without sensitive data or conflicting instructions. | The goal was refused before sending. Email addresses, links, long numbers and phrases such as “don’t” or “cancel that” trigger this. | Remove them and state one goal. |
| Pip can leave Android Settings or open a different app. Choose settings yourself. | Pip doesn’t change Android settings. | Change the setting yourself. |

[What each step checks](control-commands.md#pause-review-and-stop) · [Model errors and limits](custom-models.md#cost-and-limits)

## Report a problem

Freedive writes no logs of its own. When you open an issue, include the commit or version, the build, the Android version, the model connection type and which settings were on. Reproduce with synthetic data first.

```sh
adb shell getprop ro.build.version.release
adb shell dumpsys package dev.freedive.control | grep versionName
adb logcat -d -b crash
```

Leave out real screen content, keys, account details and recordings. For security or privacy problems, follow the [security policy](../.github/SECURITY.md).
