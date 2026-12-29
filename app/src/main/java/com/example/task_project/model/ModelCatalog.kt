package com.example.task_project.model

/**
 * Metadata describing one of the five bundled .glb models.
 * Pure Kotlin (no Android framework imports) so it stays JVM-testable.
 */
data class ModelSpec(
    val id: String,
    val displayName: String,
    val assetPath: String,
    val fileSizeLabel: String,
    val labelCount: Int,
    val categoryLabel: String,
    val accentColor: Int,
    val defaultYawDeg: Float = 0f,
    val defaultPitchDeg: Float = 15f,
    val isImported: Boolean = false,
    val localFilePath: String? = null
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
            labelCount = 6,
            categoryLabel = "Physics",
            accentColor = 0xFFF59E0B.toInt(), // Warm Amber
            defaultYawDeg = -20f,
            defaultPitchDeg = 10f
        ),
        ModelSpec(
            id = "fiagena",
            displayName = "Flagellum",
            assetPath = "models/Fiagena.glb",
            fileSizeLabel = "5.2 MB",
            labelCount = 7,
            categoryLabel = "Biology",
            accentColor = 0xFFA78BFA.toInt(), // Soft Violet
            defaultYawDeg = 0f,
            defaultPitchDeg = 8f
        ),
        ModelSpec(
            id = "lungs",
            displayName = "Human Lungs",
            assetPath = "models/Lungs.glb",
            fileSizeLabel = "1.8 MB",
            labelCount = 5,
            categoryLabel = "Anatomy",
            accentColor = 0xFFFB7185.toInt(), // Coral Rose
            defaultYawDeg = 0f,
            defaultPitchDeg = 6f
        ),
        ModelSpec(
            id = "microscope",
            displayName = "Microscope",
            assetPath = "models/Microscope.glb",
            fileSizeLabel = "1.6 MB",
            labelCount = 12,
            categoryLabel = "Optics",
            accentColor = 0xFF38BDF8.toInt(), // Sky Blue
            defaultYawDeg = -35f,
            defaultPitchDeg = 12f
        ),
        ModelSpec(
            id = "solarsystem",
            displayName = "Solar System",
            assetPath = "models/solarsystem.glb",
            fileSizeLabel = "5.6 MB",
            labelCount = 9,
            categoryLabel = "Astronomy",
            accentColor = 0xFF2DD4BF.toInt(), // Teal
            defaultYawDeg = -25f,
            defaultPitchDeg = 28f
        )
    )
}
