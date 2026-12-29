package com.example.task_project.model

import com.example.task_project.render.OrbitState
import com.google.android.filament.Camera
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.Scene
import com.google.android.filament.View
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset

/**
 * Owns all Filament handles, layout bounds, mode state, and part label anchors
 * for a single loaded 3D model on the canvas.
 *
 * Call [destroy] exactly once on the main thread when the model is closed or
 * when the host activity is destroyed.
 */
class ModelInstance(
    val instanceId: Int,
    val spec: ModelSpec,
    val asset: FilamentAsset,
    val scene: Scene,
    val view: View,
    val camera: Camera,
    val cameraEntity: Int,
    val keyLightEntity: Int,
    val fillLightEntity: Int,
    val centerX: Float,
    val centerY: Float,
    val centerZ: Float,
    val normalizeScale: Float,
    val labels: List<LabelAnchor>,
    initialX: Float,
    initialY: Float,
    initialWidth: Float,
    initialHeight: Float
) {
    /** Container top-left X in SurfaceView / overlay pixel coordinates. */
    var x: Float = initialX

    /** Container top-left Y in SurfaceView / overlay pixel coordinates. */
    var y: Float = initialY

    /** Container total width in pixels. */
    var width: Float = initialWidth

    /** Container total height in pixels (includes top header bar). */
    var height: Float = initialHeight

    /**
     * When `false` (Normal mode): 1-finger drags container, 2-finger pinches container size.
     * When `true` (Interaction mode): 1-finger rotates model, 2-finger zooms model.
     */
    var isInteractionMode: Boolean = false

    /** Part labels start hidden when a model is first loaded (Requirement 1.6). */
    var labelsVisible: Boolean = false

    /** True when the container has been expanded to fill the safe canvas area. */
    var isExpanded: Boolean = false

    // Saved rect used to restore container bounds when toggling Expand off.
    var savedX: Float = initialX
    var savedY: Float = initialY
    var savedWidth: Float = initialWidth
    var savedHeight: Float = initialHeight

    /** Isolated 3D camera/model manipulation state. */
    val orbit: OrbitState = OrbitState(
        initialYawDeg = spec.defaultYawDeg,
        initialPitchDeg = spec.defaultPitchDeg
    )

    /** Dirty flag to avoid redundant transform matrix rebuilds. */
    var transformDirty: Boolean = true

    /** Dirty flag to avoid redundant viewport/projection updates. */
    var viewportDirty: Boolean = true

    /** Computed 3D viewport rectangle inside SurfaceView coordinates (below header bar). */
    var vpLeft: Float = 0f
    var vpTop: Float = 0f
    var vpWidth: Float = 0f
    var vpHeight: Float = 0f

    // Pre-allocated scratch buffers for zero-allocation frame updates.
    val modelMatrix: FloatArray = FloatArray(16)
    val worldMatrix: FloatArray = FloatArray(16)
    val viewMatrix: DoubleArray = DoubleArray(16)
    val projMatrix: DoubleArray = DoubleArray(16)

    private var destroyed: Boolean = false

    /**
     * Releases every Filament and EntityManager resource owned by this model.
     * Shared resources (Engine, IndirectLight, Skybox) are detached, not destroyed.
     */
    fun destroy(engine: Engine, assetLoader: AssetLoader) {
        if (destroyed) return
        destroyed = true

        scene.skybox = null
        scene.indirectLight = null
        scene.removeEntities(asset.entities)
        scene.removeEntity(keyLightEntity)
        scene.removeEntity(fillLightEntity)

        assetLoader.destroyAsset(asset)

        engine.lightManager.destroy(keyLightEntity)
        engine.lightManager.destroy(fillLightEntity)
        val em = EntityManager.get()
        em.destroy(keyLightEntity)
        em.destroy(fillLightEntity)

        view.scene = null
        view.camera = null
        engine.destroyView(view)
        engine.destroyScene(scene)

        engine.destroyCameraComponent(cameraEntity)
        em.destroy(cameraEntity)
    }
}
