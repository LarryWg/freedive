# Pip

<img src="../../website/assets/hero-right.webp" alt="Pip in the hills" width="100%">

[Pip’s Blender scene](pip.py) builds the body, feet, eyes, mouth, individual hair strands and landscape from scratch. The same poses appear on the Android handle and the [website](../../website/). Motion shots animate the rig, lights or camera in 3D.

| Idle | Listening | Thinking | Working |
| --- | --- | --- | --- |
| ![Smile](renders/idle.png) | ![Listening](renders/listening.png) | ![Thinking](renders/thinking.png) | ![Working](renders/working.png) |
| Paused | Error | Done | Blink |
| ![Paused](renders/paused.png) | ![Error](renders/error.png) | ![Done](renders/done.png) | ![Blink](renders/blink.png) |

## The cursor

[Pip’s cursor](cursor.py) has a pearl shell, a lavender edge and a small smile. The Blender scene renders both directions so the face stays upright when the tip moves near an edge.

```sh
blender -b --factory-startup -t 4 --python-exit-code 1 -P art/pip/cursor.py -- --out ~/Pip --save
```

## Render

Run from the repository root with Blender 5.2. Save the editable scene and a first preview outside the checkout.

```sh
blender -b --factory-startup -t 4 --python-exit-code 1 -P art/pip/pip.py -- \
  --out ~/Pip --pose idle --size 768 --samples 24 --save
```

The [README logo](../../docs/media/logo.png) puts Pip and the pearl cursor in the same scene. To render it again, run the following command and copy `~/Pip/logo.png` to `docs/media/logo.png`.

```sh
blender -b --factory-startup -t 5 --python-exit-code 1 -P art/pip/pip.py -- \
  --out ~/Pip --shot logo --size 512 --samples 128 --save
```

Use `--shot hero` for the valley, `--shot product --screen capture.png` to light a phone with an actual screenshot, or `--motion` to render frames. Use `--stride 6 --density .5 --samples 6` for motion tests. The [script header](pip.py) lists the settings for the full renders.

## Android motion

The home screen plays a short wave once. The handle uses two mouth poses while Pip speaks. Rebuild the cutouts with Blender and FFmpeg from the repository root.

```sh
blender -b --factory-startup -t 3 --python-exit-code 1 -P art/pip/pip.py -- \
  --out ~/Pip --wave --size 448 --samples 54
ffmpeg -framerate 30 -i ~/Pip/pip-wave-frames/pip-%04d.png \
  -vf fps=24,scale=384:-1:flags=lanczos -c:v libwebp_anim -quality 82 \
  -compression_level 6 -pix_fmt bgra -loop 1 ~/Pip/pip_hello.webp
for pose in speaking murmur
do
  blender -b --factory-startup -t 3 --python-exit-code 1 -P art/pip/pip.py -- \
    --out ~/Pip --pose "$pose" --size 256 --samples 64
  ffmpeg -i ~/Pip/"$pose".png -c:v libwebp -quality 91 -compression_level 6 \
    -pix_fmt bgra ~/Pip/pip_"$pose".webp
done
```

Use `pip_hello.webp` in `src/control/res/drawable-nodpi` and both mouth poses in `src/assistant/res/drawable-nodpi`.

## Website motion

For a portrait render, add `--vertical` to either the hero or product animation. The camera reframes the 3D scene for a 9:16 display. At `--size 1920` each frame is 1080 × 1920. The two sequences go into `hero-loop-tall-frames` and `reveal-tall-frames`.

Keep **Render Properties → Performance → Persistent Data** off when rendering the animation from a saved scene. In Blender 5.2 on Metal, reusing the render data across poses left black flecks in the fur and erased the eye reflections. Check frames 19 and 61 after a continuous render. A single still can look clean even when the animation flickers.

## Tools

The shot and grooming workflow uses [Blender Skills](https://github.com/arjun988/blender-skills/tree/7b6c2b1). For in-process scene checks, pass `--mcp /path/to/addon.py` from a trusted checkout of [Blender MCP](https://github.com/ahujasid/mcp-for-blender/tree/4cae3ff). The script keeps the add-on's network listener off. Neither project is bundled with Freedive.
