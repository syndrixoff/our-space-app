"""Builds Mochi in 3D, from the 2D artwork's proportions, and exports her for the app.

    "D:/tools/blender-4.5.18-windows-x64/blender.exe" -b --factory-startup -P tools/bunny3d/make_bunny.py -- app/src/main/assets/pet/bunny3d.glb

Every part is placed by the 2D art's coordinates (app/src/main/assets/pet/bunny.svg: 800 x 900, ground at y = 835),
one art unit = 1/900 m, so seen from the front she lines up with the 2D bunny and the app's touch areas still fit.
Each moving part is its own object with its origin on its pivot (neck, ear roots, shoulders, tail, scarf knot),
parented the way the app moves them: body > head > ears, body > arms, tail, scarf. Colours are painted into the
vertices (soft gradients like the 2D art's) and darkened by ambient occlusion baked with Cycles, so she has soft
contact shadows wherever parts meet. The head carries UVs projecting the art's face area straight onto its front:
the app draws her face (eyes, brows, mouth, cheeks) from the 2D artwork into a texture there, so all her faces,
blinks and glances carry over.
"""
import math
import sys

import bmesh
import bpy
from mathutils import Matrix, Vector, noise

OUT = sys.argv[sys.argv.index("--") + 1] if "--" in sys.argv else "bunny3d.glb"

# The face texture covers this part of the art (x 150..650, y 300..620); the app draws it the same way.
FACE_X0, FACE_Y0, FACE_W, FACE_H = 150.0, 300.0, 500.0, 320.0


def art(x, y, depth=0.0):
    """A point of the 2D art, as Blender world coordinates (Z up, -Y towards the viewer)."""
    return Vector(((x - 400.0) / 900.0, -depth, (835.0 - y) / 900.0))


def hexcol(h):
    h = h.lstrip("#")
    return Vector(tuple(int(h[i:i + 2], 16) / 255.0 for i in (0, 2, 4)))


CREAM = hexcol("FFF6EE")
WHITE = hexcol("FFFFFF")
WARM = hexcol("F6D3C6")
PINK_INNER = hexcol("F7A0B2")
PINK_LIGHT = hexcol("FFC4CB")
PAD = hexcol("F9A3B2")
NOSE = hexcol("F2718C")
TEAL = hexcol("7FD6CE")
TEAL_DARK = hexcol("3FA5AC")


def clear():
    bpy.ops.wm.read_factory_settings(use_empty=True)


def mesh_object(name, bm):
    me = bpy.data.meshes.new(name)
    bm.to_mesh(me)
    bm.free()
    obj = bpy.data.objects.new(name, me)
    bpy.context.collection.objects.link(obj)
    for p in me.polygons:
        p.use_smooth = True
    return obj


def ellipsoid(radii, center, segments=26, rings=16, shape=None):
    """A UV sphere scaled to [radii] at [center]; [shape] may move each vertex (given its unit-sphere direction)."""
    bm = bmesh.new()
    bmesh.ops.create_uvsphere(bm, u_segments=segments, v_segments=rings, radius=1.0)
    for v in bm.verts:
        d = v.co.copy()
        p = Vector((d.x * radii[0], d.y * radii[1], d.z * radii[2]))
        if shape:
            p = shape(d, p)
        v.co = p + center
    return bm


