"""Rebuild Pip with Blender 5.2 and its bundled NumPy.

Run from the repository root. Use a separate output directory for masters.

    blender -b --factory-startup -t 4 --python-exit-code 1 -P art/pip/pip.py -- --out ~/Pip --pose idle --save

Append the flags below for each shot or use --help to see every pose and camera.

    Cutout   --pose idle
    Logo     --shot logo --size 512 --samples 128
    Valley   --shot hero --size 2304 --samples 108
    Hills    --shot hills --size 1536 --samples 72
    Plate    --shot hero-right --plate --size 2304 --samples 108
    Phone    --shot product --screen capture.png --size 2560 --samples 112
    Motion   --shot hero --motion --size 1920 --samples 48
    Reveal   --shot product --screen capture.png --motion --size 1920 --samples 48
    Vertical --shot hero --motion --vertical --size 1920 --samples 24
    Alpha    --motion --size 864 --samples 60
    Preview  --shot hero --motion --stride 6 --size 512 --samples 6 --density .5

The groom, lighting and camera take direction from arjun988/blender-skills
(MIT, 7b6c2b1). Optional --mcp accepts a trusted local path to addon.py from
ahujasid/mcp-for-blender (GPL-3.0-or-later, 4cae3ff). It checks and renders
the scene in the same Blender process without registering a network listener.
"""

import argparse
import importlib.util
import sys
from itertools import pairwise
from math import cos, pi, radians, sin, sqrt
from pathlib import Path

import bpy
import numpy as np
from mathutils import Vector

# Pitch, tilt and turn are angles in degrees. Feet can lift independently.
POSES = {
    'idle':       ((0, 0, 0), 1, (0, 0)),
    'listening':  ((-2, -13, 7), 1.009, (0, .157)),
    'thinking':   ((-8, 9, -17), .985, (.108, 0)),
    'working':    ((8, 5, 14), .974, (.12, .128)),
    'speaking':   ((-3, -3, 0), 1, (.08, .02)),
    'murmur':     ((-3, -3, 0), 1, (.08, .02)),
    'paused':     ((5, 0, 0), .931, (.029, .029)),
    'error':      ((6, -6, -2), .968, (.047, .047)),
    'done':       ((-4, 6, 3), 1.012, (.206, .093)),
    'blink':      ((0, 0, 0), 1, (0, 0)),
}


PRODUCT = {'product', 'product-right', 'product-portrait'}


