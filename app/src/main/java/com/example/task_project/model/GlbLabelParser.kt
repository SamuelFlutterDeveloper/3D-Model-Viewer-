package com.example.task_project.model

import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Parsed label entry extracted from a glTF/GLB JSON chunk.
 */
data class ParsedNodeLabel(
    val nodeIndex: Int,
    val nodeName: String,
    val labelText: String,
    val localTranslation: FloatArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ParsedNodeLabel) return false
        return nodeIndex == other.nodeIndex &&
            nodeName == other.nodeName &&
            labelText == other.labelText &&
            localTranslation.contentEquals(other.localTranslation)
    }

    override fun hashCode(): Int {
        var result = nodeIndex
        result = 31 * result + nodeName.hashCode()
        result = 31 * result + labelText.hashCode()
        result = 31 * result + localTranslation.contentHashCode()
        return result
    }
}

/**
 * Result of validating a GLB file before handing it to native Filament `gltfio`.
 */
sealed class GlbValidationResult {
    data object Valid : GlbValidationResult()
    data class Invalid(val userMessage: String) : GlbValidationResult()
}

/**
 * Parses the binary GLB v2 header, validates compatibility with Filament `gltfio`,
 * and extracts nodes containing `extras.prop`.
 */
object GlbLabelParser {

    private const val GLB_MAGIC = 0x46546C67 // "glTF" in little-endian
    private const val GLB_VERSION_2 = 2
    private const val CHUNK_TYPE_JSON = 0x4E4F534A // "JSON" in little-endian
    private const val HEADER_SIZE_BYTES = 12
    private const val CHUNK_HEADER_SIZE_BYTES = 8

    private val UNSUPPORTED_REQUIRED_EXTENSIONS = mapOf(
        "KHR_draco_mesh_compression" to "Draco mesh compression",
        "EXT_texture_webp" to "WebP textures",
        "EXT_meshopt_compression" to "Meshopt compression",
        "KHR_texture_basisu" to "KTX2/Basis Universal textures"
    )

    private val SUPPORTED_IMAGE_MIMES = setOf("image/png", "image/jpeg", "image/jpg")

    /**
     * Returns true if [glbBuffer] starts with a valid GLB v2 binary header.
     * Does not mutate the buffer's position/limit.
     */
    fun isValidGlbV2(glbBuffer: ByteBuffer): Boolean {
        return extractJsonChunk(glbBuffer) != null
    }

    /**
     * Validates that [glbBuffer] is a GLB v2 file safe for Filament `gltfio` to load
     * WITHOUT triggering native crashes (e.g., missing `texture.source` from WebP
     * extensions, Draco-compressed meshes, or unsupported external image URIs).
     */
    fun validateForFilament(glbBuffer: ByteBuffer): GlbValidationResult {
        val jsonText = extractJsonChunk(glbBuffer)
            ?: return GlbValidationResult.Invalid("Selected file is not a valid GLB v2 3D model.")
        return validateJsonForFilament(jsonText)
    }