def sweep(points, width, thickness, rings=28, around=20, side=None):
    """A flattened tube along a polyline in the XZ plane: [width](t) across, [thickness](t) deep, closed at both ends.
    [side] picks the axis the tube is flattened across (defaults to the in-plane normal)."""
    # Resample the centreline evenly with a Catmull-Rom curve, so the surface is smooth.
    def cr(p0, p1, p2, p3, t):
        t2, t3 = t * t, t * t * t
        return 0.5 * ((2 * p1) + (-p0 + p2) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t2 + (-p0 + 3 * p1 - 3 * p2 + p3) * t3)

    pts = [points[0]] + list(points) + [points[-1]]
    dense = []
    for i in range(1, len(pts) - 2):
        for k in range(12):
            dense.append(cr(pts[i - 1], pts[i], pts[i + 1], pts[i + 2], k / 12))
    dense.append(points[-1])
    lengths = [0.0]
    for a, b in zip(dense, dense[1:]):
        lengths.append(lengths[-1] + (b - a).length)
    total = lengths[-1]

    def at(s):
        for i in range(1, len(lengths)):
            if lengths[i] >= s:
                f = (s - lengths[i - 1]) / max(1e-9, lengths[i] - lengths[i - 1])
                return dense[i - 1].lerp(dense[i], f), (dense[i] - dense[i - 1]).normalized()
        return dense[-1], (dense[-1] - dense[-2]).normalized()

    bm = bmesh.new()
    ring_verts = []
    for r in range(rings + 1):
        t = r / rings
        c, tangent = at(t * total)
        n = side if side is not None else Vector((-tangent.z, 0.0, tangent.x))
        depth = Vector((0.0, 1.0, 0.0))
        # Rounded ends: the cross-section closes like a sphere's.
        end = math.sin(math.pi * t) ** 0.55
        w, d = width(t) * end, thickness(t) * end
        ring = []
        for a in range(around):
            phi = 2 * math.pi * a / around
            ring.append(bm.verts.new(c + n * (w * math.cos(phi)) + depth * (d * math.sin(phi))))
        ring_verts.append(ring)
    for r in range(rings):
        for a in range(around):
            b = (a + 1) % around
            bm.faces.new((ring_verts[r][a], ring_verts[r][b], ring_verts[r + 1][b], ring_verts[r + 1][a]))
    bmesh.ops.remove_doubles(bm, verts=bm.verts, dist=1e-6)
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    return bm


def paint(obj, colour, outline=True):
    """Paints [obj]'s vertices: [colour](world position, world normal) -> RGB. Alpha 0 marks parts the app draws
    without the brown outline (inside of the ears, paw pads, nose, muzzle), as in the 2D art."""
    me = obj.data
    attr = me.color_attributes.get("Col") or me.color_attributes.new("Col", "FLOAT_COLOR", "POINT")
    mw = obj.matrix_world
    nm = mw.to_3x3().inverted().transposed()
    for v in me.vertices:
        c = colour(mw @ v.co, (nm @ v.normal).normalized())
        attr.data[v.index].color = (c.x, c.y, c.z, 1.0 if outline else 0.0)


def join(objects, name):
    bpy.ops.object.select_all(action="DESELECT")
    for o in objects:
        o.select_set(True)
    bpy.context.view_layer.objects.active = objects[0]
    bpy.ops.object.join()
    obj = bpy.context.view_layer.objects.active
    obj.name = name
    obj.data.name = name
    return obj


def subdivide(obj, levels=1):
    mod = obj.modifiers.new("smooth", "SUBSURF")
    mod.levels = levels
    mod.render_levels = levels
    bpy.context.view_layer.objects.active = obj
    bpy.ops.object.select_all(action="DESELECT")
    obj.select_set(True)
    bpy.ops.object.modifier_apply(modifier=mod.name)


def set_origin(obj, point):
    """Moves [obj]'s origin to [point] (world) without moving its surface."""
    offset = point - obj.matrix_world.translation
    obj.data.transform(Matrix.Translation(-offset))
    obj.matrix_world = Matrix.Translation(obj.matrix_world.translation + offset)


def parent(child, to):
    world = child.matrix_world.copy()
    child.parent = to
    child.matrix_world = world


def fur(base=CREAM, front_white=0.0):
    """The 2D art's fur gradient: cream, whiter towards the viewer and up top, warmer round the edges and below."""
    def colour(p, n):
        facing = max(0.0, -n.y)
        c = base.lerp(WARM, max(0.0, 0.55 - facing) * 0.55)
        c = c.lerp(WHITE, front_white * facing ** 2)
        return c
    return colour


clear()
scene = bpy.context.scene

# --- Body (the root): an egg, with her feet, paw pads and the paler belly ---------------------------------------
body_center = art(400, 693)


def egg(d, p):
    # Narrower at the top, fuller at the bottom; flattened a touch behind.
    taper = 1.0 - 0.17 * max(0.0, d.z)
    return Vector((p.x * taper, p.y * taper * (0.92 if d.y > 0 else 1.0), p.z))


