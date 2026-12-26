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
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Mochi in 3D (assets/pet/mochi.glb, made in Blender), drawn by Filament; gltfio plays her clips and a [MochiActor]
 * moves her bones and face on top. Main thread only: create it, draw and destroy it there. Transparent round her, so
 * whatever is behind shows through.
 */
internal class MochiStage(glb: ByteBuffer) : MochiBody {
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

    // Her bones (TransformManager instances, 0 if missing) and face, found once she's loaded.
    private val tm = engine.transformManager
    private val bones = IntArray(MochiBone.COUNT)
    private val locals = Array(MochiBone.COUNT) { FloatArray(16) }
    private val worlds = Array(MochiBone.COUNT) { FloatArray(16) }
    private var face = 0
    private val shapes = IntArray(MochiShape.COUNT) { -1 }
    private var weights = FloatArray(0)
    private val scratch = FloatArray(Rig.SCRATCH)
    private val changes = MochiChanges()
    private val edge = FloatArray(3)

    /** Her size in the scene (bind pose): her feet at [floor], [tall] from there to her ear tips. */
    val floor: Float
    val tall: Float

    // The camera: straight on, placed so her feet land on the ground point and she's the asked height on screen.
    private var eyeX = 0.0
    private var eyeY = 0.0
    private var eyeZ = 6.0
    private var placedX = Float.NaN
    private var placedY = Float.NaN
    private var placedH = Float.NaN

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

