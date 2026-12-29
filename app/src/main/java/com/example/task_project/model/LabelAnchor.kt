package com.example.task_project.model

/**
 * Runtime binding between a parsed glTF label and its Filament entity,
 * plus pre-allocated screen-space projection fields updated every frame.
 */
class LabelAnchor(
    val nodeName: String,
    val text: String,
    val entity: Int
) {
    /** Projected anchor X in SurfaceView / overlay pixel coordinates. */
    var screenX: Float = 0f

    /** Projected anchor Y in SurfaceView / overlay pixel coordinates. */
    var screenY: Float = 0f

    /** View-space depth (positive = closer? Actually -viewZ so larger = further). */
    var viewDepth: Float = 0f

    /** True if the anchor lies in front of the camera and within projection bounds. */
    var visible: Boolean = false

    // Scratch layout fields updated inside OverlayView.onDraw() (zero allocation).
    var labelCenterX: Float = 0f
    var labelCenterY: Float = 0f
    var pillLeft: Float = 0f
    var pillTop: Float = 0f
    var pillRight: Float = 0f
    var pillBottom: Float = 0f
    var textWidth: Float = 0f
}