body = mesh_object("body", ellipsoid((0.152, 0.142, 0.15), body_center, shape=egg))
paint(body, fur(front_white=0.9))

feet = []
for side in (-1, 1):
    foot_center = art(400 + side * 94, 806, depth=0.075)
    foot = mesh_object("foot", ellipsoid((0.072, 0.088, 0.046), foot_center, shape=lambda d, p: Vector((p.x, p.y, p.z * (0.8 if d.z < 0 else 1.0)))))
    paint(foot, fur(front_white=0.4))
    feet.append(foot)
    # Paw pads on the front of each foot, where the 2D art shows them, sitting on its curved surface.
    pads = [(306, 812, 21, 15), (276, 792, 8, 8), (300, 783, 8.5, 8.5), (326, 787, 8, 8)]
    for (x, y, rx, ry) in pads:
        c = art(x if side < 0 else 800 - x, y + 2)
        dx = (c.x - foot_center.x) / 0.072
        dz = (c.z - foot_center.z) / 0.046
        c.y = foot_center.y - 0.088 * math.sqrt(max(0.0, 1.0 - dx * dx - dz * dz)) + 0.004
        pad = mesh_object("pad", ellipsoid((rx / 900, 0.011, ry / 900), c, segments=12, rings=8))
        paint(pad, lambda p, n: PAD, outline=False)
        feet.append(pad)

body = join([body] + feet, "body")
subdivide(body)
set_origin(body, Vector((0, 0, 0)))

# --- Head: a soft round head, cheek fluff, the tuft on top, a muzzle and a little nose ---------------------------
head_center = art(400, 403)


def head_shape(d, p):
    # A flatter bottom and a fuller lower face, like the 2D head.
    if d.z < 0:
        p = Vector((p.x * (1.0 + 0.06 * -d.z), p.y, p.z * 0.88))
    return p


head = mesh_object("head", ellipsoid((0.236, 0.205, 0.2), head_center, segments=32, rings=22, shape=head_shape))
paint(head, fur(front_white=0.55))
parts = [head]
# Cheek fluff: little pointed tufts at each side, as in the 2D outline.
for side in (-1, 1):
    for (y, size, tilt) in ((428, 0.04, 18), (466, 0.036, -12)):
        tip = art(400 + side * 245, y, depth=-0.01)
        base = art(400 + side * 200, y, depth=-0.0)
        bm = bmesh.new()
        bmesh.ops.create_cone(bm, cap_ends=True, segments=14, radius1=size * 0.55, radius2=0.0, depth=size * 1.5)
        direction = (tip - base).normalized()
        rot = direction.to_track_quat("Z", "Y").to_matrix().to_4x4()
        bm.transform(Matrix.Translation(base.lerp(tip, 0.45)) @ Matrix.Rotation(math.radians(tilt * side), 4, "Y") @ rot)
        tuft = mesh_object("tuft", bm)
        paint(tuft, fur())
        parts.append(tuft)
# The tuft on top of her head: three soft licks of fur.
for (x, lean, top) in ((376, -30, 196), (400, 6, 176), (424, 32, 194)):
    bm = sweep([art(x, 262, 0.0), art(x + lean * 0.3, 222, 0.0), art(x + lean, top, 0.0)],
               width=lambda t: 0.036 * (1 - t * 0.7), thickness=lambda t: 0.03 * (1 - t * 0.6), rings=14, around=12)
    lick = mesh_object("lick", bm)
    paint(lick, lambda p, n: WHITE)
    parts.append(lick)
# The paler muzzle, a gentle bulge under the eyes.
muzzle = mesh_object("muzzle", ellipsoid((0.1, 0.03, 0.058), art(400, 500, depth=0.162), segments=24, rings=14))
paint(muzzle, lambda p, n: WHITE, outline=False)
parts.append(muzzle)
nose = mesh_object("nose", ellipsoid((0.026, 0.014, 0.017), art(400, 472, depth=0.196), segments=18, rings=10))
paint(nose, lambda p, n: NOSE.lerp(WHITE, 0.35 * max(0.0, n.z)), outline=False)
parts.append(nose)
head = join(parts, "head")
subdivide(head)
# The face: UVs straight from the art, front on, for the app's face texture.
uv = head.data.uv_layers.new(name="face")
for loop in head.data.loops:
    co = head.matrix_world @ head.data.vertices[loop.vertex_index].co
    ax = co.x * 900.0 + 400.0
    ay = 835.0 - co.z * 900.0
    uv.data[loop.index].uv = ((ax - FACE_X0) / FACE_W, 1.0 - (ay - FACE_Y0) / FACE_H)
