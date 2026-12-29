package com.example.task_project.model

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.Locale

/**
 * Manages user-imported `.glb` models stored inside app-private internal storage
 * (`filesDir/imported_models/`). Requires zero runtime storage permissions.
 */
object ImportedModelStore {

    private const val DIR_NAME = "imported_models"
    const val MAX_FILE_SIZE_BYTES = 40L * 1024L * 1024L // 40 MB safety cap for low-RAM devices

    private val IMPORT_ACCENTS = intArrayOf(
        0xFF34D399.toInt(), // Emerald
        0xFF818CF8.toInt(), // Indigo
        0xFFF472B6.toInt(), // Pink
        0xFF60A5FA.toInt(), // Blue
        0xFFFBBF24.toInt()  // Gold
    )

    private fun getDir(context: Context): File {
        val dir = File(context.filesDir, DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /**
     * Reads [uri], validates GLB v2 format, copies it into app-private storage,
     * parses its `extras.prop` labels, and returns a ready [ModelSpec] + direct [ByteBuffer].
     */
    fun importFromUri(context: Context, uri: Uri): Pair<ModelSpec, ByteBuffer> {
        val resolver = context.contentResolver
        val rawName = queryDisplayName(resolver, uri) ?: "Imported Model.glb"
        val cleanDisplayName = rawName
            .removeSuffix(".glb")
            .removeSuffix(".GLB")
            .replace('_', ' ')
            .replace('-', ' ')
            .trim()
            .ifEmpty { "Imported Model" }

        val bytes = resolver.openInputStream(uri)?.use { stream ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val read = stream.read(buf)
                if (read == -1) break
                total += read
                if (total > MAX_FILE_SIZE_BYTES) {
                    throw IllegalArgumentException("File exceeds 40 MB safety limit for mobile devices.")
                }
                out.write(buf, 0, read)
            }
            out.toByteArray()
        } ?: throw IllegalStateException("Could not open selected file.")

        val direct = ByteBuffer.allocateDirect(bytes.size)
        direct.put(bytes)
        direct.flip()

        when (val validation = GlbLabelParser.validateForFilament(direct)) {
            is GlbValidationResult.Invalid -> throw IllegalArgumentException(validation.userMessage)
            GlbValidationResult.Valid -> Unit
        }

        val labels = GlbLabelParser.parseLabels(direct)
        val safeBase = cleanDisplayName.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(40)
        val targetFile = File(getDir(context), "${System.currentTimeMillis()}_${safeBase}.glb")
        FileOutputStream(targetFile).use { it.write(bytes) }

        val spec = buildSpec(targetFile, cleanDisplayName, labels.size)
        return spec to direct
    }

    /**
     * Loads metadata for all previously imported `.glb` files saved in internal storage.
     */
    fun listImportedModels(context: Context): List<ModelSpec> {
        val dir = getDir(context)
        val files = dir.listFiles { f -> f.isFile && f.extension.equals("glb", ignoreCase = true) }
            ?: return emptyList()
        return files
            .sortedByDescending { it.lastModified() }
            .mapNotNull { file ->
                val rawName = file.nameWithoutExtension
                    .substringAfter('_', file.nameWithoutExtension)
                    .replace('_', ' ')
                    .trim()
                    .ifEmpty { "Imported Model" }
                val headerBytes = runCatching { readBytesForLabelScan(file) }.getOrNull() ?: return@mapNotNull null
                val headerBuffer = ByteBuffer.wrap(headerBytes)
                // Skip/hide any previously imported file that is incompatible with Filament gltfio.
                if (GlbLabelParser.validateForFilament(headerBuffer) !is GlbValidationResult.Valid) {
                    return@mapNotNull null
                }
                val labelCount = runCatching {
                    GlbLabelParser.parseLabels(headerBuffer).size
                }.getOrDefault(0)
                buildSpec(file, rawName, labelCount)
            }
    }

    fun deleteImportedModel(spec: ModelSpec): Boolean {
        val path = spec.localFilePath ?: return false
        val file = File(path)
        return if (file.exists()) file.delete() else false
    }

    private fun readBytesForLabelScan(file: File): ByteArray {
        file.inputStream().use { input ->
            // Read only header + JSON chunk length first for fast low-memory scanning.
            val header = ByteArray(20)
            var offset = 0
            while (offset < 20) {
                val r = input.read(header, offset, 20 - offset)
                if (r == -1) return header
                offset += r
            }
            val bb = ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            bb.position(12)
            val jsonLen = bb.int
            if (jsonLen <= 0 || jsonLen > 8 * 1024 * 1024) return header
            val full = ByteArray(20 + jsonLen)
            System.arraycopy(header, 0, full, 0, 20)
            var pos = 20
            while (pos < full.size) {
                val r = input.read(full, pos, full.size - pos)
                if (r == -1) break
                pos += r
            }
            return full
        }
    }

    private fun buildSpec(file: File, displayName: String, labelCount: Int): ModelSpec {
        val accent = IMPORT_ACCENTS[(file.name.hashCode() and 0x7FFFFFFF) % IMPORT_ACCENTS.size]
        val sizeMb = file.length() / (1024f * 1024f)
        val sizeLabel = if (sizeMb >= 0.1f) {
            String.format(Locale.US, "%.1f MB", sizeMb)
        } else {
            String.format(Locale.US, "%d KB", (file.length() / 1024L).coerceAtLeast(1L))
        }
        return ModelSpec(
            id = "imported_${file.name}",
            displayName = displayName,
            assetPath = file.absolutePath,
            fileSizeLabel = sizeLabel,
            labelCount = labelCount,
            categoryLabel = "Imported",
            accentColor = accent,
            defaultYawDeg = 0f,
            defaultPitchDeg = 12f,
            isImported = true,
            localFilePath = file.absolutePath
        )
    }

    private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? {
        return runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
    }
}
