package app.pocketcalc.pet3d

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONArray
import org.json.JSONObject

/** One mesh's triangles: per vertex a position, normal, colour (RGBA) and texture coordinate, and the indices. */
class GlbMesh(val positions: FloatArray, val normals: FloatArray, val colors: FloatArray, val uvs: FloatArray, val indices: IntArray) {
    val vertexCount: Int get() = positions.size / 3
}

/**
 * A node of the model: its name, its children, its resting place relative to its parent (translation, rotation as a
 * quaternion x y z w, scale), and its mesh if it has one. Its origin is the pivot the app moves it about.
 */
class GlbNode(
    val name: String,
    val children: IntArray,
    val translation: FloatArray,
    val rotation: FloatArray,
    val scale: FloatArray,
    val mesh: GlbMesh?,
)

class GlbModel(val nodes: List<GlbNode>, val roots: IntArray) {
    fun index(name: String): Int = nodes.indexOfFirst { it.name == name }
}

/**
 * Reads a binary glTF 2.0 file (.glb), just as far as Mochi needs: the node tree with resting transforms, and for each
 * mesh one triangle list with POSITION, NORMAL, COLOR_0 and TEXCOORD_0. Missing colours read as white, missing
 * texture coordinates as 0.
 */
object Glb {
    private const val MAGIC = 0x46546C67 // "glTF"
    private const val JSON = 0x4E4F534A
    private const val BIN = 0x004E4942

