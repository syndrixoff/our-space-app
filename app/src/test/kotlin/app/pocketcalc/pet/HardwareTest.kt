package app.pocketcalc.pet

import app.pocketcalc.mind.Sense
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwareTest {
    private fun ways(which: Pinned, npu: String?, vararg here: String) = Hardware.ways(which, npu) { it.file in here }.map { it.file.file to it.on }
    private val plain = Lfm.OMNI.file
    private val gpu = "LFM3-Omni-2B_int8_gpu.litertlm"
    private val tensor = "LFM3-Omni-2B_Google_Tensor_G6.litertlm"

    @Test
    fun `the NPU comes first, then the GPU, then the processor`() {
        assertEquals(listOf(tensor to On.NPU, gpu to On.GPU, plain to On.GPU, plain to On.CPU), ways(Lfm.OMNI, "Tensor_G6", plain, gpu, tensor))
    }

    @Test
    fun `another chip's file, or one without its library, is never tried`() {
        assertEquals(listOf(plain to On.GPU, plain to On.CPU), ways(Lfm.OMNI, "Tensor_G5", plain, tensor))
        assertEquals(emptyList<Any>(), ways(Lfm.OMNI, null, tensor))
    }

    @Test
    fun `the GPU file alone is enough`() = assertEquals(listOf(gpu to On.GPU), ways(Lfm.OMNI, null, gpu))

    @Test
    fun `only Tensor and MediaTek NPUs count, and only with their library`() {
        assertTrue(Hardware.hasNpu("Tensor_G6", setOf("libLiteRtDispatch_GoogleTensor.so")))
        assertTrue(Hardware.hasNpu("MT6991", setOf("libLiteRtDispatch_MediaTek.so")))
        assertFalse(Hardware.hasNpu("Tensor_G6", setOf("libLiteRtDispatch_MediaTek.so")))
        assertFalse(Hardware.hasNpu("SM8750", setOf("libLiteRtDispatch_GoogleTensor.so", "libLiteRtDispatch_MediaTek.so")))
    }

    @Test
    fun `every file is named for its chip and pinned whole`() {
        for (made in Lfm.entries.flatMap { it.made } + Sense.entries.flatMap { it.made }) {
            assertTrue(made.file, made.chip == null || made.file.endsWith("_${made.chip}.litertlm"))
            assertTrue(made.file, Regex("[0-9a-f]{64}").matches(made.sha256) && made.size > 100_000_000)
        }
    }
}
