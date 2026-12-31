package app.pocketcalc.pet

import android.content.Context
import android.os.Build
import java.io.File

/** A model's file made for one kind of hardware: a phone chip's NPU, or any GPU when [chip] is null. */
class Made(override val file: String, override val sha256: String, override val size: Long, val chip: String?) : Pinned

/** Where a model runs, best first. */
enum class On { NPU, GPU, CPU }

/** One way to load a model: which file, and where it runs. */
data class Way(val file: Pinned, val on: On)

/**
 * Picks how to run a model here: the NPU first (Google Tensor and MediaTek), then the GPU, then the processor. An NPU needs a
 * file made for exactly this chip, and the library for it, which is only in the app if it was built with -Pnpu
 * (app/build.gradle.kts). Never tried on a phone with such a chip yet.
 */
object Hardware {
    /** This phone's chip as the model files name it, like MT6991 or Tensor_G6; null before Android 12, which doesn't say. */
    private val chip: String? get() = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL.trim().replace(' ', '_') else null

    fun libraries(context: Context): String = context.applicationInfo.nativeLibraryDir

    /** The ways that can work here with the files on this phone, best first. */
    fun ways(context: Context, which: Pinned): List<Way> {
        val names = File(libraries(context)).list().orEmpty().toSet()
        return ways(which, chip?.takeIf { hasNpu(it, names) }) { LfmFile.has(context, it) }.filter { it.on != On.NPU || !note(context, it.file).exists() }
    }

    /** [npu] is this phone's chip, if the app can use its NPU. */
    internal fun ways(which: Pinned, npu: String?, has: (Pinned) -> Boolean): List<Way> = buildList {
        if (npu != null) which.made.filter { it.chip == npu && has(it) }.forEach { add(Way(it, On.NPU)) }
        which.made.filter { it.chip == null && has(it) }.forEach { add(Way(it, On.GPU)) }
        if (has(which)) listOf(On.GPU, On.CPU).forEach { add(Way(which, it)) }
    }

    /** The library for [chip]'s NPU is among the app's own ([names]). */
    internal fun hasNpu(chip: String, names: Set<String>): Boolean = when {
        chip.startsWith("Tensor") -> "libLiteRtDispatch_GoogleTensor.so" in names
        chip.startsWith("MT") -> "libLiteRtDispatch_MediaTek.so" in names
        else -> false
    }

    /**
     * Runs [start], which loads a model [way]. An NPU library that isn't right for a phone can take the whole app down, so a
     * note is left while one starts: if it is still there the next time, that file is never tried again.
     */
    fun <T> starting(context: Context, way: Way, start: () -> T): T {
        if (way.on != On.NPU) return start()
        val note = note(context, way.file)
        note.writeText("starting")
        return start().also { note.delete() }
    }

    private fun note(context: Context, file: Pinned) = File(PetModelFile.dir(context), file.file + ".npu")
}
