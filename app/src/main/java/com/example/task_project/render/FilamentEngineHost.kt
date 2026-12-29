package com.example.task_project.render

import android.content.res.AssetManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import com.example.task_project.model.GlbLabelParser
import com.example.task_project.model.LabelAnchor
import com.example.task_project.model.ModelInstance
import com.example.task_project.model.ModelSpec
import com.google.android.filament.Camera
import com.google.android.filament.ColorGrading
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.Filament
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.Skybox
import com.google.android.filament.SwapChain
import com.google.android.filament.ToneMapper
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.Gltfio
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.Channels
import kotlin.math.atan
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Single shared Filament rendering host for the entire app.
 *
 * Key low-end performance decisions:
 * - ONE [Engine] (OpenGL ES backend for broad driver compatibility on older GPUs)
 * - ONE full-screen [SurfaceView] (avoids TextureView copy overhead and multi-EGL cost)
 * - ONE [UbershaderProvider] + [AssetLoader] + [ResourceLoader] (no runtime filamat compiler)
 * - Each loaded model renders into its own [View] clipped to its container sub-viewport
 * - Post-processing keeps fast ACES tone mapping with bloom/MSAA/AO/shadows/dither disabled
 * - CPU-side GLB source buffers and decoded textures are evicted immediately after GPU upload
 * - On-demand (dirty-flag) Choreographer rendering skips frames when everything is idle
 */
