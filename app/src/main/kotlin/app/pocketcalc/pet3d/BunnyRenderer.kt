package app.pocketcalc.pet3d

import android.graphics.Bitmap
import android.opengl.GLES30.*
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Draws the 3D bunny with OpenGL ES 3, to look like the 2D art: soft warm shading (shadows tinted pink, not grey), a
 * rim of light round her edge, a little sheen, and the 2D art's brown ink outline (the back faces pushed out a couple
 * of pixels; teal round the scarf; none round her nose, pads and inner ears). Her face is a texture on the front of her
 * head, drawn from the 2D artwork. A soft shadow sits under her. Call everything on the GL thread.
 */
internal class BunnyRenderer(private val model: GlbModel) {
    private class Part(val vao: Int, val count: Int, val node: Int, val outline: FloatArray, val face: Boolean)

    private val rig = BunnyRig(model)
    private val parts = ArrayList<Part>()
    private var program = 0
    private var shadowProgram = 0
    private var shadowVao = 0
    private var faceTexture = 0
    private val viewProj = FloatArray(16)
    private val mvp = FloatArray(16)

    private var uModel = 0
    private var uViewProj = 0
    private var uOutline = 0
    private var uViewport = 0
    private var uLight = 0
    private var uOutlineColor = 0
    private var uFace = 0
    private var uUseFace = 0
    private var uShadowMvp = 0

