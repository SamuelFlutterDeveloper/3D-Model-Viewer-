package com.example.task_project.model

/**
 * Metadata describing one of the five bundled .glb models.
 */
data class ModelSpec(
    val id: String,
    val displayName: String,
    val assetPath: String,
    val fileSizeLabel: String,
    val defaultYawDeg: Float = 0f,
    val defaultPitchDeg: Float = 15f
)

/**
 * Single source of truth for all bundled 3D models.
 */
object ModelCatalog {
    val models: List<ModelSpec> = listOf(
        ModelSpec(
            id = "bulb",
            displayName = "Light Bulb",
            assetPath = "models/Bulb.glb",
            fileSizeLabel = "2.1 MB",
            defaultYawDeg = -20f,
            defaultPitchDeg = 10f
        ),
        ModelSpec(
            id = "fiagena",
            displayName = "Flagellum",
            assetPath = "models/Fiagena.glb",
            fileSizeLabel = "5.2 MB",
            defaultYawDeg = 0f,
            defaultPitchDeg = 8f
        ),
        ModelSpec(
            id = "lungs",
            displayName = "Human Lungs",
            assetPath = "models/Lungs.glb",
            fileSizeLabel = "1.8 MB",
            defaultYawDeg = 0f,
            defaultPitchDeg = 6f
        ),
        ModelSpec(
            id = "microscope",
            displayName = "Microscope",
            assetPath = "models/Microscope.glb",
            fileSizeLabel = "1.6 MB",
            defaultYawDeg = -35f,
            defaultPitchDeg = 12f
        ),
        ModelSpec(
            id = "solarsystem",
            displayName = "Solar System",
            assetPath = "models/solarsystem.glb",
            fileSizeLabel = "5.6 MB",
            defaultYawDeg = -25f,
            defaultPitchDeg = 28f
        )
    )
}
