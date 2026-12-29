package com.example.task_project.render

/**
 * Holds interactive 3D manipulation state for a single model instance.
 * Completely decoupled from container position and size so Normal mode and
 * Interaction mode can never interfere with one another.
 */
class OrbitState(
    initialYawDeg: Float = 0f,
    initialPitchDeg: Float = 15f
) {
    var yawDeg: Float = initialYawDeg
    var pitchDeg: Float = initialPitchDeg
    var zoom: Float = DEFAULT_ZOOM

    fun rotateBy(deltaYawDeg: Float, deltaPitchDeg: Float) {
        yawDeg = (yawDeg + deltaYawDeg) % 360f
        pitchDeg = MathUtils.clamp(pitchDeg + deltaPitchDeg, MIN_PITCH_DEG, MAX_PITCH_DEG)
    }

    fun zoomBy(scaleFactor: Float) {
        zoom = MathUtils.clamp(zoom * scaleFactor, MIN_ZOOM, MAX_ZOOM)
    }

    fun reset(defaultYawDeg: Float, defaultPitchDeg: Float) {
        yawDeg = defaultYawDeg
        pitchDeg = defaultPitchDeg
        zoom = DEFAULT_ZOOM
    }

    companion object {
        const val DEFAULT_ZOOM = 1.0f
        const val MIN_ZOOM = 0.45f
        const val MAX_ZOOM = 3.5f
        const val MIN_PITCH_DEG = -85f
        const val MAX_PITCH_DEG = 85f
    }
}