def arguments():
    parser = argparse.ArgumentParser(
        prog='pip.py', description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    parser.add_argument('--out', type=Path, required=True, help='Destination directory for the render')
    parser.add_argument('--mcp', type=Path, help='Path to Blender MCP addon.py for in-process scene checks')
    parser.add_argument('--pose', choices=POSES, default='idle')
    parser.add_argument('--shot', default='cutout',
                        choices=('cutout', 'logo', 'hero', 'hero-right', 'hero-portrait', 'hero-close', 'portrait',
                                 'hills', *sorted(PRODUCT)))
    parser.add_argument('--screen', type=Path, help='Android screenshot for a product shot')
    parser.add_argument('--plate', action='store_true', help='Keep the landscape and Pip’s contact shadow')
    parser.add_argument('--motion', action='store_true', help='Render a looping hop or a phone reveal')
    parser.add_argument('--wave', action='store_true', help='Render the Android paw wave and wink')
    parser.add_argument('--vertical', action='store_true', help='Frame a hero or product animation for a phone')
    parser.add_argument('--stride', type=int, default=1, help='Frame step for motion previews')
    parser.add_argument('--size', type=int, default=1024, help='Long edge in pixels, default 1024')
    parser.add_argument('--samples', type=int, default=164, help='Cycles samples per pixel, default 164')
    parser.add_argument('--density', type=float, default=1.0, help='Fiber count multiplier, default 1')
    parser.add_argument('--cpu', action='store_true', help='Use the CPU even when Metal is available')
    parser.add_argument('--save', action='store_true', help='Save a portable Blender scene alongside the render')
    parser.add_argument('--no-denoise', action='store_true', help='Inspect raw Cycles samples')
    argv = sys.argv[sys.argv.index('--') + 1:] if '--' in sys.argv else []
    options = parser.parse_args(argv)
    if options.wave:
        if options.shot != 'cutout' or options.vertical:
            parser.error('The paw wave needs the square cutout camera.')
        options.motion = True
    if options.plate and (options.motion or options.shot in {'cutout', 'logo', 'hills'}):
        parser.error('A plate needs a still scene with Pip in the landscape.')
    if options.shot in PRODUCT and (not options.screen or not options.screen.is_file()):
        parser.error('Product shots need an Android screenshot passed with --screen.')
    if options.mcp and not options.mcp.is_file():
        parser.error('Pass the local path to Blender MCP addon.py.')
    if options.motion and (options.shot not in {'hero', 'cutout', 'product'} or options.pose != 'idle'):
        parser.error('Motion needs the idle pose and a hero, cutout or product camera.')
    if options.vertical and not (options.motion and options.shot in {'hero', 'product'}):
        parser.error('Use --vertical with --motion and --shot hero or product.')
    if min(options.size, options.samples, options.density, options.stride) <= 0:
        parser.error('Size, samples, density and stride must be positive.')
    return options


if not bpy.app.background:
    raise RuntimeError('Start Pip with Blender in background mode and factory startup.')

args = arguments()
args.out = args.out.expanduser().resolve()
args.out.mkdir(parents=True, exist_ok=True)
scene = bpy.context.scene
scene.name = 'Freedive / Pip'
generator = np.random.default_rng(421)
mcp = None
if args.mcp:
    spec = importlib.util.spec_from_file_location('blender_mcp', args.mcp)
    addon = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(addon)
    mcp = addon.BlenderMCPServer()
    mcp.execute_code("bpy.context.scene['Project'] = 'Freedive - Pip'")


def collection(name):
    col = bpy.data.collections.new(name)
    scene.collection.children.link(col)
    return col


def link(name, data, group, parent=None):
    obj = bpy.data.objects.new(name, data)
    group.objects.link(obj)
    obj.parent = parent
    return obj


def rgb(hex_code):
    v = np.array(list(bytes.fromhex(hex_code))) / 255
    return np.where(v <= .04045, v / 12.92, ((v + .055) / 1.055) ** 2.4)


def rgba(c):
    return (*c, 1.0)


def target(obj, where):
    obj.rotation_euler = (Vector(where) - obj.location).to_track_quat('-Z', 'Y').to_euler()


def setup():
    for obj in list(scene.objects):
        bpy.data.objects.remove(obj, do_unlink=True)
    scene.render.engine = 'CYCLES'
    if not args.cpu:
        prefs = bpy.context.preferences.addons['cycles'].preferences
        if 'METAL' in {d[0] for d in prefs.get_device_types(bpy.context)}:
            prefs.compute_device_type = 'METAL'
            # Use the same kernels across the shot.
            prefs.kernel_optimization_level = 'OFF'
            prefs.refresh_devices()
            for device in prefs.devices:
                device.use = device.type == 'METAL'
            if any(d.use for d in prefs.devices):
                scene.cycles.device = 'GPU'
    scene.cycles.samples = args.samples
    scene.cycles.use_adaptive_sampling = False
    scene.cycles.use_denoising = not args.no_denoise
    scene.cycles.max_bounces = 5
    scene.cycles.diffuse_bounces = 2
    scene.cycles.glossy_bounces = 3
    scene.cycles.transmission_bounces = 3
    scene.cycles.sample_clamp_indirect = 6.0
    scene.cycles.filter_width = 1.12
    scene.render.hair_type = 'STRIP'
    scene.render.hair_subdiv = 0
    scene.render.film_transparent = True
    scene.render.resolution_percentage = 100
    scene.render.resolution_x = args.size
    scene.render.resolution_y = args.size
    scene.render.image_settings.file_format = 'PNG'
    scene.render.image_settings.color_mode = 'RGBA'
    scene.render.image_settings.color_depth = '8'
    scene.render.image_settings.compression = 35
    scene.view_settings.view_transform = 'AgX'
    scene.view_settings.look = 'AgX - Medium High Contrast'
    scene.view_settings.exposure = .32
    scene.render.fps = 30
    scene.world = bpy.data.worlds.new('Blue hour')
    world = scene.world.node_tree.nodes.get('Background')
    world.inputs['Color'].default_value = (.80, .69, 1.0, 1)
    world.inputs['Strength'].default_value = .46
    bpy.context.preferences.filepaths.save_version = 0


setup()
body_group = collection('Pip / silhouette')
eyes_group = collection('Pip / expression')
hair_group = collection('Pip / groom')
lights = collection('COL_Lights')
cameras = collection('COL_Cameras')
pose = link('Pip', None, body_group)
pose.empty_display_size = .22


def material(name, color, roughness=.5, specular=.3, sheen=0):
    mat = bpy.data.materials.new(name)
    mat.diffuse_color = rgba(color)
    node = mat.node_tree.nodes.get('Principled BSDF')
    node.inputs['Base Color'].default_value = rgba(color)
    node.inputs['Roughness'].default_value = roughness
    node.inputs['Specular IOR Level'].default_value = specular
    node.inputs['Sheen Weight'].default_value = sheen
    return mat


def strands(name, ambient=.049):
    mat = bpy.data.materials.new(name)
    nt = mat.node_tree
    nt.nodes.clear()
    output = nt.nodes.new('ShaderNodeOutputMaterial')
    output.location = (250, 0)
    silk = nt.nodes.new('ShaderNodeBsdfHairPrincipled')
    silk.location = (-55, 0)
    silk.parametrization = 'COLOR'
    silk.inputs['Roughness'].default_value = .56
    silk.inputs['Radial Roughness'].default_value = .66
    silk.inputs['Random Roughness'].default_value = .2
    fiber = nt.nodes.new('ShaderNodeAttribute')
    fiber.attribute_name = 'Dye'
    fiber.location = (-315, 0)
    nt.links.new(fiber.outputs['Color'], silk.inputs['Color'])
    bounce = nt.nodes.new('ShaderNodeEmission')
    bounce.location = (-55, -470)
    bounce.inputs['Strength'].default_value = ambient
    nt.links.new(fiber.outputs['Color'], bounce.inputs['Color'])
    mixed = nt.nodes.new('ShaderNodeAddShader')
    mixed.location = (200, 0)
    output.location = (440, 0)
    nt.links.new(silk.outputs[0], mixed.inputs[0])
    nt.links.new(bounce.outputs[0], mixed.inputs[1])
    nt.links.new(mixed.outputs[0], output.inputs[0])
    mat.cycles.emission_sampling = 'NONE'
    return mat


def unit(x):
    return x / np.maximum(np.linalg.norm(x, axis=-1, keepdims=True), 1e-8)


def surface(v, size, shape):
    x, y, z = v.T
    if shape == 'pip':
        t = np.sign(z) * np.abs(z) ** .85
        radial = np.maximum(1 - t * t, 0) ** np.where(t > 0, .5, .35)
        radial = radial * (1.0 - .078 * t)
        length = np.hypot(x, y)
        radial = np.divide(radial, length, out=np.zeros_like(radial), where=length > 1e-6)
        x, y, z = x * radial, y * radial, t
    return np.stack((x, y, z), axis=1) * size


def ellipsoid(name, center, size, mat, group, parent=pose, shape='round', segments=80):
    mesh = bpy.data.meshes.new(name)
    longitude, latitude = np.meshgrid(np.arange(segments) * 2 * np.pi / segments,
                                      np.linspace(-np.pi / 2, np.pi / 2, segments // 2 + 1)[1:-1])
    ring = np.cos(latitude)
    vertices = np.stack([ring * np.sin(longitude), -ring * np.cos(longitude),
                         np.sin(latitude)], -1).reshape((-1, 3))
    vertices = np.vstack((vertices, [[0, 0, -1], [0, 0, 1]]))
    faces = []
    k = 0
    for _ in range(segments // 2 - 2):
        for i in range(segments):
            next_i = (i + 1) % segments
            faces.append((k + i, k + next_i, k + next_i + segments, k + i + segments))
        k += segments
    for i in range(segments):
        faces.append((len(vertices) - 2, (i + 1) % segments, i))
        faces.append((k + i, k + (i + 1) % segments, len(vertices) - 1))
    mesh.from_pydata(surface(vertices, size, shape).tolist(), [], faces)
    mesh.polygons.foreach_set('use_smooth', np.ones(len(faces), dtype=bool))
    mesh.update()
    obj = link(name, mesh, group, parent)
    obj.location = center
    mesh.materials.append(mat)
    return obj


def groom(obj, size, shape, count, length, radius, color, material):
    # A bent downy undercoat, local clumping, then sparse, longer flyaways.
    count = max(1, int(count * args.density))
    rng = generator
    sphere = unit(rng.normal(size=(count, 3)))
    if shape == 'hill':
        # Leave buried surfaces and the unseen back of each hill bare.
        above = sphere[:, 2] * size[2] + obj.location.z > -3.46
        front = (sphere[:, 1] < .42) | (sphere[:, 2] > .5)
        sphere = sphere[above & front & (sphere[:, 2] > -.35)]
        count = len(sphere)
        if count == 0:
            return
    roots = surface(sphere, size, shape)
    n = unit(roots / np.square(size))
    side = unit(np.cross(n, (0, 0, 1)))
    down = np.cross(n, side)
    direction = unit(n + down * np.abs(side[:, 0:1]) * .56)
    a, b, c = roots.T
    wave = np.sin(a * 32 + 2 * np.cos(c * 14) + b * 18)
    curl = np.sin(c * 39 + 1.7 * np.sin(a * 14) - b * 19)
    sway = (side * wave[:, None] + down * curl[:, None]) * .33
    bend = .36 * rng.normal(size=(count, 3))
    bend -= (bend * n).sum(1)[:, None] * n
    scale = np.clip(rng.normal(1, .25, size=(count, 1)), .42, 1.7)
    scale[rng.random(count) > .972] *= 1.34
    tint = np.full((count, 3), color)
    if shape == 'pip':
        blush = np.exp(-((np.abs(a) - .457) / .162) ** 2 - ((c - .097) / .108) ** 2) * (b < -.3)
        tint[:] += blush[:, None] * (rgb('ff4c72') - color) * .97
        region = np.exp(-((np.abs(a) - .31) / .16) ** 2 - ((c - .24) / .19) ** 2)
        region += np.exp(-(a / .23) ** 2 - ((c - .126) / .15) ** 2)
        scale *= 1 - .53 * np.minimum(region, 1)[:, None] * (b[:, None] < -.3)
        eyes = ((np.abs(a) - .301) / .142) ** 2 + ((c - .23) / .171) ** 2
        lips = (a / .172) ** 2 + ((c - .146) / .099) ** 2
        trim = ((eyes < 1) | (lips < 1)) & (b < -.3)
        scale[trim] = np.minimum(scale[trim], .355)
    tint *= rng.uniform(.91, 1.05, (count, 1))
    s = np.linspace(0, 1, 5)[None, :, None]
    flow = direction[:, None, :] + bend[:, None, :] + s * (sway + .15 * down)[:, None, :]
    kink = rng.normal(scale=.052, size=(count, 5, 3)) * s ** .7
    points = roots[:, None, :] + (length * scale[:, None, :]) * (s * flow + kink - .07 * n[:, None, :])
    if shape == 'pip':
        # Tuck away long strays around the eyes and embroidery.
        px, py, pz = points.transpose(2, 0, 1)
        eyes = ((np.abs(px) - .31) / .089) ** 2 + ((pz - .24) / .109) ** 2
        lips = (px / .128) ** 2 + ((pz - .146) / .067) ** 2
        trim = np.any(((eyes < 1) | (lips < 1)) & (py < -.69), axis=1)
        if args.pose in {'done', 'speaking', 'murmur'}:
            laugh = (px / .172) ** 2 + ((pz - .145) / .132) ** 2
            trim |= np.any(((laugh < 1) | (eyes < 2.04)) & (py < -.65), axis=1)
        if args.pose in {'thinking', 'error'}:
            brow = ((np.abs(px) - .308) / .147) ** 2 + ((pz - .43) / .117) ** 2
            if args.pose == 'thinking':
                brow[px > 0] = 2
            trim |= np.any((brow < 1) & (py < -.56), axis=1)
        points[trim] = roots[trim, None, :] + (points[trim] - roots[trim, None, :]) * .4
    thickness = radius * rng.uniform(.6, 1.3, (count, 1)) * np.array([1, .93, .78, .52, .066])[None, :]
    data = bpy.data.hair_curves.new(obj.name + ' / fibers')
    data.add_curves([5] * count)
    data.attributes['position'].data.foreach_set('vector', points.astype('f').ravel())
    data.attributes.new('radius', 'FLOAT', 'POINT').data.foreach_set('value', thickness.astype('f').ravel())
    dye = data.attributes.new('Dye', 'FLOAT_COLOR', 'CURVE')
    dye.data.foreach_set('color', np.column_stack((tint, np.ones(count))).astype('f').ravel())
    data.materials.append(material)
    data.update_tag()
    return link('Groom / ' + obj.name, data, hair_group, obj)


def area(role, location, strength, size, color, point=(0, 0, 0)):
    data = bpy.data.lights.new(role, 'AREA')
    data.energy = strength
    data.color = color
    data.size = size
    data.shape = 'DISK'
    light = link(role, data, lights)
    light.location = location
    target(light, point)
    return light


def studio():
    area('LGT_Key_Window', (-3.4, -3.65, 4.75), 692, 2.75, (1, .86, .73))
    area('LGT_Fill_Sky', (3.9, -3.9, 1.8), 195, 3.6, (.67, .8, 1))
    area('LGT_Rim_Sun', (2, 1.6, 3.15), 790, 2.55, (1, .85, .67))
    bounce = area('LGT_Bounce_Rose', (-.5, -1.85, -3.2), 192, 3.3, (1, .32, .44))
    bounce.visible_glossy = False


def camera(location, look, span=2.58):
    data = bpy.data.cameras.new('Portrait')
    data.type = 'ORTHO'
    data.ortho_scale = span
    obj = link('CAM_Pip_Portrait', data, cameras)
    obj.location = location
    target(obj, look)
    scene.camera = obj
    return obj


def stitch(label, points, width, mat):
    curve = bpy.data.curves.new(label, 'CURVE')
    curve.dimensions = '3D'
    curve.resolution_u = 8
    curve.bevel_depth = width
    curve.bevel_resolution = 4
    path = curve.splines.new('POLY')
    path.points.add(len(points) - 1)
    for p, position in zip(path.points, points):
        p.co = (*position, 1)
    curve.materials.append(mat)
    obj = link(label, curve, eyes_group, pose)
    for tip in [points[0], points[-1]]:
        ellipsoid(label + ' / tip', tip, [width] * 3, mat, eyes_group, segments=20)
    return obj


WHITE = rgb('fffaf8')
BODY = (.947, .821, .955)


def face_y(x, z, depth=0.0):
    t = z / BODY[2]
    radius = (1 - t * t) ** (.5 if t > 0 else .35) * (1 - .078 * t)
    return -BODY[1] * sqrt(max(0, radius * radius - (x / BODY[0]) ** 2)) - depth


def embroidery(label, path, width, mat, depth=.08):
    points = []
    for t in np.linspace(-1, 1, 33):
        x, z = path(t)
        points.append((x, face_y(x, z, depth), z))
    return stitch('Pip / ' + label, points, width, mat)


def pip_eyes(mood, sign, chocolate, thread):
    x = sign * .310
    z = .24
    if mood in {'done', 'blink', 'paused'}:
        if mood == 'done':
            line = lambda t: (x + .089 * t, .29 - .068 * t * t)
        else:
            line = lambda t: (x + .087 * t, .219 + .03 * t * t)
        embroidery('eyelid', line, .024, thread)
        return
    if mood == 'thinking' and sign == -1:
        embroidery('raised brow', lambda t: (x + .068 * t, .423 + .024 * (1 - t * t) + .015 * t), .016, thread, .128)
    elif mood == 'error':
        embroidery('worry', lambda t: (x + .069 * t, .425 - .056 * t * sign + .008 * (1 - t*t)), .017, thread, .127)
    eye_size = {
        'listening': (.088, .072, .109),
        'thinking':  (.076, .065, .09 if sign == -1 else .078),
        'working':   (.078, .065, .082),
        'error':     (.091, .074, .103),
    }.get(mood, (.083, .067, .101))
    eye = ellipsoid('Pip / eye', (x, face_y(x, z, .058), z), eye_size, chocolate, eyes_group)
    eye.rotation_euler.z = sign * .235
    eyes.append(eye)


def pip_mouth(mood, thread):
    if mood == 'listening':
        ellipsoid('Pip / ooh', (0, -.889, .131), (.054, .038, .059), thread, eyes_group)
    elif mood in {'done', 'speaking'}:
        tongue = material('Pip / strawberry', rgb('ff7c94'), .51)
        laugh = ellipsoid('Pip / laugh', (0, -.881, .194), (.129, .04, .138), thread, eyes_group)
        for v in laugh.data.vertices:
            if v.co.z > 0:
                v.co.z *= .14
            v.co.z += .024 * (v.co.x / .129) ** 2
        ellipsoid('Pip / tongue', (0, -.911, .105), (.069, .023, .032), tongue, eyes_group)
    elif mood == 'thinking':
        embroidery('hmm', lambda t: (.063 * t, .143 - .01 * t + .012 * t * t), .02, thread)
    elif mood == 'working':
        embroidery('intent', lambda t: (.107 * t, .147 + .027 * t * t + .003 * t), .021, thread)
        tongue = material('Pip / strawberry', rgb('ff647e'), .61)
        lick = ellipsoid('Pip / concentration', (.067, -.878, .115), (.038, .019, .054), tongue, eyes_group)
        lick.rotation_euler.y = -.34
    elif mood == 'paused':
        embroidery('rest', lambda t: (.074 * t, .138 + .021 * t * t), .018, thread)
    elif mood == 'error':
        embroidery('frown', lambda t: (.079 * t, .153 - .046 * t * t), .021, thread)
    else:
        embroidery('smile', lambda t: (.110 * t, .127 + .054 * t * t), .0205, thread)


eyes = []
paws = []


def build_pip(mood):
    plush = material('Pip / ivory felt', WHITE, .86, .1, .18)
    fluff = strands('Pip / brushed silk')
    chocolate = material('Pip / polished cocoa', rgb('20101a'), .18, .25)
    thread = material('Pip / embroidery thread', rgb('281421'), .67, .2)
    angles, height, lift = POSES[mood]
    pose.rotation_euler = tuple(map(radians, angles))
    pose.scale = (1 / sqrt(height), 1, height)
    body = ellipsoid('Pip / coat', (0, 0, 0), BODY, plush, body_group, shape='pip', segments=128)
    groom(body, BODY, 'pip', 168000, .113, .00184, WHITE, fluff)
    for sign, raised in zip((-1, 1), lift):
        size = (.222, .292, .244)
        position = (sign * (.434 + raised * .26), -.683 - raised * .49, -.743 + raised)
        foot = ellipsoid('Pip / paw', position, size, plush, body_group)
        foot.rotation_euler.y = sign * (.34 + raised)
        groom(foot, size, 'round', 11800, .055, .00142, WHITE, fluff)
        paws.append(foot)
        pip_eyes(mood, sign, chocolate, thread)
    pip_mouth(mood, thread)


# Each row sets center, radii, dye and full-sphere strand count.
HILLS = [
    ('Petal', (-.34, -.40, -2.95), (2.84, 2.68, 1.97), 'f24c7b', 514000),
    ('Apricot', (-3.38, .17, -2.08), (1.94, 1.78, 1.81), 'ff8b54', 131000),
    ('Honey', (2.75, .18, -1.97), (1.8, 1.68, 1.44), 'ff961e', 134000),
    ('Sprout', (-1.92, 2.18, -1.32), (1.54, 1.35, 1.30), 'd9ed6d', 92000),
    ('Pool', (2.34, 2.44, -1.48), (2.0, 1.9, 1.99), '61bed6', 134000),
    ('Sorbet', (-3.57, 3.33, -1.15), (1.92, 1.86, 1.87), 'fb6c98', 121000),
    ('Marigold', (-1.16, 4.97, -.69), (1.59, 1.32, 1.40), 'ff8e22', 94000),
    ('Melon', (1.28, 5.15, -1.28), (1.98, 1.67, 1.51), 'ffa894', 84000),
    ('Lilac', (4.35, 4.96, -.80), (1.76, 1.47, 1.76), 'a383f9', 68000),
    ('Pear', (-3.39, 6.42, -1.12), (2.13, 1.85, 1.97), 'cde766', 73000),
    ('Clematis', (.94, 7.38, -.97), (1.82, 1.55, 1.86), 'af9be9', 59000),
    ('Berry', (3.47, 7.45, -.59), (2.11, 1.9, 2.24), 'f8658a', 73000),
    ('Pollen', (-5.73, 5.03, -1.73), (1.93, 1.63, 1.61), 'ffcc54', 58000),
    ('Aqua', (-5.67, 1.95, -2.02), (1.78, 1.57, 1.83), '63c6d4', 69000),
    ('Coral', (4.88, -.83, -1.54), (1.91, 1.9, 1.49), 'ff765d', 90000),
    ('Grape', (1.25, -2.77, -2.96), (1.39, 1.33, 1.76), 'af9af9', 127000),
    ('Peach', (3.52, -1.99, -2.43), (1.58, 1.21, 1.7), 'ffa695', 93000),
    ('Mint', (-3.33, -2.39, -2.45), (1.81, 1.67, 1.77), '83d8dc', 103000),
    ('Lemon', (-.67, -3.93, -3.11), (1.58, 1.44, 1.57), 'fbd664', 101000),
]


def sky(group):
    backdrop = bpy.data.meshes.new('Dawn')
    backdrop.from_pydata([(-25, 12, -8), (25, 12, -8), (25, 12, 8), (-25, 12, 8)], [], [(0, 1, 2, 3)])
    obj = link('Seamless / dawn', backdrop, group)
    obj.visible_diffuse = obj.visible_shadow = obj.visible_glossy = obj.visible_transmission = False
    mat = bpy.data.materials.new('Dawn / sherbet blue')
    mat.cycles.emission_sampling = 'NONE'
    nt = mat.node_tree
    nt.nodes.clear()
    output = nt.nodes.new('ShaderNodeOutputMaterial')
    output.location = (300, 0)
    emit = nt.nodes.new('ShaderNodeEmission')
    emit.inputs['Strength'].default_value = 2.25
    emit.location = (60, 0)
    gradient = nt.nodes.new('ShaderNodeValToRGB')
    gradient.location = (-240, 0)
    ramp = gradient.color_ramp
    ramp.interpolation = 'EASE'
    ramp.elements[0].position = .366
    ramp.elements[0].color = rgba(rgb('ffeddc'))
    ramp.elements[1].position = .638
    ramp.elements[1].color = rgba(rgb('438afa'))
    ramp.elements.new(.491).color = rgba(rgb('87bfff'))
    split = nt.nodes.new('ShaderNodeSeparateXYZ')
    split.location = (-460, 0)
    tex = nt.nodes.new('ShaderNodeTexCoord')
    tex.location = (-700, 0)
    nt.links.new(tex.outputs['Generated'], split.inputs[0])
    nt.links.new(split.outputs['Z'], gradient.inputs[0])
    nt.links.new(gradient.outputs[0], emit.inputs['Color'])
    nt.links.new(emit.outputs[0], output.inputs[0])
    backdrop.materials.append(mat)


def landscape(shot):
    scene.render.film_transparent = False
    group = collection('Valley / felt hills')
    sky(group)
    fibers = strands('Valley / velour', .013)
    for name, (x, y, z), size, dye, count in HILLS:
        if args.motion and shot == 'hero' and name == 'Pool':
            # Keep the leap clear of the narrow gap between hills.
            x -= .83
            size = (size[0] + .55, size[1], size[2])
        if shot in {'hero-right', 'product-right'}:
            z -= min(max(-x - .43, 0) * .88, 2.53)
            if name == 'Clematis':
                x += 1.09
                z -= .55
            if name == 'Berry':
                x += .52
                z += .17
        if shot in {'hero-portrait', 'portrait'} and name in {'Clematis', 'Marigold'}:
            z += .17 if shot == 'hero-portrait' else .91
        if shot == 'portrait':
            if name == 'Berry':
                x -= .59
                z += .82
            if name == 'Pool':
                x -= .2
                z += .05
            if name == 'Honey':
                x -= .26
                z += .27
            if name == 'Sorbet':
                x += .95
                z += .71
            if name == 'Sprout':
                x += .09
            if name == 'Pear':
                x += 1.23
                z += 1.03
            if name == 'Grape':
                x -= .84
            if name == 'Peach':
                x -= .98
                z -= .31
        color = rgb(dye) ** 1.64 * (.8 if shot == 'hills' else .72)
        felt = material('Valley / ' + name, color, .9, .1, .11)
        mountain = ellipsoid(name, (x, y, z), size, felt, group, parent=None, segments=100)
        radius = .0029 if name == 'Petal' else .0045 + max(y, 0) * .00021
        groom(mountain, size, 'hill', count, .088, radius, color, fibers)
    if shot != 'hills':
        scene.world.node_tree.nodes['Background'].inputs['Strength'].default_value = .36
        area('LGT_Candy', (-1.95, -1.86, .38), 43, 2.3, (1, .55, .41))
        area('LGT_Top', (.65, .34, 2.28), 190, 1.90, (1, .84, .67))
    area('LGT_Key_Morning', (5.1, .45, 6.73), 3190, 2.01, (1, .82, .65))
    area('LGT_Fill_Skylight', (-3.2, -6.2, 5.52), 988, 4.2, (.94, .85, 1))
    area('LGT_Eyelight', (2.47, -5.1, 1.26), 244, 2.19, (.77, .89, 1))
    area('LGT_Sunkiss', (1.86, 2.72, 4.12), 1070, 2.36, (1, .86, .74))


def shell(group, parent, name, center, size, corner, bevel, shader):
    # Sweep the machined cross section around four rounded corners.
    width, depth, height = size
    phases = np.linspace(0, pi / 2, 5)
    profile = [(-depth / 2 + bevel * (1 - cos(t)), bevel * (1 - sin(t))) for t in phases]
    profile += [(-y, inset) for y, inset in reversed(profile)]
    if depth == 0:
        profile = [(0, 0)]
    vertices = []
    for y, inset in profile:
        for i, (sx, sz) in enumerate(((1, 1), (-1, 1), (-1, -1), (1, -1))):
            for angle in np.linspace(i * pi / 2, (i + 1) * pi / 2, 25):
                x = (width / 2 - corner) * sx + (corner - inset) * cos(angle)
                z = (height / 2 - corner) * sz + (corner - inset) * sin(angle)
                vertices.append((x, y, z))
    edges = len(vertices) // len(profile)
    faces = [tuple(range(edges))]
    for ring in range(len(profile) - 1):
        for i in range(edges):
            a = ring * edges + i
            b = ring * edges + (i + 1) % edges
            faces.append((a, a + edges, b + edges, b))
    if depth:
        faces.append(tuple(reversed(range(len(vertices) - edges, len(vertices)))))
    mesh = bpy.data.meshes.new(name)
    mesh.from_pydata(vertices, [], faces)
    mesh.materials.append(shader)
    if depth:
        for face in mesh.polygons[1:-1]:
            face.use_smooth = True
    else:
        uv = mesh.uv_layers.new(name='Capture')
        for loop in mesh.loops:
            x, _, z = vertices[loop.vertex_index]
            uv.data[loop.index].uv = (x / width + .5, z / height + .5)
    mesh.update()
    obj = link(name, mesh, group, parent)
    obj.location = center
    return obj


def logo():
    studio()
    camera((0, -9, 0), (0, 0, 0), 3.04)
    pose.location = (-.135, 0, .015)
    pose.rotation_euler = tuple(map(radians, (3, -6, 6)))
    pose.scale *= 1.065

    group = collection('Freedive / logo')
    tile = material('Violet enamel', rgb('9e94ff'), .42, .3)
    tree = tile.node_tree
    coords = tree.nodes.new('ShaderNodeTexCoord')
    split = tree.nodes.new('ShaderNodeSeparateXYZ')
    shades = tree.nodes.new('ShaderNodeValToRGB')
    shades.color_ramp.elements[0].color = rgba(rgb('5738ca'))
    shades.color_ramp.elements[1].color = rgba(rgb('778af8'))
    tree.links.new(coords.outputs['Generated'], split.inputs[0])
    tree.links.new(split.outputs['Z'], shades.inputs[0])
    tree.links.new(shades.outputs['Color'], tree.nodes['Principled BSDF'].inputs['Base Color'])
    shell(group, None, 'Enamel tile', (0, 1.215, 0), (3, .26, 3), .68, .084, tile)

    star = material('Sunlight', rgb('ffba22'), .30, .30)
    for x, z, radius in [(1.03, .903, .14), (.787, 1.119, .068)]:
        surface = bpy.data.curves.new('Sparkle', 'CURVE')
        surface.dimensions = '2D'
        surface.fill_mode = 'BOTH'
        surface.bevel_depth = radius * .035
        surface.bevel_resolution = 5
        path = surface.splines.new('POLY')
        path.points.add(63)
        path.use_cyclic_u = True
        for i, point in enumerate(path.points):
            t = i * pi / 32
            point.co = (.76 * radius * cos(t)**3, radius * sin(t)**3, 0, 1)
        obj = link('Sparkle', surface, group)
        obj.location = (x, .732, z)
        obj.rotation_euler.x = pi / 2
        obj.data.materials.append(star)

    # Turn the original cursor toward the portrait camera.
    spec = importlib.util.spec_from_file_location('pearl', Path(__file__).with_name('cursor.py'))
    pearl = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(pearl)
    pointer = link('Pearl pointer', None, group)
    existing = set(scene.objects)
    contour = pearl.outline()
    pearl.rim(contour, False, .019)
    pearl.face(pearl.shell(contour, False, 0), 0)
    for part in set(scene.objects) - existing:
        part.parent = pointer
    pointer.location = (.826, -1.16, -.747)
    pointer.scale = (.306,) * 3
    pointer.rotation_euler.x = pi / 2


def phone(screen):
    group = collection('Phone / studio model')
    phone = link('Phone / mount', None, group)
    phone.empty_display_size = .25
    phone.location = (.676, .08, .661)
    phone.rotation_euler = tuple(map(radians, (-8, 7, -19)))
    satin = material('Phone / polished aluminum', rgb('c0c9d6'), .204, .52)
    satin.node_tree.nodes['Principled BSDF'].inputs['Metallic'].default_value = .94
    bright = material('Phone / silver bevel', rgb('e3e6fa'), .096, .52)
    bright.node_tree.nodes['Principled BSDF'].inputs['Metallic'].default_value = .98
    obsidian = material('Phone / obsidian glass', rgb('0b0d14'), .105, .26)
    seam = material('Phone / joint', rgb('30303e'), .51, .21)
    black = material('Phone / punch hole', rgb('060711'), .37, .019)
    lens = material('Phone / coated lens', rgb('142348'), .209, .16)
    display = material('Phone / display', rgb('000000'), .118, .017)
    display.cycles.emission_sampling = 'NONE'
    nt = display.node_tree
    glass = nt.nodes['Principled BSDF']
    texture = nt.nodes.new('ShaderNodeTexImage')
    texture.location = (-675, -155)
    texture.name = 'Android screenshot'
    texture.label = 'Replace with Android capture'
    image = bpy.data.images.load(str(screen))
    image.colorspace_settings.name = 'AgX Base sRGB'
    image.pack()
    image.filepath_raw = '//' + screen.name
    texture.image = image
    texture.extension = 'EXTEND'
    texture.interpolation = 'Closest'
    # Preserve small dark text under the scene's soft highlight roll-off.
    response = nt.nodes.new('ShaderNodeVectorMath')
    response.operation = 'MINIMUM'
    response.location = (-360, -155)
    response.inputs[1].default_value = (4, 4, 4)
    nt.links.new(texture.outputs['Color'], response.inputs[0])
    nt.links.new(response.outputs[0], glass.inputs['Emission Color'])
    glass.inputs['Emission Strength'].default_value = .732
    height = 3.45
    panel = height - .096
    width = panel * image.size[0] / image.size[1] + .096
    shell(group, phone, 'Rail', (0, 0, 0), (width, .172, height), .197, .027, satin)
    shell(group, phone, 'Rim', (0, -.082, 0), (width - .012, .02, height - .012), .19, .009, bright)
    shell(group, phone, 'Glass', (0, -.092, 0), (width - .028, .021, height - .028), .184, .009, obsidian)
    face = shell(group, phone, 'Display', (0, -.103, 0), (width - .096, 0, panel), .152, 0, display)
    face.visible_diffuse = face.visible_glossy = face.visible_shadow = False
    shell(group, phone, 'Speaker', (0, -.101, 1.699), (.284, .007, .011), .005, .002, black)
    for x in (-1, 1):
        for z in (-1.282, 1.333):
            band = shell(group, phone, 'Band', (x * width / 2, 0, z), (.125, .002, .02), .006, .0007, seam)
            band.rotation_euler.z = pi / 2
    for name, z, length in [('Power', .743, .228), ('Volume', .292, .414)]:
        for offset, inset, mat in [(.001, .018, seam), (.009, 0, satin)]:
            key = shell(group, phone, name, (width / 2 + offset, .006, z),
                        (.066 + inset, .024, length + inset), .029, .008, mat)
            key.rotation_euler.z = pi / 2
    ellipsoid('Front camera', (0, -.104, 1.583), (.031, .004, .031), black, group, phone)
    ellipsoid('Lens', (0, -.108, 1.583), (.016, .003, .016), lens, group, phone)
    strip = area('LGT_Silverline', (3.47, -1.35, 4.03), 112, .39, (1, .93, .84), phone.location)
    strip.data.shape = 'RECTANGLE'
    strip.data.size_y = 3.8
    strip.visible_diffuse = False
    pose.location = (-.91, -.58, -.37)
    pose.rotation_euler = tuple(map(radians, (-7, 5, 20)))
    pose.scale = (.666, .666, .666)


def landscape_camera(shot):
    # The span is the long edge of the miniature set in camera space.
    ratio, span, center, angle, aperture = {
        'hero':          ((16, 9), 7.65, (0, 0, .03), .098, .35),
        'hero-right':    ((16, 9), 8.37, (-1.98, 0, .58), .09, .33),
        'hero-portrait': ((9, 16), 6.27, (0, 0, .37), .104, .36),
        'hero-close':    ((16, 9), 2.6, (.068, 0, .203), .072, .85),
        'portrait':      ((9, 16), 6.5, (0, 0, .29), .122, .37),
        'hills':         ((4, 3), 6.15, (0, 0, .21), .106, .25),
        'product':       ((16, 9), 7.22, (0, 0, .658), .087, 1.84),
        'product-right': ((16, 9), 7.58, (-1.48, 0, .658), .087, 1.84),
        'product-portrait': ((4, 5), 4.75, (.048, 0, .648), .087, 1.87),
    }[shot]
    w, h = ratio
    scene.render.resolution_x = round(args.size * w / max(w, h))
    scene.render.resolution_y = round(args.size * h / max(w, h))
    data = bpy.data.cameras.new(shot)
    data.type = 'PERSP'
    data.sensor_fit = 'AUTO'
    data.lens = 85
    distance = span * data.lens / data.sensor_width
    data.dof.use_dof = True
    focus_offset = .1 if shot in PRODUCT else .46
    data.dof.focus_distance = distance - (.8 if shot == 'hero-close' else focus_offset)
    data.dof.aperture_fstop = aperture
    data.dof.aperture_blades = 9
    obj = link('CAM_' + shot, data, cameras)
    obj.location = Vector(center) + Vector((0, -cos(angle), sin(angle))) * distance
    target(obj, center)
    scene.camera = obj
    return obj


def ease(frame, keys):
    for (start, a), (end, b) in pairwise(keys):
        if frame <= end:
            t = max(0, (frame - start) / (end - start))
            return a + (b - a) * (t * t * (3 - 2 * t))
    return keys[-1][1]


def keyframe(obj, frame, *channels):
    for channel in channels:
        obj.keyframe_insert(channel, frame=frame)


def hop(frame):
    # A 0.6 second ballistic arc at 30 fps.
    seconds = (frame - 52) / 30
    return max(0, .5 * 9.81 * seconds * (.6 - seconds))


def animate():
    scene.frame_start = 1
    scene.frame_end = 90 if args.shot == 'product' else 120
    scene.frame_step = args.stride
    # A stale Cycles cache can turn the fur or eye reflections black.
    scene.render.use_persistent_data = False
    scene.cycles.use_animated_seed = False
    lids = []
    for eye in eyes:
        eye.shape_key_add(name='Open')
        lid = eye.shape_key_add(name='Laughing eyes')
        lid.value = 0
        for p in lid.data:
            p.co.z = .173 * p.co.z + .018 - .036 * (p.co.x / .083) ** 2
            p.co.x *= 1.09
            p.co.y *= .24
        lids.append(lid)
    if args.shot == 'product':
        reveal(lids)
    elif args.wave:
        wave(lids)
    else:
        hop_loop(lids)
    scene.frame_set(1)


def wave(lids):
    scene.frame_end = 42
    for frame in range(1, scene.frame_end + 1):
        # Lean onto the supporting paw before the other one waves.
        lean = ease(frame, [(1, 0), (6, -.13), (16, 1), (25, .88), (35, -.12), (42, 0)])
        lift = ease(frame, [(1, 0), (6, 0), (14, 1), (19, .69), (24, 1), (33, 0), (42, 0)])
        stretch = ease(frame, [(1, 1), (6, .956), (13, 1.036), (22, 1.012), (33, .967), (38, 1.008), (42, 1)])
        pose.scale = (1 / sqrt(stretch), 1 / sqrt(stretch), stretch)
        pose.rotation_euler = tuple(map(radians, (-3 * lift, -8 * lean, 8 * lift)))
        pose.location = (-.079 * lean, 0, .84 * (stretch - 1))
        keyframe(pose, frame, 'rotation_euler', 'location', 'scale')
        for sign, foot in zip((-1, 1), paws):
            raised = lift if sign == 1 else 0
            point = Vector((sign * (.434 + .16 * raised) - .06 * lean, -.683 - .29 * raised, -.743 + .52 * raised))
            foot.location = pose.rotation_euler.to_matrix().inverted() @ (point - pose.location)
            for axis in range(3):
                foot.location[axis] /= pose.scale[axis]
            foot.rotation_euler.y = sign * (.34 + .74 * raised)
            keyframe(foot, frame, 'location', 'rotation_euler')
        lids[1].value = ease(frame, [(1, 0), (11, 0), (15, 1), (21, 1), (26, 0), (42, 0)])
        keyframe(lids[1], frame, 'value')


def reveal(lids):
    camera = scene.camera
    light = scene.objects['LGT_Silverline']
    mount = scene.objects['Phone / mount']
    scene.render.use_motion_blur = True
    scene.render.motion_blur_shutter = .33
    start = Vector((.795, -.01, 1.218))
    center = Vector((0, 0, .658))
    length = (camera.location - center).length
    for frame, title in [(1, 'Hello'), (26, 'Dolly'), (51, 'Wink'), (69, 'Hold')]:
        scene.timeline_markers.new(title, frame=frame)
    # Settle gently into the poster composition, then hold for 21 frames.
    for frame in range(1, 70):
        t = (frame - 1) / 68
        s = t ** 3 * (10 + t * (-15 + 6 * t))
        distance = 4.721 * (length / 4.721) ** s
        look = start.lerp(center, s)
        swing = .321 * (1 - s) ** 1.68
        pitch = .017 + .07 * s
        axis = Vector((sin(swing) * cos(pitch), -cos(swing) * cos(pitch), sin(pitch)))
        camera.location = look + axis * distance
        target(camera, look)
        camera.data.dof.focus_distance = distance - .027 - .073 * s
        camera.data.dof.aperture_fstop = 1.02 + .82 * s
        keyframe(camera, frame, 'location', 'rotation_euler')
        keyframe(camera.data, frame, 'dof.focus_distance', 'dof.aperture_fstop')
        light.location = (1.55 + 1.92 * s + 2.17 * sin(pi * s), -2.6 + 1.25 * s, 2.35 + 1.68 * s)
        light.data.energy = 112 + 167 * sin(pi * s) ** 2
        target(light, mount.location)
        keyframe(light, frame, 'location', 'rotation_euler')
        keyframe(light.data, frame, 'energy')
        nod = ease(frame, [(1, 0), (27, .02), (48, 1), (65, 0)])
        pose.rotation_euler = tuple(map(radians, (-7 + 4 * nod, 5 - 9 * nod, 20 - 13 * nod)))
        keyframe(pose, frame, 'rotation_euler')
        lids[1].value = ease(frame, [(1, 0), (47, 0), (51, 1), (54, 1), (58, 0)])
        keyframe(lids[1], frame, 'value')


def hop_loop(lids):
    camera = scene.camera
    wide = args.shot == 'hero'
    center = Vector((0, 0, .03))
    camera_start = camera.location.copy()
    if not wide:
        camera.data.ortho_scale = 2.98
        camera.location.z += .205
    for n, title in [(1, 'Breathe'), (22, 'Listen'), (47, 'Dip'), (61, 'Hop'), (72, 'Land'), (93, 'Wink')]:
        scene.timeline_markers.new(title, frame=n)
    for frame in range(1, scene.frame_end + 2):
        angle = 2 * pi * (frame - 1) / 120
        air = hop(frame)
        stretch = ease(frame, [(1, 1), (40, 1), (47, .877), (52, 1.076), (61, 1.008),
                               (68, 1.051), (72, .863), (79, 1.041), (85, .987), (95, 1), (121, 1)])
        stretch += .011 * sin(2 * angle)
        pitch = ease(frame, [(1, -3), (13, -2), (32, -7), (41, -5), (47, 4), (54, -6), (61, -9),
                             (70, 2), (73, 7), (81, -4), (100, -3), (121, -3)])
        tilt = ease(frame, [(1, 4), (13, 5), (29, -11), (41, -8), (51, 1), (61, 9), (72, -1),
                            (80, 3), (95, -9), (110, 3), (121, 4)])
        turn = ease(frame, [(1, 12), (13, 15), (29, -16), (38, -13), (49, -1), (61, 5),
                            (73, 1), (93, 0), (110, 10), (121, 12)])
        if not wide:
            pitch += 3
            tilt -= 4
            turn -= 12 * (.5 + .5 * cos(angle)) ** 4
        pose.location = (.024 * sin(angle), 0, air + (stretch - 1) * .84)
        pose.scale = (1 / sqrt(stretch), 1 / sqrt(stretch), stretch)
        pose.rotation_euler = tuple(map(radians, (pitch, tilt, turn)))
        keyframe(pose, frame, 'rotation_euler', 'location', 'scale')
        # The paws press into the felt, then trail behind in the air.
        rot = pose.rotation_euler.to_matrix()
        for sign, foot in zip((-1, 1), paws):
            flight = hop(frame - 1 if sign < 0 else frame - 2)
            x = sign * (.434 + flight * .18)
            y = -.683 - flight * .17
            world_z = -.743 + air + flight * (.45 if sign < 0 else .23)
            z = (world_z - pose.location.z - rot[2][0] * x * pose.scale.x - rot[2][1] * y * pose.scale.y)
            foot.location = (x, y, z / (rot[2][2] * stretch))
            foot.scale = (sqrt(stretch), sqrt(stretch), 1 / stretch)
            foot.rotation_euler.y = sign * (.34 + flight * .54)
            keyframe(foot, frame, 'location', 'rotation_euler', 'scale')
        for sign, lid in zip((-1, 1), lids):
            closed = ease(frame, [(1, 0), (19, 0), (22, 1), (23, 1), (26, 0),
                                  (70, 0), (72, .56), (75, 0), (121, 0)])
            if sign == 1:
                closed += ease(frame, [(1, 0), (89, 0), (93, 1), (97, 1), (101, 0), (121, 0)])
            lid.value = closed
            keyframe(lid, frame, 'value')
        if wide:
            push = .5 - .5 * cos(angle)
            camera.location = camera_start + Vector((.47 * sin(angle), .96 * push, .36 * push))
            look = center + Vector((.018 * sin(angle), 0, .08 * push + .039 * sin(2 * angle)))
            target(camera, look)
            camera.data.dof.focus_distance = (camera.location - look).length - .46
            keyframe(camera, frame, 'location', 'rotation_euler')
            keyframe(camera.data, frame, 'dof.focus_distance')


def render(name):
    if args.motion:
        animate()
        name = {'hero': 'hero-loop', 'product': 'reveal', 'cutout': 'pip-loop'}[args.shot]
        if args.wave:
            name = 'pip-wave'
        if args.vertical:
            # Keep the jump and phone in frame with room for titles.
            scene.render.resolution_x = round(args.size * 9 / 16)
            scene.render.resolution_y = args.size
            lens, shift = (105, .071) if args.shot == 'hero' else (83, .018)
            scene.camera.data.lens = lens
            scene.camera.data.shift_y = shift
            name += '-tall'
        relative = name + '-frames/pip-'
    else:
        relative = name + '.png'
    if args.save:
        scene.render.filepath = '//' + relative
        for screen in bpy.data.screens:
            for space in [a.spaces.active for a in screen.areas if a.type == 'VIEW_3D']:
                space.region_3d.view_perspective = 'CAMERA'
                space.overlay.show_overlays = False
                space.shading.color_type = 'MATERIAL'
        bpy.ops.wm.save_as_mainfile(filepath=str(args.out / (name + '.blend')), compress=True,
                                   relative_remap=False)
    scene.render.filepath = str(args.out / relative)
    if mcp:
        print('Blender MCP scene check', mcp.get_scene_info())
        if args.motion:
            mcp.execute_code('bpy.ops.render.render(animation=True)')
        else:
            mcp.execute_code('bpy.ops.render.render(write_still=True)')
    else:
        bpy.ops.render.render(animation=args.motion, write_still=not args.motion)


if args.shot != 'hills':
    build_pip(args.pose)
if args.shot == 'cutout':
    studio()
    camera((0, -8.5, .89), (0, 0, 0))
    render(args.pose)
elif args.shot == 'logo':
    logo()
    render('logo')
else:
    if args.pose == 'idle':
        tilt = {'portrait': 7, 'hero-right': -5, 'hero-close': -6}.get(args.shot, 4)
        turn = {'portrait': 24, 'hero-right': -14, 'hero-close': 9}.get(args.shot, 12)
        pose.rotation_euler = tuple(map(radians, (-3, tilt, turn)))
    landscape(args.shot)
    if args.shot in PRODUCT:
        phone(args.screen.resolve())
    landscape_camera(args.shot)
    name = args.shot if args.pose == 'idle' or args.shot == 'hills' else f'{args.shot}-{args.pose}'
    if args.plate:
        for part in pose.children_recursive:
            part.visible_camera = False
        name += '-plate'
    render(name)
