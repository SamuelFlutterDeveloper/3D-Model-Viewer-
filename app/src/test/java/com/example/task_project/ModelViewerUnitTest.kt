package com.example.task_project

import com.example.task_project.model.GlbLabelParser
import com.example.task_project.model.GlbValidationResult
import com.example.task_project.render.MathUtils
import com.example.task_project.render.OrbitState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

class ModelViewerUnitTest {

    private fun readGlb(name: String): ByteBuffer {
        val candidates = listOf(
            File("src/main/assets/models/$name"),
            File("app/src/main/assets/models/$name")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate bundled GLB: $name (cwd=${File(".").absolutePath})")
        return ByteBuffer.wrap(file.readBytes())
    }

    @Test
    fun glbLabelParser_extractsExpectedLabelsFromAllBundledModels() {
        val bulb = GlbLabelParser.parseLabels(readGlb("Bulb.glb"))
        assertEquals(6, bulb.size)
        assertTrue(bulb.any { it.labelText == "Filament" })
        assertTrue(bulb.any { it.labelText == "Glass Bulb" })
        assertTrue(bulb.any { it.labelText == "Metal Base" })

        val fiagena = GlbLabelParser.parseLabels(readGlb("Fiagena.glb"))
        assertEquals(7, fiagena.size)
        assertTrue(fiagena.any { it.labelText == "Hook Filament junction" })
        assertTrue(fiagena.any { it.labelText == "Helical structure" })

        val lungs = GlbLabelParser.parseLabels(readGlb("Lungs.glb"))
        assertEquals(5, lungs.size)
        assertTrue(lungs.any { it.labelText == "Trachea" })
        assertTrue(lungs.any { it.labelText == "Bronchial tree" })

        val microscope = GlbLabelParser.parseLabels(readGlb("Microscope.glb"))
        assertEquals(12, microscope.size)
        assertTrue(microscope.any { it.labelText == "Eyepiece" })
        assertTrue(microscope.any { it.labelText == "Coarse Adjustment Knob" })

        val solar = GlbLabelParser.parseLabels(readGlb("solarsystem.glb"))
        assertEquals(9, solar.size)
        assertTrue(solar.any { it.labelText == "Mercury" })
        assertTrue(solar.any { it.labelText == "Saturn" })
        assertTrue(solar.any { it.labelText == "Neptune" })
    }

    @Test
    fun glbLabelParser_ignoresNodesWithoutExtrasProp() {
        val json = """
            {
              "nodes": [
                { "name": "MeshOnly" },
                { "name": "EmptyExtras", "extras": {} },
                { "name": "BlankProp", "extras": { "prop": "   " } },
                { "name": "NullProp", "extras": { "prop": null } },
                { "name": "Piston", "translation": [0.2, 1.4, 0.0], "extras": { "prop": "Piston head" } }
              ]
            }
        """.trimIndent()
        val parsed = GlbLabelParser.parseLabelsFromJson(json)
        assertEquals(1, parsed.size)
        assertEquals("Piston", parsed[0].nodeName)
        assertEquals("Piston head", parsed[0].labelText)
        assertEquals(0.2f, parsed[0].localTranslation[0], 1e-4f)
        assertEquals(1.4f, parsed[0].localTranslation[1], 1e-4f)
        assertEquals(0.0f, parsed[0].localTranslation[2], 1e-4f)
    }

    @Test
    fun glbLabelParser_rejectsInvalidBuffer() {
        val bad = ByteBuffer.wrap(ByteArray(16))
        assertTrue(GlbLabelParser.parseLabels(bad).isEmpty())
        assertFalse(GlbLabelParser.isValidGlbV2(bad))
        assertTrue(GlbLabelParser.isValidGlbV2(readGlb("Bulb.glb")))
    }

    @Test
    fun glbLabelParser_validatesAllBundledModelsAndRejectsWebpOrDraco() {
        listOf("Bulb.glb", "Fiagena.glb", "Lungs.glb", "Microscope.glb", "solarsystem.glb").forEach { name ->
            val res = GlbLabelParser.validateForFilament(readGlb(name))
            assertTrue("Expected $name to be valid, got $res", res is GlbValidationResult.Valid)
        }

        val webpDracoJson = """
            {
              "extensionsRequired": ["EXT_texture_webp", "KHR_draco_mesh_compression"],
              "textures": [{ "sampler": 0, "extensions": { "EXT_texture_webp": { "source": 0 } } }],
              "images": [{ "mimeType": "image/webp", "bufferView": 0 }]
            }
        """.trimIndent()
        val webpResult = GlbLabelParser.validateJsonForFilament(webpDracoJson)
        assertTrue(webpResult is GlbValidationResult.Invalid)
        val msg = (webpResult as GlbValidationResult.Invalid).userMessage
        assertTrue(msg.contains("WebP"))
        assertTrue(msg.contains("Draco"))

        val missingSourceJson = """
            {
              "textures": [{ "sampler": 0 }],
              "images": [{ "mimeType": "image/png", "bufferView": 0 }]
            }
        """.trimIndent()
        assertTrue(GlbLabelParser.validateJsonForFilament(missingSourceJson) is GlbValidationResult.Invalid)
    }

    @Test
    fun orbitState_clampsPitchAndZoom() {
        val orbit = OrbitState(initialYawDeg = 0f, initialPitchDeg = 0f)
        orbit.rotateBy(400f, 150f)
        assertEquals(40f, orbit.yawDeg, 1e-4f)
        assertEquals(OrbitState.MAX_PITCH_DEG, orbit.pitchDeg, 1e-4f)

        orbit.rotateBy(0f, -300f)
        assertEquals(OrbitState.MIN_PITCH_DEG, orbit.pitchDeg, 1e-4f)

        orbit.zoomBy(100f)
        assertEquals(OrbitState.MAX_ZOOM, orbit.zoom, 1e-4f)

        orbit.zoomBy(0.01f)
        assertEquals(OrbitState.MIN_ZOOM, orbit.zoom, 1e-4f)
    }

    @Test
    fun buildModelMatrix_centersAndScalesModel() {
        val m = FloatArray(16)
        MathUtils.buildModelMatrix(
            centerX = 2f,
            centerY = -4f,
            centerZ = 6f,
            scale = 0.5f,
            yawDeg = 0f,
            pitchDeg = 0f,
            out = m
        )
        // Transforming the center (2, -4, 6) should land at the origin (0, 0, 0).
        val tx = m[0] * 2f + m[4] * -4f + m[8] * 6f + m[12]
        val ty = m[1] * 2f + m[5] * -4f + m[9] * 6f + m[13]
        val tz = m[2] * 2f + m[6] * -4f + m[10] * 6f + m[14]
        assertEquals(0f, tx, 1e-4f)
        assertEquals(0f, ty, 1e-4f)
        assertEquals(0f, tz, 1e-4f)
    }

    @Test
    fun projectWorldToScreen_mapsCenterAndRejectsBehindCamera() {
        // Identity view looking down -Z from origin.
        val view = doubleArrayOf(
            1.0, 0.0, 0.0, 0.0,
            0.0, 1.0, 0.0, 0.0,
            0.0, 0.0, 1.0, 0.0,
            0.0, 0.0, 0.0, 1.0
        )
        // Standard perspective-like projection (column-major).
        val proj = doubleArrayOf(
            1.0, 0.0, 0.0, 0.0,
            0.0, 1.0, 0.0, 0.0,
            0.0, 0.0, -1.0, -1.0,
            0.0, 0.0, -0.2, 0.0
        )
        val out = FloatArray(3)
        val visible = MathUtils.projectWorldToScreen(
            wx = 0.0, wy = 0.0, wz = -5.0,
            viewMatrix = view, projMatrix = proj,
            vpLeft = 100f, vpTop = 200f, vpWidth = 400f, vpHeight = 300f,
            outScreenXYZ = out
        )
        assertTrue(visible)
        assertEquals(300f, out[0], 1e-3f) // 100 + 400 / 2
        assertEquals(350f, out[1], 1e-3f) // 200 + 300 / 2
        assertEquals(5f, out[2], 1e-3f)

        val behind = MathUtils.projectWorldToScreen(
            wx = 0.0, wy = 0.0, wz = 2.0,
            viewMatrix = view, projMatrix = proj,
            vpLeft = 100f, vpTop = 200f, vpWidth = 400f, vpHeight = 300f,
            outScreenXYZ = out
        )
        assertFalse(behind)
    }
}
