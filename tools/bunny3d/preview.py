"""Renders the exported model from a few angles, to check it before it goes in the app.

    blender.exe -b --factory-startup -P tools/bunny3d/preview.py -- app/src/main/assets/pet/bunny3d.glb out_dir

Writes out_dir/angle_000.png, angle_035.png, ... (Cycles, a soft studio light, the plum night background).
"""
import math
import os
import sys

import bpy
from mathutils import Vector

args = sys.argv[sys.argv.index("--") + 1:]
src, out = args[0], args[1]
os.makedirs(out, exist_ok=True)

bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.import_scene.gltf(filepath=src)
scene = bpy.context.scene
scene.render.engine = "CYCLES"
scene.cycles.device = "CPU"
scene.cycles.samples = 24
scene.render.resolution_x = 420
scene.render.resolution_y = 480
scene.view_settings.view_transform = "Standard"

world = bpy.data.worlds.new("w")
scene.world = world
world.use_nodes = True
world.node_tree.nodes["Background"].inputs["Color"].default_value = (0.024, 0.011, 0.03, 1)
world.node_tree.nodes["Background"].inputs["Strength"].default_value = 1.0

# Make sure the vertex colours drive every material.
for mat in bpy.data.materials:
    tree = mat.node_tree
    bsdf = next((n for n in tree.nodes if n.type == "BSDF_PRINCIPLED"), None)
    if bsdf and not bsdf.inputs["Base Color"].is_linked:
        attr = tree.nodes.new("ShaderNodeVertexColor")
        tree.links.new(attr.outputs["Color"], bsdf.inputs["Base Color"])
    if bsdf:
        bsdf.inputs["Roughness"].default_value = 0.8

light = bpy.data.lights.new("key", "AREA")
light.energy = 60
light.size = 1.5
key = bpy.data.objects.new("key", light)
scene.collection.objects.link(key)
key.location = (-1.2, -1.6, 2.0)
key.rotation_euler = (math.radians(50), 0, math.radians(-35))
fill = bpy.data.lights.new("fill", "AREA")
fill.energy = 25
fill.size = 2
f = bpy.data.objects.new("fill", fill)
scene.collection.objects.link(f)
f.location = (1.5, -1.0, 0.6)
f.rotation_euler = (math.radians(80), 0, math.radians(55))

cam_data = bpy.data.cameras.new("cam")
cam_data.lens = 85
cam = bpy.data.objects.new("cam", cam_data)
scene.collection.objects.link(cam)
scene.camera = cam
target = Vector((0, 0, 0.45))
for angle in (0, 35, 90, 180):
    a = math.radians(angle)
    cam.location = target + Vector((math.sin(a) * 3.4, -math.cos(a) * 3.4, 0.35))
    direction = target - cam.location
    cam.rotation_euler = direction.to_track_quat("-Z", "Y").to_euler()
    scene.render.filepath = os.path.join(out, "angle_%03d.png" % angle)
    bpy.ops.render.render(write_still=True)
print("previews in", out)
