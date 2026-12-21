# Freedive for Android

[![Pip with the Android app](assets/product.webp)](https://larrywg.github.io/freedive/#film)

The [36-second launch film](https://larrywg.github.io/freedive/#film) follows Pip from a voice request to a 22-stroke whale. It combines Pixel 9 and emulator recordings with Blender animation, music and sound effects. The separate [drawing short](https://larrywg.github.io/freedive/#cabin) shows 26 strokes in Slate on the emulator. The site serves the videos, captions and [Pip renders](../art/pip/) locally and uses the system font.

## Uncut recordings at 1×

Both runs show Freedive on an Android emulator at 1×, including typing, pauses and waits. Select a chapter to play from that step. The test connections ran on a separate Mac. The new male voice repeats the original words. The video frames and timing are unchanged. [See the device checks](../docs/device-testing.md).

- [GPT-6.2-Sol Ultrafast](https://larrywg.github.io/freedive/#run) used Codex signed in with ChatGPT. Android received a synthetic voice sample. After nine successful goals, Pip opens the requested YouTube results but cannot verify them and hands control back. The [standard GPT recording](https://github.com/LarryWg/freedive/releases/download/v0.5.0/Freedive-GPT-Standard.mp4) shows all ten goals verified with Live mode off.
- [Qwen3.5-4B](https://larrywg.github.io/freedive/#qwen) ran on the Mac with llama.cpp. Android received the same synthetic command in both runs. Both recordings have English captions.

The [voice](https://larrywg.github.io/freedive/#voice), [email draft](https://larrywg.github.io/freedive/#draft) and [YouTube search](https://larrywg.github.io/freedive/#youtube) clips use the emulator. The [answer](https://larrywg.github.io/freedive/#answer), [search](https://larrywg.github.io/freedive/#search), [pointing](https://larrywg.github.io/freedive/#point) and [stop](https://larrywg.github.io/freedive/#stop) clips come from physical Pixel 9 devices.

## Preview

The [live website](https://larrywg.github.io/freedive/) deploys from this folder through [GitHub Pages](../.github/workflows/pages.yml). Downloads link to the signed Control APK on GitHub Releases. To preview locally, run this command from the repository root.

```sh
python3 -m http.server 8080 --bind 127.0.0.1 --directory website
```

Open [localhost](http://127.0.0.1:8080/). The sketchbook and chapter tracks load over HTTP. Test replay, chapter jumps, voice playback, keyboard focus, reduced motion and both phone layouts before shipping.

To host the site elsewhere, serve this directory as static files with WebVTT served as `text/vtt`. Keep the download link pointed at the [signed release](../docs/ANDROID.md#tests-and-packaging). Shared video links wait for Play or a chapter selection. Short clips open muted and respect reduced motion and data saving.

## Publishing recordings

All screens play the same widescreen film. Keep `assets/freedive.mp4`, its English captions in `assets/freedive.vtt` and the still in `assets/film-poster.webp` together. Export an H.264 MP4 with AAC audio and the metadata at the start of the file for progressive playback.

Keep each uncut recording in `assets/` with its captions and chapters. For example, the GPT player loads `run.mp4`, `run.vtt` and `run-chapters.vtt`. The Qwen player uses the same filenames with `qwen` in place of `run`. Each chapter cue supplies a button title and start time.

The `#how` section in [index.html](index.html) labels each recording with `data-run` and `data-qwen`. Both currently use `emulator`. Use `pixel` only for physical Pixel 9 footage. The GPT setting labels the voice clip and also enables `draft.mp4` and `youtube.mp4` and assumes all seven clips are from the phone when set to `pixel`.

The demo voice was generated with [Caramel-2](https://github.com/naklecha/caramel-2).