    /**
     * JSON-level compatibility check matching Filament's `gltfio` `ResourceLoader` constraints.
     */
    fun validateJsonForFilament(jsonText: String): GlbValidationResult {
        val root = try {
            JSONObject(jsonText)
        } catch (_: Exception) {
            return GlbValidationResult.Invalid("GLB metadata JSON could not be parsed.")
        }

        // 1. Check required extensions unsupported by our Filament gltfio build.
        val unsupported = LinkedHashSet<String>()
        val extReq = root.optJSONArray("extensionsRequired")
        if (extReq != null) {
            for (i in 0 until extReq.length()) {
                val ext = extReq.optString(i, "")
                UNSUPPORTED_REQUIRED_EXTENSIONS[ext]?.let { unsupported.add(it) }
            }
        }
        val extUsed = root.optJSONArray("extensionsUsed")
        if (extUsed != null) {
            for (i in 0 until extUsed.length()) {
                val ext = extUsed.optString(i, "")
                if (ext == "KHR_draco_mesh_compression" || ext == "EXT_texture_webp") {
                    UNSUPPORTED_REQUIRED_EXTENSIONS[ext]?.let { unsupported.add(it) }
                }
            }
        }
        if (unsupported.isNotEmpty()) {
            return GlbValidationResult.Invalid(
                "Unsupported GLB format (${unsupported.joinToString(" + ")}). " +
                    "Please re-export as standard GLB with PNG/JPEG textures and no Draco compression."
            )
        }

        // 2. Check images are embedded PNG/JPEG (no WebP, no external file URIs).
        val images = root.optJSONArray("images")
        val imageCount = images?.length() ?: 0
        if (images != null) {
            for (i in 0 until images.length()) {
                val img = images.optJSONObject(i) ?: continue
                val mime = img.optString("mimeType", "").lowercase()
                if (mime.isNotEmpty() && mime !in SUPPORTED_IMAGE_MIMES) {
                    return GlbValidationResult.Invalid(
                        "Unsupported texture format ($mime). Please use PNG or JPEG textures inside the GLB."
                    )
                }
                val hasBufferView = img.has("bufferView") && !img.isNull("bufferView")
                val uri = img.optString("uri", "")
                if (!hasBufferView && uri.isNotEmpty() && !uri.startsWith("data:")) {
                    return GlbValidationResult.Invalid(
                        "This GLB references external texture files. Please export with textures embedded."
                    )
                }
            }
        }

        // 3. Guard against Filament ResourceLoader::createTextures() SIGSEGV when
        //    a texture entry lacks a valid `source` image index.
        val textures = root.optJSONArray("textures")
        if (textures != null) {
            for (i in 0 until textures.length()) {
                val tex = textures.optJSONObject(i) ?: continue
                if (!tex.has("source") || tex.isNull("source")) {
                    return GlbValidationResult.Invalid(
                        "This GLB contains a texture extension without a standard PNG/JPEG source. " +
                            "Please re-export with standard embedded PNG/JPEG textures."
                    )
                }
                val srcIdx = tex.optInt("source", -1)
                if (srcIdx < 0 || srcIdx >= imageCount) {
                    return GlbValidationResult.Invalid(
                        "This GLB has an invalid texture reference (index $srcIdx)."
                    )
                }
            }
        }

        return GlbValidationResult.Valid
    }

    /**
     * Reads only the JSON chunk from the supplied GLB [ByteBuffer] without
     * mutating its position/limit. Returns an empty list if invalid or unlabelled.
     */
    fun parseLabels(glbBuffer: ByteBuffer): List<ParsedNodeLabel> {
        val jsonText = extractJsonChunk(glbBuffer) ?: return emptyList()
        return parseLabelsFromJson(jsonText)
    }

    /**
     * Parses `nodes[].extras.prop` directly from a glTF JSON string.
     */
    fun parseLabelsFromJson(jsonText: String): List<ParsedNodeLabel> {
        val root = JSONObject(jsonText)
        val nodes = root.optJSONArray("nodes") ?: return emptyList()
        val result = ArrayList<ParsedNodeLabel>()

        for (i in 0 until nodes.length()) {
            val node = nodes.optJSONObject(i) ?: continue
            val extras = node.optJSONObject("extras") ?: continue
            if (!extras.has("prop") || extras.isNull("prop")) continue

            val label = extras.optString("prop", "").trim()
            if (label.isEmpty()) continue

            val name = node.optString("name", "")
            val translationArray = node.optJSONArray("translation")
            val translation = if (translationArray != null && translationArray.length() >= 3) {
                floatArrayOf(
                    translationArray.optDouble(0, 0.0).toFloat(),
                    translationArray.optDouble(1, 0.0).toFloat(),
                    translationArray.optDouble(2, 0.0).toFloat()
                )
            } else {
                floatArrayOf(0f, 0f, 0f)
            }

            result.add(
                ParsedNodeLabel(
                    nodeIndex = i,
                    nodeName = name,
                    labelText = label,
                    localTranslation = translation
                )
            )
        }
        return result
    }

    private fun extractJsonChunk(glbBuffer: ByteBuffer): String? {
        val slice = glbBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        slice.position(0)
        if (slice.remaining() < HEADER_SIZE_BYTES + CHUNK_HEADER_SIZE_BYTES) {
            return null
        }

        val magic = slice.int
        val version = slice.int
        val totalLength = slice.int
        if (magic != GLB_MAGIC || version != GLB_VERSION_2 || totalLength <= HEADER_SIZE_BYTES) {
            return null
        }

        val jsonChunkLength = slice.int
        val jsonChunkType = slice.int
        if (jsonChunkType != CHUNK_TYPE_JSON || jsonChunkLength <= 0 || slice.remaining() < jsonChunkLength) {
            return null
        }

        val jsonBytes = ByteArray(jsonChunkLength)
        slice.get(jsonBytes)
        return String(jsonBytes, Charsets.UTF_8).trimEnd('\u0000', ' ')
    }
}