    fun init() {
        program = link(VERTEX, FRAGMENT)
        uModel = glGetUniformLocation(program, "uModel")
        uViewProj = glGetUniformLocation(program, "uViewProj")
        uOutline = glGetUniformLocation(program, "uOutline")
        uViewport = glGetUniformLocation(program, "uViewport")
        uLight = glGetUniformLocation(program, "uLight")
        uOutlineColor = glGetUniformLocation(program, "uOutlineColor")
        uFace = glGetUniformLocation(program, "uFace")
        uUseFace = glGetUniformLocation(program, "uUseFace")
        shadowProgram = link(SHADOW_VERTEX, SHADOW_FRAGMENT)
        uShadowMvp = glGetUniformLocation(shadowProgram, "uMvp")

        for ((i, node) in model.nodes.withIndex()) {
            val mesh = node.mesh ?: continue
            parts += Part(upload(mesh), mesh.indices.size, i, if (node.name == "scarf") SCARF_INK else FUR_INK, node.name == "head")
        }
        shadowVao = shadowQuad()

        val ids = IntArray(1)
        glGenTextures(1, ids, 0)
        faceTexture = ids[0]
        glBindTexture(GL_TEXTURE_2D, faceTexture)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        // Transparent until the first face arrives.
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, 1, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, ByteBuffer.allocateDirect(4))
    }

    /** Her face, drawn from the 2D art (premultiplied, as Android bitmaps are). */
    fun face(bitmap: Bitmap) {
        glBindTexture(GL_TEXTURE_2D, faceTexture)
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, bitmap, 0)
    }

    /**
     * One frame, [width] × [height] px, transparent around her: her feet on ([groundX], [groundY]), [scale] px per
     * model unit (the 2D rig's height), outlines [ink] px wide.
     */
    fun draw(width: Int, height: Int, groundX: Float, groundY: Float, scale: Float, ink: Float, pose: Pose3D) {
        glViewport(0, 0, width, height)
        glClearColor(0f, 0f, 0f, 0f)
        glClearDepthf(1f)
        glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        if (scale <= 0f) return
        Camera.viewProjection(viewProj, width.toFloat(), height.toFloat(), groundX, groundY, scale)
        rig.pose(pose)

        // The shadow first, blended, writing no depth.
        glDisable(GL_DEPTH_TEST)
        glDisable(GL_CULL_FACE)
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        glUseProgram(shadowProgram)
        Mat4.multiply(mvp, viewProj, rig.shadow)
        glUniformMatrix4fv(uShadowMvp, 1, false, mvp, 0)
        glBindVertexArray(shadowVao)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glDisable(GL_BLEND)

        glEnable(GL_DEPTH_TEST)
        glDepthFunc(GL_LEQUAL)
        glEnable(GL_CULL_FACE)
        glUseProgram(program)
        glUniformMatrix4fv(uViewProj, 1, false, viewProj, 0)
        glUniform2f(uViewport, width.toFloat(), height.toFloat())
        glUniform3f(uLight, Camera.LIGHT[0], Camera.LIGHT[1], Camera.LIGHT[2])
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, faceTexture)
        glUniform1i(uFace, 0)
        // Outlines: the back faces, pushed out.
        glCullFace(GL_FRONT)
        glUniform1f(uOutline, ink)
        for (part in parts) {
            glUniformMatrix4fv(uModel, 1, false, rig.world[part.node], 0)
            glUniform3f(uOutlineColor, part.outline[0], part.outline[1], part.outline[2])
            glUniform1f(uUseFace, 0f)
            glBindVertexArray(part.vao)
            glDrawElements(GL_TRIANGLES, part.count, GL_UNSIGNED_INT, 0)
        }
        // Then her, shaded.
        glCullFace(GL_BACK)
        glUniform1f(uOutline, 0f)
        for (part in parts) {
            glUniformMatrix4fv(uModel, 1, false, rig.world[part.node], 0)
            glUniform1f(uUseFace, if (part.face) 1f else 0f)
            glBindVertexArray(part.vao)
            glDrawElements(GL_TRIANGLES, part.count, GL_UNSIGNED_INT, 0)
        }
        glBindVertexArray(0)
    }

    fun release() {
        for (part in parts) glDeleteVertexArrays(1, intArrayOf(part.vao), 0)
        glDeleteVertexArrays(1, intArrayOf(shadowVao), 0)
        glDeleteTextures(1, intArrayOf(faceTexture), 0)
        glDeleteProgram(program)
        glDeleteProgram(shadowProgram)
        parts.clear()
    }

    private fun upload(mesh: GlbMesh): Int {
        val n = mesh.vertexCount
        val data = ByteBuffer.allocateDirect(n * STRIDE).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (i in 0 until n) {
            data.put(mesh.positions, i * 3, 3)
            data.put(mesh.normals, i * 3, 3)
            data.put(mesh.colors, i * 4, 4)
            data.put(mesh.uvs, i * 2, 2)
        }
        data.position(0)
        val indices = ByteBuffer.allocateDirect(mesh.indices.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer().put(mesh.indices)
        indices.position(0)
        val ids = IntArray(3)
        glGenVertexArrays(1, ids, 0)
        glGenBuffers(2, ids, 1)
        glBindVertexArray(ids[0])
        glBindBuffer(GL_ARRAY_BUFFER, ids[1])
        glBufferData(GL_ARRAY_BUFFER, n * STRIDE, data, GL_STATIC_DRAW)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, ids[2])
        glBufferData(GL_ELEMENT_ARRAY_BUFFER, mesh.indices.size * 4, indices, GL_STATIC_DRAW)
        var offset = 0
        for ((location, size) in listOf(0 to 3, 1 to 3, 2 to 4, 3 to 2)) {
            glEnableVertexAttribArray(location)
            glVertexAttribPointer(location, size, GL_FLOAT, false, STRIDE, offset)
            offset += size * 4
        }
        glBindVertexArray(0)
        return ids[0]
    }

    private fun shadowQuad(): Int {
        // On the ground under her (model units), a little forward where her feet are.
        val quad = floatArrayOf(-0.28f, 0.03f + 0.09f, 0.28f, 0.03f + 0.09f, -0.28f, 0.03f - 0.09f, 0.28f, 0.03f - 0.09f)
        val data = ByteBuffer.allocateDirect(quad.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(quad)
        data.position(0)
        val ids = IntArray(2)
        glGenVertexArrays(1, ids, 0)
        glGenBuffers(1, ids, 1)
        glBindVertexArray(ids[0])
        glBindBuffer(GL_ARRAY_BUFFER, ids[1])
        glBufferData(GL_ARRAY_BUFFER, quad.size * 4, data, GL_STATIC_DRAW)
        glEnableVertexAttribArray(0)
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 8, 0)
        glBindVertexArray(0)
        return ids[0]
    }

    private fun link(vertex: String, fragment: String): Int {
        fun compile(type: Int, source: String): Int {
            val shader = glCreateShader(type)
            glShaderSource(shader, source)
            glCompileShader(shader)
            val ok = IntArray(1)
            glGetShaderiv(shader, GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "shader: " + glGetShaderInfoLog(shader) }
            return shader
        }
        val p = glCreateProgram()
        glAttachShader(p, compile(GL_VERTEX_SHADER, vertex))
        glAttachShader(p, compile(GL_FRAGMENT_SHADER, fragment))
        glLinkProgram(p)
        val ok = IntArray(1)
        glGetProgramiv(p, GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "program: " + glGetProgramInfoLog(p) }
        return p
    }

    private companion object {
        const val STRIDE = 12 * 4
        // The 2D art's outline colours: brown round the fur, deep teal round the scarf.
        val FUR_INK = floatArrayOf(0xB9 / 255f, 0x84 / 255f, 0x78 / 255f)
        val SCARF_INK = floatArrayOf(0x2F / 255f, 0x87 / 255f, 0x90 / 255f)

        const val VERTEX = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec4 aColor;
layout(location = 3) in vec2 aUv;
uniform mat4 uModel;
uniform mat4 uViewProj;
uniform float uOutline;
uniform vec2 uViewport;
out vec3 vNormal;
out vec3 vLocalNormal;
out vec4 vColor;
out vec2 vUv;
void main() {
    vec4 world = uModel * vec4(aPos, 1.0);
    vec3 n = normalize(mat3(uModel) * aNormal);
    vec4 clip = uViewProj * world;
    if (uOutline > 0.0) {
        // Push the back faces out along the normal as seen on screen, by a fixed number of pixels.
        vec4 tip = uViewProj * vec4(world.xyz + n * 0.01, 1.0);
        vec2 dir = tip.xy / tip.w - clip.xy / clip.w;
        float len = length(dir);
        if (len > 1e-6) clip.xy += dir / len * (uOutline * 2.0 / uViewport) * clip.w * aColor.a;
    }
    gl_Position = clip;
    vNormal = n;
    vLocalNormal = aNormal;
    vColor = aColor;
    vUv = aUv;
}
"""

        const val FRAGMENT = """#version 300 es
precision mediump float;
in vec3 vNormal;
in vec3 vLocalNormal;
in vec4 vColor;
in vec2 vUv;
uniform highp float uOutline;
uniform vec3 uOutlineColor;
uniform vec3 uLight;
uniform sampler2D uFace;
uniform float uUseFace;
out vec4 frag;
void main() {
    if (uOutline > 0.0) {
        if (vColor.a < 0.5) discard;
        frag = vec4(uOutlineColor, 1.0);
        return;
    }
    vec3 n = normalize(vNormal);
    vec3 base = vColor.rgb;
    if (uUseFace > 0.5) {
        // The face, projected straight onto the front of the head, fading out before the sides.
        vec4 face = texture(uFace, vUv);
        float front = smoothstep(0.05, 0.35, normalize(vLocalNormal).z);
        float inside = step(0.0, vUv.x) * step(vUv.x, 1.0) * step(0.0, vUv.y) * step(vUv.y, 1.0);
        float k = front * inside;
        base = base * (1.0 - face.a * k) + face.rgb * k;
    }
    // Soft, warm light: shadows lean pink like the 2D art's gradients, never grey.
    float ndl = dot(n, uLight);
    float lit = smoothstep(-0.45, 0.6, ndl);
    vec3 shade = mix(vec3(0.84, 0.68, 0.72), vec3(1.04, 1.02, 1.0), lit);
    vec3 col = base * shade;
    // Light from behind catching her edge, and a soft sheen.
    float rim = pow(1.0 - clamp(n.z, 0.0, 1.0), 3.0);
    col += vec3(1.0, 0.9, 0.95) * rim * 0.16;
    vec3 h = normalize(uLight + vec3(0.0, 0.0, 1.0));
    col += vec3(pow(max(dot(n, h), 0.0), 28.0) * 0.07);
    frag = vec4(min(col, vec3(1.0)), 1.0);
}
"""

        const val SHADOW_VERTEX = """#version 300 es
layout(location = 0) in vec2 aXz;
uniform mat4 uMvp;
out vec2 vAt;
void main() {
    vAt = vec2(aXz.x / 0.28, (aXz.y - 0.03) / 0.09);
    gl_Position = uMvp * vec4(aXz.x, 0.0, aXz.y, 1.0);
}
"""

        const val SHADOW_FRAGMENT = """#version 300 es
precision mediump float;
in vec2 vAt;
out vec4 frag;
void main() {
    float r = dot(vAt, vAt);
    float a = 0.5 * pow(clamp(1.0 - r, 0.0, 1.0), 1.5);
    frag = vec4(vec3(0.07, 0.04, 0.14) * a, a);
}
"""
    }
}