    fun parse(bytes: ByteArray): GlbModel {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(buf.int == MAGIC) { "not a glb" }
        require(buf.int == 2) { "only glTF 2" }
        val length = buf.int
        require(length <= bytes.size) { "truncated" }
        var json: JSONObject? = null
        var bin: ByteBuffer? = null
        while (buf.position() + 8 <= length) {
            val chunkLength = buf.int
            val type = buf.int
            val start = buf.position()
            require(start + chunkLength <= length) { "chunk overruns the file" }
            when (type) {
                JSON -> json = JSONObject(String(bytes, start, chunkLength, Charsets.UTF_8))
                BIN -> bin = ByteBuffer.wrap(bytes, start, chunkLength).slice().order(ByteOrder.LITTLE_ENDIAN)
            }
            buf.position(start + chunkLength)
        }
        val gltf = requireNotNull(json) { "no JSON chunk" }
        val data = requireNotNull(bin) { "no BIN chunk" }
        val accessors = gltf.getJSONArray("accessors")
        val views = gltf.getJSONArray("bufferViews")
        val meshes = gltf.optJSONArray("meshes") ?: JSONArray()
        val meshCache = HashMap<Int, GlbMesh>()

        fun read(accessorIndex: Int): FloatArray {
            val a = accessors.getJSONObject(accessorIndex)
            val view = views.getJSONObject(a.getInt("bufferView"))
            val components = when (a.getString("type")) {
                "SCALAR" -> 1
                "VEC2" -> 2
                "VEC3" -> 3
                "VEC4" -> 4
                else -> error("unsupported accessor type ${a.getString("type")}")
            }
            val type = a.getInt("componentType")
            val size = when (type) {
                5126, 5125 -> 4
                5123, 5122 -> 2
                5121, 5120 -> 1
                else -> error("unsupported component type $type")
            }
            val count = a.getInt("count")
            val stride = view.optInt("byteStride", 0).takeIf { it > 0 } ?: (size * components)
            val base = view.optInt("byteOffset", 0) + a.optInt("byteOffset", 0)
            val normalized = a.optBoolean("normalized", false)
            require(base + stride * (count - 1) + size * components <= data.limit()) { "accessor overruns the buffer" }
            val out = FloatArray(count * components)
            for (i in 0 until count) {
                for (c in 0 until components) {
                    val at = base + i * stride + c * size
                    out[i * components + c] = when (type) {
                        5126 -> data.getFloat(at)
                        5125 -> (data.getInt(at).toLong() and 0xFFFFFFFFL).toFloat()
                        5123 -> (data.getShort(at).toInt() and 0xFFFF).let { if (normalized) it / 65535f else it.toFloat() }
                        5122 -> data.getShort(at).toFloat().let { if (normalized) maxOf(it / 32767f, -1f) else it }
                        5121 -> (data.get(at).toInt() and 0xFF).let { if (normalized) it / 255f else it.toFloat() }
                        else -> data.get(at).toFloat().let { if (normalized) maxOf(it / 127f, -1f) else it }
                    }
                }
            }
            return out
        }

        fun indices(accessorIndex: Int): IntArray {
            val a = accessors.getJSONObject(accessorIndex)
            val view = views.getJSONObject(a.getInt("bufferView"))
            val count = a.getInt("count")
            val base = view.optInt("byteOffset", 0) + a.optInt("byteOffset", 0)
            return IntArray(count) { i ->
                when (a.getInt("componentType")) {
                    5125 -> data.getInt(base + i * 4)
                    5123 -> data.getShort(base + i * 2).toInt() and 0xFFFF
                    5121 -> data.get(base + i).toInt() and 0xFF
                    else -> error("bad index type")
                }
            }
        }

        fun mesh(index: Int): GlbMesh = meshCache.getOrPut(index) {
            // Every primitive of the mesh, merged into one list (Mochi's parts have one each).
            val primitives = meshes.getJSONObject(index).getJSONArray("primitives")
            val positions = ArrayList<FloatArray>()
            val normals = ArrayList<FloatArray>()
            val colors = ArrayList<FloatArray>()
            val uvs = ArrayList<FloatArray>()
            val faces = ArrayList<IntArray>()
            var offset = 0
            for (p in 0 until primitives.length()) {
                val prim = primitives.getJSONObject(p)
                require(prim.optInt("mode", 4) == 4) { "only triangles" }
                val attrs = prim.getJSONObject("attributes")
                val pos = read(attrs.getInt("POSITION"))
                val n = pos.size / 3
                positions += pos
                normals += if (attrs.has("NORMAL")) read(attrs.getInt("NORMAL")) else FloatArray(n * 3)
                colors += if (attrs.has("COLOR_0")) {
                    val c = read(attrs.getInt("COLOR_0"))
                    if (c.size == n * 4) c else FloatArray(n * 4) { i -> if (i % 4 == 3) 1f else c[(i / 4) * 3 + i % 4] }
                } else {
                    FloatArray(n * 4) { 1f }
                }
                uvs += if (attrs.has("TEXCOORD_0")) read(attrs.getInt("TEXCOORD_0")) else FloatArray(n * 2)
                val idx = if (prim.has("indices")) indices(prim.getInt("indices")) else IntArray(n) { it }
                faces += IntArray(idx.size) { idx[it] + offset }
                offset += n
            }
            GlbMesh(concat(positions), concat(normals), concat(colors), concat(uvs), faces.flatMap { it.asList() }.toIntArray())
        }

        val nodesJson = gltf.getJSONArray("nodes")
        val nodes = List(nodesJson.length()) { i ->
            val n = nodesJson.getJSONObject(i)
            GlbNode(
                name = n.optString("name", "node$i"),
                children = n.optJSONArray("children")?.let { c -> IntArray(c.length()) { c.getInt(it) } } ?: IntArray(0),
                translation = floats(n.optJSONArray("translation"), floatArrayOf(0f, 0f, 0f)),
                rotation = floats(n.optJSONArray("rotation"), floatArrayOf(0f, 0f, 0f, 1f)),
                scale = floats(n.optJSONArray("scale"), floatArrayOf(1f, 1f, 1f)),
                mesh = if (n.has("mesh")) mesh(n.getInt("mesh")) else null,
            )
        }
        val scene = gltf.optJSONArray("scenes")?.optJSONObject(gltf.optInt("scene", 0))
        val roots = scene?.optJSONArray("nodes")?.let { r -> IntArray(r.length()) { r.getInt(it) } }
            ?: (nodes.indices.toSet() - nodes.flatMap { it.children.asList() }.toSet()).toIntArray()
        return GlbModel(nodes, roots)
    }

    private fun floats(array: JSONArray?, fallback: FloatArray): FloatArray =
        if (array == null) fallback else FloatArray(array.length()) { array.getDouble(it).toFloat() }

    private fun concat(parts: List<FloatArray>): FloatArray {
        val out = FloatArray(parts.sumOf { it.size })
        var at = 0
        for (p in parts) {
            p.copyInto(out, at)
            at += p.size
        }
        return out
    }
}