        val box = asset.boundingBox
        floor = box.center[1] - box.halfExtent[1]
        tall = box.halfExtent[1] * 2f
        resources.asyncBeginLoad(asset)
    }

    val clipCount: Int get() = animator?.animationCount ?: 0
    fun clipName(i: Int): String = animator?.getAnimationName(i) ?: ""
    fun clipSeconds(i: Int): Float = animator?.getAnimationDuration(i) ?: 0f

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
        placedH = Float.NaN
    }

    /** Puts her feet at ([groundX], [groundY]) px in the view, [heightPx] tall from feet to ear tips. */
    fun place(groundX: Float, groundY: Float, heightPx: Float) {
        if (width <= 0 || height <= 0 || heightPx <= 0f) return
        if (groundX == placedX && groundY == placedY && heightPx == placedH) return
        placedX = groundX
        placedY = groundY
        placedH = heightPx
        val t = tan(Math.toRadians(FOV / 2))
        val aspect = width.toDouble() / height
        // Far enough that her height spans heightPx; then shifted so her feet sit on the ground point.
        val distance = tall * (height / 2.0) / (heightPx * t)
        eyeX = -(groundX - width / 2.0) * distance * t * aspect / (width / 2.0)
        eyeY = floor + (groundY - height / 2.0) * distance * t / (height / 2.0)
        eyeZ = distance
        camera.setProjection(FOV, aspect, distance * 0.05, distance * 4, Camera.Fov.VERTICAL)
        camera.lookAt(eyeX, eyeY, eyeZ, eyeX, eyeY, 0.0, 0.0, 1.0, 0.0)
    }

    /** Where the scene point ([x], [y], [z]) shows in the view, px, into [out] (2). */
    fun toScreen(x: Float, y: Float, z: Float, out: FloatArray): FloatArray {
        val depth = (eyeZ - z).coerceAtLeast(1e-3)
        val t = tan(Math.toRadians(FOV / 2))
        val aspect = width.toDouble() / height.coerceAtLeast(1)
        out[0] = (width / 2.0 + (x - eyeX) / (depth * t * aspect) * (width / 2.0)).toFloat()
        out[1] = (height / 2.0 - (y - eyeY) / (depth * t) * (height / 2.0)).toFloat()
        return out
    }

    /** The scene point under ([px], [py]) at depth [z] (her middle is about 0), into [out] (3). */
    fun toScene(px: Float, py: Float, z: Float, out: FloatArray): FloatArray {
        val depth = eyeZ - z
        val t = tan(Math.toRadians(FOV / 2))
        val aspect = width.toDouble() / height.coerceAtLeast(1)
        out[0] = (eyeX + (px - width / 2.0) / (width / 2.0) * depth * t * aspect).toFloat()
        out[1] = (eyeY - (py - height / 2.0) / (height / 2.0) * depth * t).toFloat()
        out[2] = z
        return out
    }

    /** Carries on decoding her textures (on Filament's worker threads). True on the frame she has just loaded. */
    fun load(): Boolean {
        if (loaded) return false
        resources.asyncUpdateLoad()
        if (resources.asyncGetLoadProgress() < 1f) return false
        animator = asset.instance.animator
        for (bone in MochiBone.entries) {
            val entity = asset.getFirstEntityByName(bone.node)
            bones[bone.ordinal] = if (entity != 0 && tm.hasComponent(entity)) tm.getInstance(entity) else 0
        }
        val faceEntity = asset.getFirstEntityByName("Mochi_Face")
        val rm = engine.renderableManager
        if (faceEntity != 0 && rm.hasComponent(faceEntity)) {
            face = rm.getInstance(faceEntity)
            val names = asset.getMorphTargetNames(faceEntity)
            weights = FloatArray(names.size)
            for (s in MochiShape.entries) shapes[s.ordinal] = names.indexOf(s.target)
        }
        scene.addEntities(asset.entities)
        asset.releaseSourceData()
        source = null
        loaded = true
        return true
    }

    override fun world(bone: MochiBone): FloatArray = worlds[bone.ordinal]

    override fun has(bone: MochiBone): Boolean = bones[bone.ordinal] != 0

    /**
     * Poses her for this frame, in the actor's order: the clip, then live movement on top, then physics, then the
     * bones are updated. [seconds] is the real time since the last frame.
     */
    fun animate(actor: MochiActor, seconds: Float) {
        val animator = animator ?: return
        if (actor.clipNames.isEmpty()) actor.bindClips(List(animator.animationCount) { animator.getAnimationName(it) }, FloatArray(animator.animationCount) { animator.getAnimationDuration(it) }, tall)
        actor.advance(seconds)
        if (actor.clip in 0 until animator.animationCount) {
            animator.applyAnimation(actor.clip, actor.clipTime)
            if (actor.fade < 1f && actor.fromClip in 0 until animator.animationCount) {
                animator.applyCrossFade(actor.fromClip, actor.fromTime, 1f - actor.fade)
            }
        }
        readBones()
        changes.clear()
        actor.live(this, changes)
        apply(changes)
        readBones()
        changes.clear()
        // The room she has to fly in: the view's edges at her depth.
        if (width > 0 && height > 0) {
            val body = actor.physics.body
            toScene(0f, placedY, 0f, edge)
            body.left = edge[0]
            toScene(width.toFloat(), placedY, 0f, edge)
            body.right = edge[0]
            toScene(placedX, 0f, 0f, edge)
            body.top = edge[1] - floor
        }
        actor.physics(this, changes)
        apply(changes)
        if (face != 0) {
            weights.fill(0f)
            for (s in MochiShape.entries) {
                val i = shapes[s.ordinal]
                if (i >= 0) weights[i] = actor.weights[s.ordinal]
            }
            engine.renderableManager.setMorphWeights(face, weights, 0)
        }
        animator.updateBoneMatrices()
        findFace()
    }

    /**
     * Where her face is on screen this frame, px: left eye, right eye, left cheek, right cheek, crown, mouth (x, y
     * each; left is her left, our right), then px per scene unit at her depth.
     */
    val anchors = FloatArray(ANCHORS.size / 3 * 2 + 1)
    private val head = FloatArray(16)
    private val headTurn = FloatArray(9)
    private val at = FloatArray(3)
    private val shown = FloatArray(2)

    private fun findFace() {
        val bone = bones[MochiBone.HEAD.ordinal]
        if (bone == 0) return
        tm.getWorldTransform(bone, head)
        Rig.rotationOf(headTurn, head)
        for (i in 0 until ANCHORS.size / 3) {
            at[0] = ANCHORS[i * 3]; at[1] = ANCHORS[i * 3 + 1]; at[2] = ANCHORS[i * 3 + 2]
            Rig.turn(at, headTurn, at)
            toScreen(head[12] + at[0], head[13] + at[1], head[14] + at[2], shown)
            anchors[i * 2] = shown[0]
            anchors[i * 2 + 1] = shown[1]
        }
        anchors[ANCHORS.size / 3 * 2] = (height / 2.0 / ((eyeZ - head[14]) * tan(Math.toRadians(FOV / 2)))).toFloat()
    }

    private fun readBones() {
        for (i in bones.indices) {
            if (bones[i] == 0) continue
            tm.getTransform(bones[i], locals[i])
            tm.getWorldTransform(bones[i], worlds[i])
        }
    }

    /** Puts [c] on the bones, parents first. Each change is about the bone's own origin, in scene axes. */
    private fun apply(c: MochiChanges) {
        for (i in bones.indices) {
            if (bones[i] == 0 || !c.changed[i]) continue
            val local = locals[i]
            Rig.applyInScene(local, worlds[i], c.turns[i], scratch)
            if (i == MochiBone.ROOT.ordinal) {
                // The root's parent (Mochi_Rig) sits at the scene origin unturned: an offset in the scene is one here.
                local[12] += c.offset[0]
                local[13] += c.offset[1]
                local[14] += c.offset[2]
            }
            tm.setTransform(bones[i], local)
        }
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
        /**
         * Points on her face from her head bone, scene units, head unturned (measured from mochi.glb: eyes at
         * ±0.263, 1.02, 0.388; the head bone at 0, 0.62, -0.03): her left eye, right eye, cheeks, crown, mouth.
         */
        private val ANCHORS = floatArrayOf(
            0.263f, 0.40f, 0.42f, -0.263f, 0.40f, 0.42f,
            0.34f, 0.25f, 0.38f, -0.34f, 0.25f, 0.38f,
            0f, 0.95f, 0f, 0f, 0.19f, 0.46f,
        )
        /** Vertical field of view, degrees: narrow, so she isn't distorted. */
        private const val FOV = 28.0
        private var libraries: Boolean? = null

        /** Loads Filament's native libraries once. False if they won't load here (she's drawn in 2D then). */
        @Synchronized
        fun ready(): Boolean = libraries ?: runCatching { Gltfio.init() }.isSuccess.also { libraries = it }
    }
}
