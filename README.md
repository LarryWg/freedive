<h1 align="center">
  <img src="docs/media/logo.png" width="112" height="112" alt="Pip and the pearl cursor"><br>
  Freedive
</h1>

<p align="center">
  <strong>Tell Pip what you want to do on your phone.</strong><br>
  Freedive is an open-source Android agent. Speak or type a goal, follow Pip’s pearl cursor through your apps and tap the red square to stop it.
</p>

<p align="center">
  <a href="https://github.com/LarryWg/freedive/releases/latest/download/Freedive-Control.apk">Download the APK</a> or visit the <a href="https://larrywg.github.io/freedive/">website</a>. Read in <a href="README.zh-CN.md" title="简体中文">中文</a>.
</p>

<p align="center">
  <img src="docs/media/freedive.webp" width="100%" alt="Pip and a pearl cursor next to a Pixel 9 drawing a whale.">
</p>

## Quick start

Install [**Freedive Control**](https://github.com/LarryWg/freedive/releases/latest) on Android 12 or later. You can also [build it from source](docs/ANDROID.md).

1. Open Freedive and tap **Choose a model**. Sign in, enter an API key, connect a server or use Gemini Nano on a supported phone. To use a free model on your computer, see [Run a model on your computer](docs/local-models.md).
2. Tap **Set up Pip** and enable **Freedive Control** in Android Accessibility.
3. In Freedive settings, turn on **Agent mode** to share visible text and controls with your model. On Android 14 or later you can also share screenshots. Both options start off.
4. Tap **Show Pip**, open another app and tap the floating Pip. Type *“Bring up my address book”* or tap the mic and say it. You can also open Pip with the [Ask Pip tile or assistant gesture](docs/ANDROID.md#optional-assistant).

Watch uncut Android emulator recordings at 1× with [GPT](https://larrywg.github.io/freedive/#run) or [Qwen](https://larrywg.github.io/freedive/#qwen).

For hands-free requests, turn on **[Keep listening after a task](docs/ANDROID.md#voice)** and tap the mic once. Each request starts fresh. Tap Stop to end the session.

For live video and voice, open **Settings → [Live sessions](docs/custom-models.md#live-sessions)** to share your screen and mic with GPT-Live using an OpenAI API key, or open Joyride for Skydive. The [Realtime option](docs/custom-models.md#live-mode) shares partial transcripts and screen updates.

Pip previews the next action and checks what changed. Quick navigation handles searches and ordinary taps. Edits need approval. If Pip loses the app or can’t verify a result, it tells you.

Ask *“What’s a lap time?”* for a [movable answer card](https://larrywg.github.io/freedive/#answer). Drag it out of the way or tap its handle to switch sides.

![Pip draws a kitten and a whale on two Pixel 9 recordings, stroke by stroke.](docs/media/ink.gif)

With streaming enabled, Pip can sketch as the first strokes arrive. Tap **Save** to keep the picture, or [watch Pip draw in Slate](https://larrywg.github.io/freedive/#cabin).

## Documentation

- [Android guide](docs/ANDROID.md) for building, installing and testing
- [Troubleshooting](docs/troubleshooting.md) when a build, install or setup step fails
- [Choose a model](docs/custom-models.md) for providers, servers and what each one receives
- [Screen controls](docs/control-commands.md) for commands Pip understands over other apps
- [Device results](docs/device-testing.md) and [speed tests](docs/performance.md)
- [Website source](website/) and [Pip in Blender](art/pip/)
- [Contributing](.github/CONTRIBUTING.md) and [reporting security problems](.github/SECURITY.md)

Freedive is released under the [MIT license](LICENSE).
