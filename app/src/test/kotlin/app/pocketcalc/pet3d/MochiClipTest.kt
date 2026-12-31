package app.pocketcalc.pet3d

import app.pocketcalc.pet.Anim
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random
import org.json.JSONObject
import org.junit.Test

class MochiClipTest {
    @Test fun bundledClipsCanInterruptAndReturnToIdle() {
        val bytes = ByteBuffer.wrap(File("src/main/assets/pet/mochi.glb").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        check(bytes.int == 0x46546c67 && bytes.int == 2 && bytes.int == bytes.capacity())
        val text = ByteArray(bytes.int)
        check(bytes.int == 0x4e4f534a)
        bytes.get(text)
        val gltf = JSONObject(text.decodeToString())
        val clips = gltf.getJSONArray("animations")
        val names = List(clips.length()) { clips.getJSONObject(it).getString("name") }
        val lengths = FloatArray(names.size) { i ->
            val samplers = clips.getJSONObject(i).getJSONArray("samplers")
            (0 until samplers.length()).maxOf { j ->
                val index = samplers.getJSONObject(j).getInt("input")
                gltf.getJSONArray("accessors").getJSONObject(index).getJSONArray("max").getDouble(0)
            }.toFloat().also { check(it.isFinite() && it > 0) }
        }
        val native = mapOf(Anim.DANCE to "Dance", Anim.SLEEP to "Sleep", Anim.WAVE to "Wave",
            Anim.JUMP to "Jump", Anim.EAT to "Eat")
        check(names.toSet() == native.values.toSet() + "Idle")
        var cases = 0
        for (fps in listOf(15, 30, 60, 120)) for (first in native.keys) for (second in Anim.entries) {
            val actor = MochiActor(Random(cases++))
            actor.bindClips(names, lengths, 1f)
            check(actor.play(first) > 0f && actor.playing == native[first])
            actor.advance(1f / fps)
            val duration = actor.play(second)
            if (second !in native) {
                check(duration == 0f)
                actor.stopClip()
            } else check(duration > 0f)
            check(actor.playing == native[second])
            repeat(((duration + 1f) * fps).toInt()) {
                actor.advance(1f / fps)
                check(actor.clipTime.isFinite() && actor.fade in 0f..1f)
            }
            check(actor.playing == null && actor.fade == 1f && names[actor.clip] == "Idle")
        }
        println("3D transitions: $cases")
    }
}