set_origin(head, art(400, 575))

# --- Ears: long and soft, pink inside; her right ear (our right) flops over at the tip ---------------------------
def ear(name, points, inner_points, flip=False):
    bm = sweep(points, width=lambda t: 0.058 * (0.75 + 0.35 * math.sin(math.pi * min(1.0, t * 1.15))),
               thickness=lambda t: 0.024, rings=26, around=16)
    outer = mesh_object(name, bm)
    paint(outer, lambda p, n: CREAM.lerp(WARM, 0.35 * max(0.0, -p.z + 0.65) * 3).lerp(WHITE, 0.3 * max(0.0, n.z)))
    bm = sweep(inner_points, width=lambda t: 0.036 * (0.7 + 0.3 * math.sin(math.pi * t)), thickness=lambda t: 0.008,
               rings=24, around=16)
    for v in bm.verts:
        v.co.y -= 0.019
    inner = mesh_object(name + "_inner", bm)
    paint(inner, lambda p, n: PINK_LIGHT.lerp(PINK_INNER, max(0.0, min(1.0, (0.86 - p.z) / 0.25))), outline=False)
    obj = join([outer, inner], name)
    subdivide(obj)
    return obj


ear_left = ear("ear_left", [art(318, 270), art(290, 170), art(250, 90), art(226, 52)],
               [art(312, 252), art(285, 170), art(250, 100)])
ear_right = ear("ear_right", [art(482, 270), art(492, 170), art(530, 86), art(590, 82, 0.02), art(648, 150, 0.045), art(664, 236, 0.06)],
                [art(488, 256), art(500, 180), art(522, 118)])
set_origin(ear_left, art(322, 262))
set_origin(ear_right, art(478, 262))
# Tilted back a little, so seen turned they lie along the head rather than sticking out flat.
for e in (ear_left, ear_right):
    e.rotation_euler.x = math.radians(-8)

# --- Arms: small round paws resting on her belly --------------------------------------------------------------------
arms = []
for side, name in ((-1, "arm_left"), (1, "arm_right")):
    x = 400 + side * 94
    paw = mesh_object(name, ellipsoid((0.047, 0.05, 0.056), art(x, 684, depth=0.122), segments=24, rings=16,
                                      shape=lambda d, p: Vector((p.x, p.y, p.z * (1.1 if d.z < 0 else 0.95)))))
    paint(paw, fur(front_white=0.5))
    subdivide(paw)
    set_origin(paw, art(400 + side * 100, 648, depth=0.08))
    arms.append(paw)

# --- Tail: a fluffy ball behind, to her left ----------------------------------------------------------------------
def fluff(d, p):
    bump = noise.noise(d * 3.2) * 0.22 + noise.noise(d * 7.0) * 0.08
    return p * (1.0 + bump)


tail = mesh_object("tail", ellipsoid((0.062, 0.06, 0.058), art(535, 745, depth=-0.11), segments=28, rings=18, shape=fluff))
paint(tail, fur())
subdivide(tail)
set_origin(tail, art(530, 762, depth=-0.06))

# --- Scarf: a teal band round her neck, dipping at the front, with a knot and a hanging end ------------------------
loop = []
for i in range(40):
    a = 2 * math.pi * i / 40
    front = max(0.0, math.cos(a))
    loop.append(Vector((0.126 * math.sin(a), -0.1 * math.cos(a), (835 - 594) / 900 - 0.036 * front ** 2)))
bm = bmesh.new()
around = 12
rings = []
for i, c in enumerate(loop):
    nxt = loop[(i + 1) % len(loop)]
    prv = loop[i - 1]
    tangent = (nxt - prv).normalized()
    out = Vector((c.x, c.y, 0)).normalized()
    up = tangent.cross(out).normalized()
    ring = []
    for k in range(around):
        phi = 2 * math.pi * k / around
        ring.append(bm.verts.new(c + out * (0.013 * math.cos(phi)) + up * (0.03 * math.sin(phi))))
    rings.append(ring)
