package app.pocketcalc.pet3d

import android.view.Surface
import com.google.android.filament.Camera
import com.google.android.filament.ColorGrading
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.Renderer
import com.google.android.filament.SwapChain
import com.google.android.filament.ToneMapper
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.gltfio.Animator
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.Gltfio
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Mochi in 3D (assets/pet/mochi.glb, made in Blender), drawn by Filament; gltfio plays her clips.
 * Main thread only: create it, draw and destroy it there. Transparent round her, so whatever is behind shows through.
 */
internal class MochiStage(glb: ByteBuffer) {
    val engine: Engine = Engine.Builder().backend(Engine.Backend.OPENGL).build()
    val renderer: Renderer = engine.createRenderer()
    private val scene = engine.createScene()
    private val view = engine.createView()
    private val entities = EntityManager.get()
    private val cameraEntity = entities.create()
    private val camera = engine.createCamera(cameraEntity)
    private val materials = UbershaderProvider(engine)
    private val loader = AssetLoader(engine, materials, entities)
    private val resources = ResourceLoader(engine)
    private val sun = entities.create()
    private val light: IndirectLight
    private val grading: ColorGrading
    private val asset: FilamentAsset = loader.createAsset(glb) ?: throw IllegalStateException("mochi.glb didn't load")
    // gltfio makes it only once her resources have loaded, and only before the file's bytes are let go.
    private var animator: Animator? = null
    private val history = Array(4) { Renderer.FrameInfo() }
    private var swapChain: SwapChain? = null
    private var width = 0
    private var height = 0

    // The file's bytes, kept until her textures are decoded from them.
    @Suppress("unused")
    private var source: ByteBuffer? = glb

    /** True once her textures are decoded and she's in the scene. Until then frames draw nothing. */
    var loaded = false
        private set

    init {
        view.scene = scene
        view.camera = camera
        view.blendMode = View.BlendMode.TRANSLUCENT
        view.antiAliasing = View.AntiAliasing.NONE
        view.multiSampleAntiAliasingOptions = View.MultiSampleAntiAliasingOptions().apply {
            enabled = true
            sampleCount = 4
        }
        view.setShadowingEnabled(false)
        renderer.clearOptions = Renderer.ClearOptions().apply {
            clear = true
            clearColor = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
        }

        // Light in display units (exposure 1): a soft sky brighter from above, and a key light from the front left.
        camera.setExposure(1f)
        light = IndirectLight.Builder()
            .irradiance(2, floatArrayOf(1.00f, 0.97f, 0.96f, 0.22f, 0.21f, 0.20f, 0.05f, 0.05f, 0.05f, 0f, 0f, 0f))
            .intensity(0.85f)
            .build(engine)
        scene.indirectLight = light
        val d = floatArrayOf(0.35f, -0.6f, -0.72f)
        val n = sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2])
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(1f, 0.97f, 0.93f)
            .intensity(2.2f)
            .direction(d[0] / n, d[1] / n, d[2] / n)
            .castShadows(false)
            .build(engine, sun)
        scene.addEntity(sun)
        // Blender's own look (AgX), so her colours match what was made there.
        grading = ColorGrading.Builder().toneMapper(ToneMapper.Agx()).build(engine)
        view.colorGrading = grading

        resources.asyncBeginLoad(asset)
    }

    val clipCount: Int get() = animator?.animationCount ?: 0
    fun clipName(i: Int): String = animator?.getAnimationName(i) ?: ""
    fun clipSeconds(i: Int): Float = animator?.getAnimationDuration(i) ?: 0f
    fun clip(name: String): Int = (0 until clipCount).firstOrNull { clipName(it) == name } ?: -1

    fun attach(surface: Surface, flags: Long) {
        detach()
        swapChain = engine.createSwapChain(surface, flags)
    }

    fun detach() {
        swapChain?.let { engine.destroySwapChain(it) }
        swapChain = null
        engine.flushAndWait()
    }

    fun resize(w: Int, h: Int) {
        width = w
        height = h
        view.viewport = Viewport(0, 0, w, h)
        frame()
    }

    /** Fits her (bind pose) to 90% of the view, feet near the bottom edge, seen from the front. */
    private fun frame() {
        if (width <= 0 || height <= 0) return
        val aspect = width.toDouble() / height
        val box = asset.boundingBox
        val c = box.center
        val e = box.halfExtent
        val fov = 28.0
        val t = tan(Math.toRadians(fov / 2))
        val reach = max(e[1] / 0.9, e[0] / 0.9 / aspect)
        val distance = reach / t + e[2]
        camera.setProjection(fov, aspect, 0.05, distance + e[2] * 4 + 10, Camera.Fov.VERTICAL)
        camera.lookAt(c[0].toDouble(), c[1].toDouble(), c[2] + distance, c[0].toDouble(), c[1].toDouble(), c[2].toDouble(), 0.0, 1.0, 0.0)
    }

    /** Poses her from [clip] at [seconds] (looping). Does nothing until she has loaded. */
    fun pose(clip: Int, seconds: Float) {
        val animator = animator ?: return
        if (clip !in 0 until animator.animationCount) return
        val length = animator.getAnimationDuration(clip)
        animator.applyAnimation(clip, if (length > 0f) seconds % length else 0f)
        animator.updateBoneMatrices()
    }

    /** Carries on decoding her textures (on Filament's worker threads). True on the frame she has just loaded. */
    fun load(): Boolean {
        if (loaded) return false
        resources.asyncUpdateLoad()
        if (resources.asyncGetLoadProgress() < 1f) return false
        animator = asset.instance.animator
        scene.addEntities(asset.entities)
        asset.releaseSourceData()
        source = null
        loaded = true
        return true
    }

    /** One frame. False if there was nothing to draw it on, or Filament skipped it because the GPU is behind. */
    fun draw(frameTimeNanos: Long): Boolean {
        val chain = swapChain ?: return false
        if (!renderer.beginFrame(chain, frameTimeNanos)) return false
        renderer.render(view)
        renderer.endFrame()
        return true
    }

    /** GPU time of the newest frame Filament has a figure for, ms; -1 if this phone doesn't report it. */
    fun gpuMs(): Float {
        val count = renderer.getFrameInfoHistory(history)
        for (i in 0 until count) {
            val ns = history[i].denoisedGpuFrameDuration
            if (ns > 0) return ns / 1_000_000f
        }
        return -1f
    }

    fun destroy() {
        detach()
        resources.asyncCancelLoad()
        scene.removeEntities(asset.entities)
        loader.destroyAsset(asset)
        materials.destroyMaterials()
        materials.destroy()
        resources.destroy()
        loader.destroy()
        engine.destroyEntity(sun)
        entities.destroy(sun)
        engine.destroyIndirectLight(light)
        engine.destroyColorGrading(grading)
        engine.destroyView(view)
        engine.destroyScene(scene)
        engine.destroyCameraComponent(cameraEntity)
        entities.destroy(cameraEntity)
        engine.destroyRenderer(renderer)
        engine.destroy()
    }

    companion object {
        private var libraries: Boolean? = null

        /** Loads Filament's native libraries once. False if they won't load here (she's drawn in 2D then). */
        @Synchronized
        fun ready(): Boolean = libraries ?: runCatching { Gltfio.init() }.isSuccess.also { libraries = it }
    }
}
