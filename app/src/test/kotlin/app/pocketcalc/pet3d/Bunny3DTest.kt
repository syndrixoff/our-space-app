package app.pocketcalc.pet3d

import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Bunny3DTest {
    private val model by lazy { Glb.parse(File("src/main/assets/pet/bunny3d.glb").readBytes()) }

    @Test
    fun theModelHasEveryMovingPartInItsPlace() {
        for (name in listOf("body", "head", "ear_left", "ear_right", "arm_left", "arm_right", "tail", "scarf")) {
            assertTrue(name, model.index(name) >= 0)
        }
        fun childrenOf(name: String) = model.nodes[model.index(name)].children.map { model.nodes[it].name }.toSet()
        assertEquals(setOf("body"), model.roots.map { model.nodes[it].name }.toSet())
        assertTrue(childrenOf("body").containsAll(listOf("head", "arm_left", "arm_right", "tail", "scarf")))
        assertEquals(setOf("ear_left", "ear_right"), childrenOf("head"))
        // Pivots where the 2D rig turns each part: the neck at art y 575, ear roots at (322, 262) and (478, 262).
        val head = model.nodes[model.index("head")]
        assertEquals((835f - 575f) / 900f, head.translation[1], 0.002f)
        val ear = model.nodes[model.index("ear_left")]
        assertEquals((322f - 400f) / 900f, ear.translation[0], 0.002f)
        assertEquals((262f - 575f) / -900f, ear.translation[1], 0.002f)
    }

    @Test
    fun everyMeshIsWholeAndColoured() {
        for (node in model.nodes) {
            val mesh = node.mesh ?: continue
            val n = mesh.vertexCount
            assertTrue(node.name, n > 100)
            assertEquals(n * 3, mesh.normals.size)
            assertEquals(n * 4, mesh.colors.size)
            assertEquals(n * 2, mesh.uvs.size)
            assertEquals(0, mesh.indices.size % 3)
            assertTrue(node.name, mesh.indices.all { it in 0 until n })
            assertTrue(node.name, mesh.colors.all { it in 0f..1f })
            for (i in 0 until n) {
                val l = mesh.normals[i * 3] * mesh.normals[i * 3] + mesh.normals[i * 3 + 1] * mesh.normals[i * 3 + 1] + mesh.normals[i * 3 + 2] * mesh.normals[i * 3 + 2]
                assertEquals("unit normals", 1f, l, 0.02f)
            }
        }
    }

    @Test
    fun theFaceMapsOntoTheFrontOfTheHead() {
        val head = model.nodes[model.index("head")]
        val mesh = head.mesh!!
        // A vertex at the middle of her face, facing us, lies under the art's nose (400, 472) in the face texture.
        var best = -1
        var bestX = 1f
        for (i in 0 until mesh.vertexCount) {
            if (mesh.normals[i * 3 + 2] < 0.9f) continue
            val y = mesh.positions[i * 3 + 1] + head.translation[1]
            if (abs(y - (835f - 472f) / 900f) > 0.01f) continue
            val x = abs(mesh.positions[i * 3])
            if (x < bestX) {
                bestX = x
                best = i
            }
        }
        assertTrue(best >= 0)
        assertEquals((400f - 150f) / 500f, mesh.uvs[best * 2], 0.02f)
        assertEquals((472f - 300f) / 320f, mesh.uvs[best * 2 + 1], 0.03f)
    }

    @Test
    fun atHerDepthTheCameraPutsHerWhereThe2DArtWas() {
        val vp = FloatArray(16)
        Camera.viewProjection(vp, 1080f, 2400f, groundX = 540f, groundY = 1500f, scale = 800f)
        fun screen(x: Float, y: Float, z: Float): Pair<Float, Float> {
            val c = Mat4.apply(vp, x, y, z)
            return (c[0] / c[3] + 1f) / 2f * 1080f to (1f - c[1] / c[3]) / 2f * 2400f
        }
        val (gx, gy) = screen(0f, 0f, 0f)
        assertEquals(540f, gx, 0.5f)
        assertEquals(1500f, gy, 0.5f)
        val (hx, hy) = screen(0.1f, 0.5f, 0f)
        assertEquals(540f + 80f, hx, 0.5f)
        assertEquals(1500f - 400f, hy, 0.5f)
        // Nearer comes out bigger.
        val (fx, _) = screen(0.1f, 0f, 0.2f)
        assertTrue(fx > 540f + 80f)
    }

    @Test
    fun atRestThePartsSitOnTheirPivotsAndSheTurnsRoundWhenSheSpins() {
        val rig = BunnyRig(model)
        val pose = Pose3D()
        rig.pose(pose)
        val head = rig.world[model.index("head")]
        assertEquals(0f, head[12], 0.01f)
        assertEquals((835f - 575f) / 900f, head[13], 0.01f)
        // The direction her face points (the head's +Z), as seen in the world: towards us at rest...
        assertTrue(head[10] > 0.95f)
        // ...and away from us half a turn round.
        pose.spin = 0.5f
        rig.pose(pose)
        assertTrue(rig.world[model.index("head")][10] < -0.95f)
        // A jump lifts everything, the shadow stays down.
        pose.spin = 0f
        pose.lift = 90f
        rig.pose(pose)
        assertEquals((835f - 575f + 90f) / 900f, rig.world[model.index("head")][13], 0.01f)
        assertEquals(0f, rig.shadow[13], 1e-4f)
    }

    @Test
    fun anEarTurnsAboutItsRoot() {
        val rig = BunnyRig(model)
        val pose = Pose3D()
        rig.pose(pose)
        val ear = model.index("ear_left")
        val root = rig.world[ear].copyOf()
        pose.earLeft = 30f
        rig.pose(pose)
        val turned = rig.world[ear]
        assertEquals("the root stays put", root[12], turned[12], 1e-4f)
        assertEquals(root[13], turned[13], 1e-4f)
        // The 2D rig turns the left ear out to our left: its tip (up the ear) moves left.
        val tipBefore = Mat4.apply(root, 0f, 0.2f, 0f)[0]
        val tipAfter = Mat4.apply(turned, 0f, 0.2f, 0f)[0]
        assertTrue(tipAfter < tipBefore)
    }
}