class FilamentEngineHost(
    private val surfaceView: SurfaceView,
    private val onSurfaceReady: (width: Int, height: Int) -> Unit,
    private val onFrameRendered: (fps: Float, frameTimeMs: Float) -> Unit,
    private val onLabelsProjected: () -> Unit
) : SurfaceHolder.Callback, Choreographer.FrameCallback {

    companion object {
        private const val FOV_VERTICAL_DEG = 42.0
        private const val NEAR_PLANE = 0.1
        private const val FAR_PLANE = 25.0
        private const val FIT_MARGIN = 1.18
        private const val FPS_SAMPLE_INTERVAL_MS = 500L

        // Spherical harmonics coefficients for bright, clean studio IBL (0 KB texture memory).
        private val STUDIO_SH_BANDS = floatArrayOf(
            // Band 0 (ambient)
            0.78f, 0.80f, 0.84f,
            // Band 1 (directional fill from upper-front-left)
            0.26f, 0.27f, 0.30f,
            -0.08f, -0.07f, -0.05f,
            0.20f, 0.21f, 0.23f,
            // Band 2 (subtle rim)
            0.08f, 0.08f, 0.09f,
            -0.05f, -0.05f, -0.05f,
            0.12f, 0.12f, 0.14f,
            0.03f, 0.03f, 0.04f,
            -0.04f, -0.04f, -0.03f
        )

        @Volatile
        private var nativeLibsInitialized = false

        private fun ensureNativeLibs() {
            if (!nativeLibsInitialized) {
                synchronized(FilamentEngineHost::class.java) {
                    if (!nativeLibsInitialized) {
                        Filament.init()
                        Gltfio.init()
                        nativeLibsInitialized = true
                    }
                }
            }
        }
    }

    private val engine: Engine
    private val renderer: Renderer
    private val materialProvider: UbershaderProvider
    private val assetLoader: AssetLoader
    private val resourceLoader: ResourceLoader
    private val indirectLight: IndirectLight
    private val normalSkybox: Skybox
    private val interactionSkybox: Skybox
    private val clearSkybox: Skybox
    private val colorGrading: ColorGrading
    private val emptyClearScene: Scene
    private val emptyClearCameraEntity: Int
    private val emptyClearCamera: Camera
    private val emptyClearView: View

    private var swapChain: SwapChain? = null
    private var surfaceWidth: Int = 0
    private var surfaceHeight: Int = 0

    private val choreographer: Choreographer = Choreographer.getInstance()
    private val mainHandler: Handler = Handler(Looper.getMainLooper())
    private var frameLoopActive: Boolean = false
    private var dirty: Boolean = true
    private var destroyed: Boolean = false

    /** Ordered back-to-front: last element renders on top. */
    private val models: MutableList<ModelInstance> = ArrayList(8)
    private var nextInstanceId: Int = 1

    /** Header bar height in pixels so 3D viewports sit cleanly below the 3 buttons. */
    var headerHeightPx: Float = 0f

    // Pre-allocated scratch buffers for zero-alloc rendering.
    private val tmpScreenXYZ = FloatArray(3)
    private var fpsFrameCount = 0
    private var fpsWindowStartMs = 0L
    private var cpuFrameAccumNanos = 0L

    init {
        ensureNativeLibs()

        engine = try {
            Engine.Builder()
                .backend(Engine.Backend.OPENGL)
                .build()
        } catch (_: Throwable) {
            Engine.create()
        }

        renderer = engine.createRenderer()
        renderer.clearOptions = Renderer.ClearOptions().apply {
            clear = true
            discard = true
            // Deep slate background (#0F141E in approx linear values)
            clearColor = floatArrayOf(0.008f, 0.011f, 0.019f, 1.0f)
        }

        materialProvider = UbershaderProvider(engine)
        assetLoader = AssetLoader(engine, materialProvider, EntityManager.get())
        resourceLoader = ResourceLoader(engine, true)

        indirectLight = IndirectLight.Builder()
            .irradiance(3, STUDIO_SH_BANDS)
            .intensity(36_000f)
            .build(engine)

        // Two tiny shared solid-color skyboxes so overlapping model cards never bleed visually.
        normalSkybox = Skybox.Builder()
            .color(0.022f, 0.031f, 0.048f, 1.0f)
            .build(engine)
        interactionSkybox = Skybox.Builder()
            .color(0.014f, 0.046f, 0.062f, 1.0f)
            .build(engine)
        // Full-screen background clear skybox prevents ghost trails when models move or close.
        clearSkybox = Skybox.Builder()
            .color(0.008f, 0.011f, 0.019f, 1.0f)
            .build(engine)

        // Lightweight ACES tone mapper so PBR materials render with accurate sRGB response.
        colorGrading = ColorGrading.Builder()
            .toneMapper(ToneMapper.ACES())
            .quality(ColorGrading.QualityLevel.LOW)
            .build(engine)

        emptyClearScene = engine.createScene().apply {
            skybox = clearSkybox
        }
        emptyClearCameraEntity = EntityManager.get().create()
        emptyClearCamera = engine.createCamera(emptyClearCameraEntity)
        emptyClearView = engine.createView().apply {
            scene = emptyClearScene
            camera = emptyClearCamera
            blendMode = View.BlendMode.OPAQUE
            setShadowingEnabled(false)
            isPostProcessingEnabled = false
            antiAliasing = View.AntiAliasing.NONE
            dithering = View.Dithering.NONE
            ambientOcclusionOptions = ambientOcclusionOptions.apply { enabled = false }
            bloomOptions = bloomOptions.apply { enabled = false }
            fogOptions = fogOptions.apply { enabled = false }
            depthOfFieldOptions = depthOfFieldOptions.apply { enabled = false }
            vignetteOptions = vignetteOptions.apply { enabled = false }
            multiSampleAntiAliasingOptions = multiSampleAntiAliasingOptions.apply { enabled = false }
            dynamicResolutionOptions = dynamicResolutionOptions.apply { enabled = false }
            screenSpaceReflectionsOptions = screenSpaceReflectionsOptions.apply { enabled = false }
        }

        surfaceView.holder.addCallback(this)
    }

    fun getModels(): List<ModelInstance> = models

    fun getFocusedModel(): ModelInstance? = models.lastOrNull()

    fun getSurfaceWidth(): Int = surfaceWidth

    fun getSurfaceHeight(): Int = surfaceHeight

    fun getNextInstanceId(): Int = nextInstanceId++

    /**
     * Loads a bundled asset or previously imported local `.glb` file on [Dispatchers.IO],
     * parses its `extras.prop` part labels, and uploads GPU resources on the main thread.
     */
    suspend fun loadModel(
        assets: AssetManager,
        spec: ModelSpec,
        initialX: Float,
        initialY: Float,
        initialWidth: Float,
        initialHeight: Float
    ): ModelInstance {
        val (glbBuffer, parsedLabels) = withContext(Dispatchers.IO) {
            val buffer = if (spec.isImported && spec.localFilePath != null) {
                readFileToDirectBuffer(File(spec.localFilePath))
            } else {
                readAssetToDirectBuffer(assets, spec.assetPath)
            }
            val labels = GlbLabelParser.parseLabels(buffer)
            buffer to labels
        }
        return loadModelFromBuffer(glbBuffer, parsedLabels, spec, initialX, initialY, initialWidth, initialHeight)
    }

    /**
     * Loads a model directly from an already-validated direct GLB [ByteBuffer]
     * (used immediately after importing a new `.glb` file via the system picker).
     */
    suspend fun loadModelFromBuffer(
        glbBuffer: ByteBuffer,
        spec: ModelSpec,
        initialX: Float,
        initialY: Float,
        initialWidth: Float,
        initialHeight: Float
    ): ModelInstance {
        val parsedLabels = withContext(Dispatchers.IO) {
            GlbLabelParser.parseLabels(glbBuffer)
        }
        return loadModelFromBuffer(glbBuffer, parsedLabels, spec, initialX, initialY, initialWidth, initialHeight)
    }

    private fun loadModelFromBuffer(
        glbBuffer: ByteBuffer,
        parsedLabels: List<com.example.task_project.model.ParsedNodeLabel>,
        spec: ModelSpec,
        initialX: Float,
        initialY: Float,
        initialWidth: Float,
        initialHeight: Float
    ): ModelInstance {
        // Defense-in-depth: never feed incompatible GLB extensions into native gltfio.
        val validation = GlbLabelParser.validateForFilament(glbBuffer)
        if (validation is com.example.task_project.model.GlbValidationResult.Invalid) {
            throw IllegalArgumentException(validation.userMessage)
        }

        // Construct Filament asset and upload GPU resources on the engine thread (main).
        check(!destroyed) { "FilamentEngineHost already destroyed" }
        val filamentAsset = assetLoader.createAsset(glbBuffer)
            ?: throw IllegalStateException("Failed to parse GLB asset: ${spec.assetPath}")

        resourceLoader.loadResources(filamentAsset)
        // Free CPU-side copies immediately to keep RAM usage minimal on 2-3 GB devices.
        resourceLoader.evictResourceData()
        filamentAsset.releaseSourceData()

        // 3. Compute bounding box to normalize model to unit sphere radius.
        val box = filamentAsset.boundingBox
        val cx = box.center[0]
        val cy = box.center[1]
        val cz = box.center[2]
        val hx = box.halfExtent[0]
        val hy = box.halfExtent[1]
        val hz = box.halfExtent[2]
        val radius = sqrt(hx * hx + hy * hy + hz * hz).coerceAtLeast(0.001f)
        val normalizeScale = 1.0f / radius

        // 4. Bind parsed `extras.prop` labels to actual Filament entities for world-space tracking.
        val labelAnchors = ArrayList<LabelAnchor>(parsedLabels.size)
        val tm = engine.transformManager
        for (parsed in parsedLabels) {
            val entity = if (parsed.nodeName.isNotEmpty()) {
                filamentAsset.getFirstEntityByName(parsed.nodeName)
            } else {
                0
            }
            if (entity != 0 && tm.hasComponent(entity)) {
                labelAnchors.add(LabelAnchor(parsed.nodeName, parsed.labelText, entity))
            }
        }

        // 5. Create dedicated Scene, View, Camera, and two lightweight directional lights.
        val scene = engine.createScene()
        scene.indirectLight = indirectLight
        scene.skybox = normalSkybox
        scene.addEntities(filamentAsset.entities)

        val em = EntityManager.get()
        val keyLightEntity = em.create()
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(1.0f, 0.99f, 0.96f)
            .intensity(98_000f)
            .direction(-0.45f, -0.60f, -0.65f)
            .castShadows(false)
            .build(engine, keyLightEntity)
        scene.addEntity(keyLightEntity)

        val fillLightEntity = em.create()
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(0.82f, 0.90f, 1.0f)
            .intensity(52_000f)
            .direction(0.65f, 0.30f, 0.72f)
            .castShadows(false)
            .build(engine, fillLightEntity)
        scene.addEntity(fillLightEntity)

        val cameraEntity = em.create()
        val camera = engine.createCamera(cameraEntity)

        val view = engine.createView().apply {
            this.scene = scene
            this.camera = camera
            blendMode = View.BlendMode.OPAQUE
            setShadowingEnabled(false)
            isPostProcessingEnabled = true
            this.colorGrading = this@FilamentEngineHost.colorGrading
            antiAliasing = View.AntiAliasing.NONE
            dithering = View.Dithering.NONE
            ambientOcclusionOptions = ambientOcclusionOptions.apply { enabled = false }
            bloomOptions = bloomOptions.apply { enabled = false }
            fogOptions = fogOptions.apply { enabled = false }
            depthOfFieldOptions = depthOfFieldOptions.apply { enabled = false }
            vignetteOptions = vignetteOptions.apply { enabled = false }
            multiSampleAntiAliasingOptions = multiSampleAntiAliasingOptions.apply { enabled = false }
            dynamicResolutionOptions = dynamicResolutionOptions.apply { enabled = false }
            screenSpaceReflectionsOptions = screenSpaceReflectionsOptions.apply { enabled = false }
            renderQuality = renderQuality.apply {
                hdrColorBuffer = View.QualityLevel.LOW
            }
        }

        val instance = ModelInstance(
            instanceId = getNextInstanceId(),
            spec = spec,
            asset = filamentAsset,
            scene = scene,
            view = view,
            camera = camera,
            cameraEntity = cameraEntity,
            keyLightEntity = keyLightEntity,
            fillLightEntity = fillLightEntity,
            centerX = cx,
            centerY = cy,
            centerZ = cz,
            normalizeScale = normalizeScale,
            labels = labelAnchors,
            initialX = initialX,
            initialY = initialY,
            initialWidth = initialWidth,
            initialHeight = initialHeight
        )

        models.add(instance)
        requestRender()
        return instance
    }

    /**
     * Brings [instance] to the top of the render order (last rendered = visually in front).
     */
    fun bringToFront(instance: ModelInstance) {
        val idx = models.indexOf(instance)
        if (idx >= 0 && idx < models.lastIndex) {
            models.removeAt(idx)
            models.add(instance)
            requestRender()
        }
    }

    /**
     * Updates the card backdrop tint to visually reinforce Interaction vs Normal mode.
     */
    fun updateModeVisual(instance: ModelInstance) {
        instance.scene.skybox = if (instance.isInteractionMode) interactionSkybox else normalSkybox
        requestRender()
    }

    /**
     * Completely removes [instance] from rendering and destroys all native Filament resources.
     */
    fun removeModel(instance: ModelInstance) {
        if (models.remove(instance)) {
            instance.destroy(engine, assetLoader)
            requestRender()
        }
    }

    /**
     * Removes every loaded model and immediately releases all per-model Filament resources.
     */
    fun clearAllModels() {
        if (models.isEmpty()) return
        for (i in models.indices) {
            models[i].destroy(engine, assetLoader)
        }
        models.clear()
        requestRender()
    }

    /**
     * Resets a model's 3D orbit orientation and zoom back to defaults without moving/resizing container.
     */
    fun resetModelOrbit(instance: ModelInstance) {
        instance.orbit.reset(instance.spec.defaultYawDeg, instance.spec.defaultPitchDeg)
        instance.transformDirty = true
        requestRender()
    }

    /**
     * Marks all models' viewports dirty (e.g., after orientation/surface size change).
     */
    fun markAllViewportsDirty() {
        for (i in models.indices) {
            models[i].viewportDirty = true
            models[i].transformDirty = true
        }
        requestRender()
    }

    /**
     * Schedules a single frame render on the next vsync tick.
     * Multiple calls before the next vsync coalesce into one frame.
     */
    fun requestRender() {
        dirty = true
        if (frameLoopActive && swapChain != null && !destroyed) {
            choreographer.removeFrameCallback(this)
            choreographer.postFrameCallback(this)
        }
    }

    fun onResume() {
        if (destroyed) return
        frameLoopActive = true
        fpsFrameCount = 0
        fpsWindowStartMs = SystemClock.uptimeMillis()
        if (swapChain != null) {
            requestRender()
        }
    }

    fun onPause() {
        frameLoopActive = false
        choreographer.removeFrameCallback(this)
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        frameLoopActive = false
        choreographer.removeFrameCallback(this)
        surfaceView.holder.removeCallback(this)

        for (i in models.indices) {
            models[i].destroy(engine, assetLoader)
        }
        models.clear()

        swapChain?.let {
            engine.destroySwapChain(it)
            swapChain = null
        }

        emptyClearView.scene = null
        emptyClearView.camera = null
        emptyClearScene.skybox = null
        engine.destroyView(emptyClearView)
        engine.destroyScene(emptyClearScene)
        engine.destroyCameraComponent(emptyClearCameraEntity)
        EntityManager.get().destroy(emptyClearCameraEntity)

        engine.destroyColorGrading(colorGrading)
        engine.destroySkybox(clearSkybox)
        engine.destroySkybox(normalSkybox)
        engine.destroySkybox(interactionSkybox)
        engine.destroyIndirectLight(indirectLight)
        resourceLoader.destroy()
        assetLoader.destroy()
        materialProvider.destroy()
        engine.destroyRenderer(renderer)
        engine.destroy()
    }

    // region SurfaceHolder.Callback

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (destroyed) return
        createSwapChain(holder.surface)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (destroyed) return
        surfaceWidth = width
        surfaceHeight = height
        if (swapChain == null) {
            createSwapChain(holder.surface)
        }
        markAllViewportsDirty()
        onSurfaceReady(width, height)
        renderNow(System.nanoTime())
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        choreographer.removeFrameCallback(this)
        swapChain?.let {
            engine.destroySwapChain(it)
            swapChain = null
        }
    }

    private fun createSwapChain(surface: Surface) {
        swapChain?.let { engine.destroySwapChain(it) }
        swapChain = engine.createSwapChain(surface)
    }

    // endregion

    // region Choreographer.FrameCallback

    override fun doFrame(frameTimeNanos: Long) {
        if (!frameLoopActive || destroyed) return
        if (dirty) {
            renderNow(frameTimeNanos)
        }
    }

    private fun renderNow(frameTimeNanos: Long) {
        val sc = swapChain ?: return
        if (surfaceWidth <= 0 || surfaceHeight <= 0 || destroyed) return

        dirty = false
        val renderStartNanos = System.nanoTime()

        // 1. Update model root transforms in a single batched TransformManager transaction.
        val tm = engine.transformManager
        var anyTransformUpdated = false
        for (i in models.indices) {
            val m = models[i]
            if (m.transformDirty) {
                if (!anyTransformUpdated) {
                    tm.openLocalTransformTransaction()
                    anyTransformUpdated = true
                }
                MathUtils.buildModelMatrix(
                    centerX = m.centerX,
                    centerY = m.centerY,
                    centerZ = m.centerZ,
                    scale = m.normalizeScale,
                    yawDeg = m.orbit.yawDeg,
                    pitchDeg = m.orbit.pitchDeg,
                    out = m.modelMatrix
                )
                val rootEntity = m.asset.root
                val rootInstance = if (tm.hasComponent(rootEntity)) {
                    tm.getInstance(rootEntity)
                } else {
                    tm.create(rootEntity)
                }
                tm.setTransform(rootInstance, m.modelMatrix)
            }
        }
        if (anyTransformUpdated) {
            tm.commitLocalTransformTransaction()
        }

        // 2. Update viewports, camera fitting, and world-to-screen label projections.
        var anyLabelsProjected = false
        for (i in models.indices) {
            val m = models[i]
            if (m.viewportDirty || m.transformDirty) {
                updateViewportAndCamera(m)
                m.viewportDirty = false
                m.transformDirty = false
            }
            if (m.labelsVisible && m.labels.isNotEmpty()) {
                projectLabelsForModel(m, tm)
                anyLabelsProjected = true
            }
        }

        // 3. Always clear full background first so moving, resizing, or closing the last model
        //    never leaves a ghost image on the SurfaceView.
        if (renderer.beginFrame(sc, frameTimeNanos)) {
            emptyClearView.viewport = Viewport(0, 0, surfaceWidth, surfaceHeight)
            renderer.render(emptyClearView)
            for (i in models.indices) {
                val m = models[i]
                if (m.vpWidth >= 2f && m.vpHeight >= 2f) {
                    renderer.render(m.view)
                }
            }
            renderer.endFrame()
        }

        if (anyLabelsProjected) {
            onLabelsProjected()
        }

        // 4. Update FPS & CPU frame-time sample counter (throttled to ~2 updates/sec, zero allocs).
        val renderElapsedNanos = System.nanoTime() - renderStartNanos
        cpuFrameAccumNanos += renderElapsedNanos
        val now = SystemClock.uptimeMillis()
        fpsFrameCount++
        val elapsed = now - fpsWindowStartMs
        if (elapsed >= FPS_SAMPLE_INTERVAL_MS) {
            val fps = (fpsFrameCount * 1000f) / max(1L, elapsed)
            val avgFrameMs = (cpuFrameAccumNanos / max(1, fpsFrameCount)) / 1_000_000f
            fpsFrameCount = 0
            cpuFrameAccumNanos = 0L
            fpsWindowStartMs = now
            onFrameRendered(fps, avgFrameMs)
        } else if (fpsWindowStartMs == 0L) {
            fpsWindowStartMs = now
        }
    }

    private fun updateViewportAndCamera(m: ModelInstance) {
        val left = m.x.coerceIn(0f, surfaceWidth.toFloat())
        val top = (m.y + headerHeightPx).coerceIn(0f, surfaceHeight.toFloat())
        val right = (m.x + m.width).coerceIn(left, surfaceWidth.toFloat())
        val bottom = (m.y + m.height).coerceIn(top, surfaceHeight.toFloat())

        val w = right - left
        val h = bottom - top
        m.vpLeft = left
        m.vpTop = top
        m.vpWidth = w
        m.vpHeight = h

        if (w < 2f || h < 2f) return

        // Convert Android top-left origin to OpenGL/Filament bottom-left origin.
        val glLeft = left.toInt()
        val glBottom = (surfaceHeight - bottom).toInt().coerceAtLeast(0)
        val glWidth = max(1, w.toInt())
        val glHeight = max(1, h.toInt())

        m.view.viewport = Viewport(glLeft, glBottom, glWidth, glHeight)

        val aspect = glWidth.toDouble() / glHeight.toDouble()
        m.camera.setProjection(FOV_VERTICAL_DEG, aspect, NEAR_PLANE, FAR_PLANE, Camera.Fov.VERTICAL)

        // Fit the normalized unit sphere inside BOTH vertical and horizontal FOV axes.
        val halfVFovRad = Math.toRadians(FOV_VERTICAL_DEG * 0.5)
        val sinV = kotlin.math.sin(halfVFovRad)
        val halfHFovRad = atan(tan(halfVFovRad) * aspect)
        val sinH = kotlin.math.sin(halfHFovRad)
        val limitingSin = min(sinV, sinH).coerceAtLeast(0.1)

        val fitDistance = FIT_MARGIN / limitingSin
        val cameraDistance = fitDistance / m.orbit.zoom.toDouble()

        m.camera.lookAt(
            0.0, 0.0, cameraDistance,
            0.0, 0.0, 0.0,
            0.0, 1.0, 0.0
        )
    }

    private fun projectLabelsForModel(
        m: ModelInstance,
        tm: com.google.android.filament.TransformManager
    ) {
        if (m.vpWidth < 2f || m.vpHeight < 2f) {
            for (i in m.labels.indices) m.labels[i].visible = false
            return
        }

        m.camera.getViewMatrix(m.viewMatrix)
        m.camera.getProjectionMatrix(m.projMatrix)

        val labels = m.labels
        for (i in labels.indices) {
            val anchor = labels[i]
            val instance = tm.getInstance(anchor.entity)
            if (instance == 0) {
                anchor.visible = false
                continue
            }
            tm.getWorldTransform(instance, m.worldMatrix)
            val wx = m.worldMatrix[12].toDouble()
            val wy = m.worldMatrix[13].toDouble()
            val wz = m.worldMatrix[14].toDouble()

            val ok = MathUtils.projectWorldToScreen(
                wx = wx,
                wy = wy,
                wz = wz,
                viewMatrix = m.viewMatrix,
                projMatrix = m.projMatrix,
                vpLeft = m.vpLeft,
                vpTop = m.vpTop,
                vpWidth = m.vpWidth,
                vpHeight = m.vpHeight,
                outScreenXYZ = tmpScreenXYZ
            )
            anchor.visible = ok
            if (ok) {
                anchor.screenX = tmpScreenXYZ[0]
                anchor.screenY = tmpScreenXYZ[1]
                anchor.viewDepth = tmpScreenXYZ[2]
            }
        }
    }

    private fun readFileToDirectBuffer(file: File): ByteBuffer {
        file.inputStream().use { stream ->
            Channels.newChannel(stream).use { channel ->
                val direct = ByteBuffer.allocateDirect(file.length().toInt())
                while (direct.hasRemaining()) {
                    if (channel.read(direct) == -1) break
                }
                direct.flip()
                return direct
            }
        }
    }

    private fun readAssetToDirectBuffer(assets: AssetManager, path: String): ByteBuffer {
        // Fast path for uncompressed assets (`noCompress += "glb"`): single direct allocation.
        try {
            assets.openFd(path).use { afd ->
                val length = afd.length.toInt()
                val direct = ByteBuffer.allocateDirect(length)
                afd.createInputStream().use { stream ->
                    Channels.newChannel(stream).use { channel ->
                        while (direct.hasRemaining()) {
                            if (channel.read(direct) == -1) break
                        }
                    }
                }
                direct.flip()
                return direct
            }
        } catch (_: Exception) {
            // Fallback for compressed assets.
            assets.open(path).use { inputStream ->
                val bytes = inputStream.readBytes()
                val direct = ByteBuffer.allocateDirect(bytes.size)
                direct.put(bytes)
                direct.flip()
                return direct
            }
        }
    }

    // endregion
}
