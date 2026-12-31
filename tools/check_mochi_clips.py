"""Inspect real glTF keyframes before testing playback. Uses only the standard library."""
from pathlib import Path
import json
import math
import struct


def check_clips(path):
    blob = path.read_bytes()
    magic, version, size, length, kind = struct.unpack_from("<4sIII4s", blob)
    assert (magic, version, size, kind) == (b"glTF", 2, len(blob), b"JSON")
    info = json.loads(blob[20:20 + length])
    size, kind = struct.unpack_from("<I4s", blob, 20 + length)
    data = memoryview(blob)[28 + length:]
    assert kind == b"BIN\0" and len(data) == size

    def values(index):
        acc = info["accessors"][index]
        assert acc["componentType"] == 5126 and "sparse" not in acc
        view = info["bufferViews"][acc["bufferView"]]
        width = {"SCALAR": 1, "VEC3": 3, "VEC4": 4}[acc["type"]]
        stride = view.get("byteStride", width * 4)
        offset = acc.get("byteOffset", 0)
        assert offset + (acc["count"] - 1) * stride + 4 * width <= view["byteLength"]
        start = view.get("byteOffset", 0) + offset
        return [struct.unpack_from(f"<{width}f", data, start + i * stride) for i in range(acc["count"])]

    for clip in info["animations"]:
        duration = keys = moving = 0
        for channel in clip["channels"]:
            sampler = clip["samplers"][channel["sampler"]]
            times = [t for t, in values(sampler["input"])]
            assert times[0] >= 0 and all(math.isfinite(t) for t in times)
            assert all(a < b for a, b in zip(times, times[1:]))
            assert math.isclose(times[-1], info["accessors"][sampler["input"]]["max"][0], abs_tol=1e-5)
            assert sampler.get("interpolation", "LINEAR") in ("LINEAR", "STEP")
            points = values(sampler["output"])
            assert all(math.isfinite(x) for point in points for x in point)
            target = channel["target"]
            node = info["nodes"][target["node"]]
            count = 1
            if target["path"] == "weights":
                count = len(info["meshes"][node["mesh"]]["primitives"][0]["targets"])
            elif target["path"] == "rotation":
                assert all(abs(math.hypot(*q) - 1) < 0.001 for q in points)
            elif target["path"] == "scale":
                assert all(min(p) > 0 for p in points)
            assert len(points) == count * len(times)
            moving += any(points[i:i + count] != points[:count] for i in range(count, len(points), count))
            duration = max(duration, times[-1])
            keys += len(times)
        assert moving > 0 and duration > 0
        print(f"{clip['name']}: {duration:.3f}s, {keys} channel keys, {moving} varying channels")


if __name__ == "__main__":
    check_clips(Path(__file__).resolve().parents[1] / "app/src/main/assets/pet/mochi.glb")