for i in range(len(rings)):
    a, b = rings[i], rings[(i + 1) % len(rings)]
    for k in range(around):
        bm.faces.new((a[k], a[(k + 1) % around], b[(k + 1) % around], b[k]))
bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
band = mesh_object("scarf_band", bm)
knot = mesh_object("knot", ellipsoid((0.028, 0.02, 0.024), art(441, 634, depth=0.152), segments=20, rings=12))
end = mesh_object("scarf_end", sweep([art(448, 640, 0.15), art(470, 680, 0.155), art(474, 730, 0.15)],
                                     width=lambda t: 0.022 + 0.01 * t, thickness=lambda t: 0.009, rings=16, around=14))


def scarf_colour(p, n):
    return TEAL.lerp(TEAL_DARK, max(0.0, min(1.0, (0.27 - p.z) / 0.16)) * 0.7 + 0.25 * max(0.0, -n.z))


for part in (band, knot, end):
    paint(part, scarf_colour)
scarf = join([band, knot, end], "scarf")
subdivide(scarf)
set_origin(scarf, art(400, 600))

# --- Hierarchy -----------------------------------------------------------------------------------------------------
parent(head, body)
parent(ear_left, head)
parent(ear_right, head)
for a in arms:
    parent(a, body)
parent(tail, body)
parent(scarf, body)
everything = [body, head, ear_left, ear_right, tail, scarf] + arms

# A plain material each, so every exporter version writes the vertex colours.
mat = bpy.data.materials.new("fur")
mat.use_nodes = True
tree = mat.node_tree
bsdf = tree.nodes.get("Principled BSDF")
attr = tree.nodes.new("ShaderNodeVertexColor")
attr.layer_name = "Col"
tree.links.new(attr.outputs["Color"], bsdf.inputs["Base Color"])
for obj in everything:
    obj.data.materials.clear()
    obj.data.materials.append(mat)

# --- Ambient occlusion, baked into the colours ------------------------------------------------------------------
scene.render.engine = "CYCLES"
scene.cycles.device = "CPU"
scene.cycles.samples = 48
world = bpy.data.worlds.new("world")
scene.world = world
world.light_settings.distance = 0.12
for obj in everything:
    me = obj.data
    ao = me.color_attributes.new("AO", "FLOAT_COLOR", "POINT")
    me.color_attributes.active_color = ao
    bpy.ops.object.select_all(action="DESELECT")
    obj.select_set(True)
    bpy.context.view_layer.objects.active = obj
    try:
        bpy.ops.object.bake(type="AO", target="VERTEX_COLORS")
        col = me.color_attributes["Col"]
        for i in range(len(me.vertices)):
            a = ao.data[i].color[0]
            c = col.data[i].color
            k = 0.62 + 0.38 * a
            col.data[i].color = (c[0] * k, c[1] * k, c[2] * k, c[3])
        print("baked AO into", obj.name)
    except Exception as e:  # Without a bake she still works, just without the soft contact shadows.
        print("AO bake skipped for", obj.name, e)
    me.color_attributes.remove(me.color_attributes["AO"])
    me.color_attributes.active_color = me.color_attributes["Col"]
    me.color_attributes.render_color_index = me.color_attributes.active_color_index

for obj in everything:
    print(obj.name, "verts", len(obj.data.vertices), "tris", sum(len(p.vertices) - 2 for p in obj.data.polygons),
          "origin", tuple(round(c, 4) for c in obj.matrix_world.translation))

kwargs = dict(filepath=OUT, export_format="GLB", use_selection=False, export_yup=True, export_apply=True,
              export_normals=True, export_texcoords=True, export_materials="EXPORT", export_animations=False,
              export_cameras=False, export_lights=False)
try:
    bpy.ops.export_scene.gltf(export_vertex_color="ACTIVE", **kwargs)
except TypeError:
    bpy.ops.export_scene.gltf(export_colors=True, **kwargs)
print("wrote", OUT)
