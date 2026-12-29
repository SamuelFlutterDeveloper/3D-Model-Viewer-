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
 * Parses the binary GLB v2 header and extracts nodes containing `extras.prop`.
 */
object GlbLabelParser {

    private const val GLB_MAGIC = 0x46546C67 // "glTF" in little-endian
    private const val GLB_VERSION_2 = 2
    private const val CHUNK_TYPE_JSON = 0x4E4F534A // "JSON" in little-endian
    private const val HEADER_SIZE_BYTES = 12
    private const val CHUNK_HEADER_SIZE_BYTES = 8

    /**
     * Reads only the JSON chunk from the supplied GLB [ByteBuffer] without
     * mutating its position/limit. Returns an empty list if invalid or unlabelled.
     */
    fun parseLabels(glbBuffer: ByteBuffer): List<ParsedNodeLabel> {
        val slice = glbBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        slice.position(0)
        if (slice.remaining() < HEADER_SIZE_BYTES + CHUNK_HEADER_SIZE_BYTES) {
            return emptyList()
        }

        val magic = slice.int
        val version = slice.int
        val totalLength = slice.int
        if (magic != GLB_MAGIC || version != GLB_VERSION_2 || totalLength <= HEADER_SIZE_BYTES) {
            return emptyList()
        }

        val jsonChunkLength = slice.int
        val jsonChunkType = slice.int
        if (jsonChunkType != CHUNK_TYPE_JSON || jsonChunkLength <= 0 || slice.remaining() < jsonChunkLength) {
            return emptyList()
        }

        val jsonBytes = ByteArray(jsonChunkLength)
        slice.get(jsonBytes)
        val jsonText = String(jsonBytes, Charsets.UTF_8).trimEnd('\u0000', ' ')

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
}
