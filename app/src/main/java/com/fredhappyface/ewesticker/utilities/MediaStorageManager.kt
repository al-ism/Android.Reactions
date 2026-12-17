package com.fredhappyface.ewesticker.utilities

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import com.elvishew.xlog.XLog
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

object MediaStorageManager {
	private const val BUFFER_SIZE = 64 * 1024
	const val SETTINGS_FILE_NAME = "reaktions_settings.json"

	fun getInternalRoot(context: Context): File = File(context.filesDir, "stickers")

	fun getSavedTreeUri(context: Context): Uri? {
		val prefs = defaultPrefs(context)
		val raw = prefs.getString("stickerDirPath", null) ?: return null
		return try {
			Uri.parse(raw)
		} catch (_: Exception) {
			null
		}
	}

	fun bumpLibraryVersion(context: Context) {
		val prefs = defaultPrefs(context)
		prefs.edit()
			.putLong("libraryVersion", System.currentTimeMillis())
			.putInt("numStickersImported", countInternalMediaFiles(context))
			.apply()
	}

	fun getLibraryVersion(context: Context): Long {
		val prefs = defaultPrefs(context)
		return prefs.getLong("libraryVersion", 0L)
	}

	fun countInternalMediaFiles(context: Context): Int {
		val root = getInternalRoot(context)
		if (!root.exists()) return 0
		return root.walkTopDown().count { file ->
			file.isFile && !file.absolutePath.contains("__compatSticker__")
		}
	}

	fun sniffMimeType(context: Context, uri: Uri): String? {
		return try {
			context.contentResolver.openInputStream(uri)?.use { input ->
				val header = ByteArray(32)
				val read = input.read(header)
				if (read > 0) detectMimeFromHeader(header, read) else null
			}
		} catch (_: Exception) {
			null
		}
	}

	fun sniffMimeType(file: File): String? {
		return try {
			file.inputStream().use { input ->
				val header = ByteArray(32)
				val read = input.read(header)
				if (read > 0) detectMimeFromHeader(header, read) else null
			}
		} catch (_: Exception) {
			null
		}
	}

	private fun detectMimeFromHeader(h: ByteArray, len: Int): String? {
		fun ascii(start: Int, count: Int): String {
			if (start + count > len) return ""
			return String(h, start, count, Charsets.US_ASCII)
		}

		// GIF87a / GIF89a
		if (len >= 6 && (ascii(0, 6) == "GIF87a" || ascii(0, 6) == "GIF89a")) {
			return "image/gif"
		}
		// PNG
		if (len >= 8 &&
			h[0] == 0x89.toByte() && h[1] == 0x50.toByte() &&
			h[2] == 0x4E.toByte() && h[3] == 0x47.toByte() &&
			h[4] == 0x0D.toByte() && h[5] == 0x0A.toByte() &&
			h[6] == 0x1A.toByte() && h[7] == 0x0A.toByte()
		) {
			return "image/png"
		}
		// JPEG
		if (len >= 3 &&
			h[0] == 0xFF.toByte() && h[1] == 0xD8.toByte() && h[2] == 0xFF.toByte()
		) {
			return "image/jpeg"
		}
		// RIFF containers (WebP / WAV)
		if (len >= 12 && ascii(0, 4) == "RIFF") {
			return when (ascii(8, 4)) {
				"WEBP" -> "image/webp"
				"WAVE" -> "audio/wav"
				else -> null
			}
		}
		// ISO BMFF containers (MP4 / 3GP / M4A / MOV / HEIF / AVIF)
		if (len >= 12 && ascii(4, 4) == "ftyp") {
			val brand = ascii(8, 4).lowercase()
			return when {
				brand == "m4a " || brand == "m4b " -> "audio/mp4"
				brand.startsWith("3gp") -> "video/3gpp"
				brand == "qt  " -> "video/quicktime"
				brand in setOf("heic", "heix", "hevc", "mif1", "msf1") -> "image/heif"
				brand == "avif" || brand == "avis" -> "image/avif"
				else -> "video/mp4"
			}
		}
		// EBML (WebM / MKV)
		if (len >= 4 &&
			h[0] == 0x1A.toByte() && h[1] == 0x45.toByte() &&
			h[2] == 0xDF.toByte() && h[3] == 0xA3.toByte()
		) {
			return "video/webm"
		}
		// OGG / Opus
		if (len >= 4 && ascii(0, 4) == "OggS") {
			return "audio/ogg"
		}
		// FLAC
		if (len >= 4 && ascii(0, 4) == "fLaC") {
			return "audio/flac"
		}
		// MP3 (ID3 tag or raw frame sync)
		if (len >= 3 && ascii(0, 3) == "ID3") {
			return "audio/mpeg"
		}
		if (len >= 2 && h[0] == 0xFF.toByte() && (h[1].toInt() and 0xE0) == 0xE0) {
			return "audio/mpeg"
		}
		return null
	}

	fun saveSettingsBackup(context: Context, rootTreeUri: Uri? = getSavedTreeUri(context)): Boolean {
		if (rootTreeUri == null) return false
		val rootDoc = DocumentFile.fromTreeUri(context, rootTreeUri) ?: return false
		if (!rootDoc.canWrite()) return false

		val prefs = backupPrefs(context)
		val json = JSONObject().apply {
			put("version", 1)
			put("showBackButton", prefs.getBoolean("showBackButton", true))
			put("showSearchButton", prefs.getBoolean("showSearchButton", true))
			put("vibrate", prefs.getBoolean("vibrate", true))
			put("vertical", prefs.getBoolean("vertical", false))
			put("restoreOnClose", prefs.getBoolean("restoreOnClose", false))
			put("scroll", prefs.getBoolean("scroll", false))
			put("insensitiveSort", prefs.getBoolean("insensitiveSort", false))
			put("isPngFallback", prefs.getBoolean("isPngFallback", true))
			put("iconsPerX", prefs.getInt("iconsPerX", 3))
			put("iconSize", prefs.getInt("iconSize", 80))
		}

		return try {
			val doc = rootDoc.findFile(SETTINGS_FILE_NAME)
				?: rootDoc.createFile("application/octet-stream", SETTINGS_FILE_NAME)
				?: return false
			val bytes = json.toString(2).toByteArray(Charsets.UTF_8)
			val stream = try {
				context.contentResolver.openOutputStream(doc.uri, "wt")
			} catch (_: Exception) {
				context.contentResolver.openOutputStream(doc.uri)
			} ?: return false
			stream.use { it.write(bytes) }
			true
		} catch (e: Exception) {
			XLog.e("Failed saving $SETTINGS_FILE_NAME", e)
			false
		}
	}

	fun restoreSettingsBackupIfPresent(context: Context, rootTreeUri: Uri? = getSavedTreeUri(context)): Boolean {
		if (rootTreeUri == null) return false
		val rootDoc = DocumentFile.fromTreeUri(context, rootTreeUri) ?: return false
		val doc = rootDoc.findFile(SETTINGS_FILE_NAME) ?: return false
		if (!doc.isFile) return false

		return try {
			val raw = context.contentResolver.openInputStream(doc.uri)?.bufferedReader(Charsets.UTF_8)?.use {
				it.readText()
			} ?: return false
			val json = JSONObject(raw)
			val editor = backupPrefs(context).edit()
			if (json.has("showBackButton")) editor.putBoolean("showBackButton", json.getBoolean("showBackButton"))
			if (json.has("showSearchButton")) editor.putBoolean("showSearchButton", json.getBoolean("showSearchButton"))
			if (json.has("vibrate")) editor.putBoolean("vibrate", json.getBoolean("vibrate"))
			if (json.has("vertical")) editor.putBoolean("vertical", json.getBoolean("vertical"))
			if (json.has("restoreOnClose")) editor.putBoolean("restoreOnClose", json.getBoolean("restoreOnClose"))
			if (json.has("scroll")) editor.putBoolean("scroll", json.getBoolean("scroll"))
			if (json.has("insensitiveSort")) editor.putBoolean("insensitiveSort", json.getBoolean("insensitiveSort"))
			if (json.has("isPngFallback")) editor.putBoolean("isPngFallback", json.getBoolean("isPngFallback"))
			if (json.has("iconsPerX")) editor.putInt("iconsPerX", json.getInt("iconsPerX").coerceIn(2, 6))
			if (json.has("iconSize")) editor.putInt("iconSize", json.getInt("iconSize").coerceIn(40, 160))
			editor.apply()
			true
		} catch (e: Exception) {
			XLog.e("Failed restoring $SETTINGS_FILE_NAME", e)
			false
		}
	}

	fun ensureCategoryDirectories(context: Context, rootTreeUri: Uri? = getSavedTreeUri(context)): Boolean {
		val internalRoot = getInternalRoot(context)
		internalRoot.mkdirs()
		for (category in Utils.CATEGORIES) {
			File(internalRoot, category).mkdirs()
		}

		if (rootTreeUri == null) return false
		val rootDoc = DocumentFile.fromTreeUri(context, rootTreeUri) ?: return false
		if (!rootDoc.canWrite()) {
			XLog.w("Root folder does not have write permission; re-select root folder to enable folder creation.")
			return false
		}

		for (category in Utils.CATEGORIES) {
			if (rootDoc.findFile(category) == null) {
				rootDoc.createDirectory(category)
			}
		}
		return true
	}

	fun sanitizeSegment(name: String): String {
		return name.trim()
			.replace(Regex("[/\\\\:*?\"<>|]"), "_")
			.trim('.')
	}

	fun getRelativePath(internalRoot: File, file: File): String {
		return file.relativeTo(internalRoot).invariantSeparatorsPath
	}

	fun listRelativeFolders(context: Context): List<String> {
		val internalRoot = getInternalRoot(context)
		for (category in Utils.CATEGORIES) {
			File(internalRoot, category).mkdirs()
		}
		val folders = mutableSetOf<String>()
		folders.addAll(Utils.CATEGORIES)

		internalRoot.walkTopDown().forEach { f ->
			if (f.isDirectory && f != internalRoot && !f.name.contains("__compatSticker__")) {
				val rel = getRelativePath(internalRoot, f)
				if (rel.isNotEmpty() && !rel.contains("__compatSticker__")) {
					folders.add(rel)
				}
			}
		}

		return folders.sortedWith(
			compareBy<String> { Utils.categoryOrder(it) }
				.thenBy { it.lowercase() }
		)
	}

	fun getOrCreateDocumentDir(rootDoc: DocumentFile, relativeFolder: String): DocumentFile? {
		var current: DocumentFile = rootDoc
		val segments = relativeFolder.split('/').filter { it.isNotBlank() }
		for (seg in segments) {
			val existing = current.findFile(seg)
			current = if (existing != null && existing.isDirectory) {
				existing
			} else {
				current.createDirectory(seg) ?: return null
			}
		}
		return current
	}

	fun findDocumentFile(rootDoc: DocumentFile, relativePath: String): DocumentFile? {
		var current: DocumentFile = rootDoc
		val segments = relativePath.split('/').filter { it.isNotBlank() }
		for (seg in segments) {
			current = current.findFile(seg) ?: return null
		}
		return current
	}

	fun createSubdirectory(
		context: Context,
		parentRelativePath: String,
		newFolderName: String,
	): Result<String> {
		val cleanName = sanitizeSegment(newFolderName)
		if (cleanName.isEmpty()) {
			return Result.failure(IllegalArgumentException("Folder name cannot be empty"))
		}

		val fullRelative = if (parentRelativePath.isBlank()) cleanName else "$parentRelativePath/$cleanName"
		val internalDir = File(getInternalRoot(context), fullRelative)
		if (!internalDir.exists() && !internalDir.mkdirs()) {
			return Result.failure(IOException("Failed to create folder locally"))
		}

		val treeUri = getSavedTreeUri(context)
		if (treeUri != null) {
			val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
			if (rootDoc != null && rootDoc.canWrite()) {
				getOrCreateDocumentDir(rootDoc, fullRelative)
			}
		}
		return Result.success(fullRelative)
	}

	fun renameMediaFile(
		context: Context,
		internalFile: File,
		newNameInput: String,
	): Result<File> {
		val cleaned = sanitizeSegment(newNameInput)
		if (cleaned.isEmpty()) {
			return Result.failure(IllegalArgumentException("Name cannot be empty"))
		}

		val originalExt = internalFile.extension
		val finalName = if (cleaned.contains('.') || originalExt.isEmpty()) {
			cleaned
		} else {
			"$cleaned.$originalExt"
		}

		val targetInternal = File(internalFile.parentFile, finalName)
		if (targetInternal.exists()) {
			return Result.failure(IllegalArgumentException("A file named '$finalName' already exists here"))
		}

		val internalRoot = getInternalRoot(context)
		val oldRelativePath = getRelativePath(internalRoot, internalFile)

		val treeUri = getSavedTreeUri(context)
		if (treeUri != null) {
			val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
			if (rootDoc != null && rootDoc.canWrite()) {
				val sourceDoc = findDocumentFile(rootDoc, oldRelativePath)
				sourceDoc?.renameTo(finalName)
			}
		}

		return if (internalFile.renameTo(targetInternal)) {
			bumpLibraryVersion(context)
			Result.success(targetInternal)
		} else {
			Result.failure(IOException("Could not rename file"))
		}
	}

	fun moveMediaFile(
		context: Context,
		internalFile: File,
		targetFolderRelativePath: String,
	): Result<File> {
		val internalRoot = getInternalRoot(context)
		val targetDir = File(internalRoot, targetFolderRelativePath)
		targetDir.mkdirs()

		val uniqueName = resolveUniqueName(targetDir, internalFile.name)
		val targetInternal = File(targetDir, uniqueName)

		if (internalFile.canonicalPath == targetInternal.canonicalPath) {
			return Result.success(internalFile)
		}

		val oldRelativePath = getRelativePath(internalRoot, internalFile)

		val treeUri = getSavedTreeUri(context)
		if (treeUri != null) {
			val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
			if (rootDoc != null && rootDoc.canWrite()) {
				val destDocDir = getOrCreateDocumentDir(rootDoc, targetFolderRelativePath)
				val newDoc = destDocDir?.createFile("application/octet-stream", uniqueName)
				if (newDoc != null) {
					try {
						context.contentResolver.openOutputStream(newDoc.uri)?.use { out ->
							internalFile.inputStream().buffered(BUFFER_SIZE).use { input ->
								input.copyTo(out)
							}
						}
						findDocumentFile(rootDoc, oldRelativePath)?.delete()
					} catch (e: IOException) {
						XLog.e("Failed moving visible document: $oldRelativePath", e)
					}
				}
			}
		}

		return try {
			internalFile.copyTo(targetInternal, overwrite = false)
			internalFile.delete()
			bumpLibraryVersion(context)
			Result.success(targetInternal)
		} catch (e: IOException) {
			Result.failure(e)
		}
	}

	fun deleteMediaFile(context: Context, internalFile: File): Result<Unit> {
		val internalRoot = getInternalRoot(context)
		val oldRelativePath = getRelativePath(internalRoot, internalFile)

		val treeUri = getSavedTreeUri(context)
		if (treeUri != null) {
			val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
			if (rootDoc != null && rootDoc.canWrite()) {
				findDocumentFile(rootDoc, oldRelativePath)?.delete()
			}
		}

		return if (!internalFile.exists() || internalFile.delete()) {
			bumpLibraryVersion(context)
			Result.success(Unit)
		} else {
			Result.failure(IOException("Could not delete file"))
		}
	}

	/**
	 * Stores an edited copy of [originalFile] inside the library.
	 *
	 * The data is written to a hidden temporary file first and then moved into place, so a failed
	 * write can never damage the original when replacing. The result says whether the visible
	 * root folder could be updated too, so callers can tell the user instead of silently losing it.
	 */
	fun saveEditedFile(
		context: Context,
		originalFile: File,
		editedTempFile: File,
		replaceOriginal: Boolean,
	): Result<SavedEdit> {
		val internalRoot = getInternalRoot(context)
		val parentDir = originalFile.parentFile
			?: return Result.failure(IOException("Invalid parent folder"))
		val parentRelPath = try {
			getRelativePath(internalRoot, parentDir)
		} catch (_: Exception) {
			""
		}

		val targetInternal: File = if (replaceOriginal) {
			originalFile
		} else {
			val base = originalFile.nameWithoutExtension
			val ext = originalFile.extension
			val proposed = if (ext.isNotEmpty()) "${base}_trim.$ext" else "${base}_trim"
			File(parentDir, resolveUniqueName(parentDir, proposed))
		}

		val partial = File(parentDir, ".${targetInternal.name}.part")
		try {
			editedTempFile.inputStream().buffered(BUFFER_SIZE).use { input ->
				partial.outputStream().buffered(BUFFER_SIZE).use { output ->
					input.copyTo(output)
				}
			}
			if (partial.length() == 0L) throw IOException("Edited file is empty")
			Files.move(partial.toPath(), targetInternal.toPath(), StandardCopyOption.REPLACE_EXISTING)
		} catch (e: IOException) {
			partial.delete()
			return Result.failure(e)
		}

		val mirrored = mirrorToVisibleFolder(context, parentRelPath, targetInternal, replaceOriginal)
		bumpLibraryVersion(context)
		return Result.success(SavedEdit(targetInternal, mirrored))
	}

	/** Returns true when there is nothing to mirror or the visible folder now holds [file]. */
	private fun mirrorToVisibleFolder(
		context: Context,
		relativeDir: String,
		file: File,
		overwrite: Boolean,
	): Boolean {
		val treeUri = getSavedTreeUri(context) ?: return true
		val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
		if (rootDoc == null || !rootDoc.canWrite()) {
			XLog.w("Visible root folder is not writable; '${file.name}' exists only inside the app")
			return false
		}
		val destDir = getOrCreateDocumentDir(rootDoc, relativeDir) ?: return false
		val existing = destDir.findFile(file.name)
		val doc = if (overwrite && existing != null) {
			existing
		} else {
			destDir.createFile("application/octet-stream", file.name) ?: return false
		}
		return try {
			// "wt" truncates; plain "w" may leave old bytes behind on some providers.
			context.contentResolver.openOutputStream(doc.uri, "wt")?.use { out ->
				file.inputStream().buffered(BUFFER_SIZE).use { it.copyTo(out) }
				true
			} ?: false
		} catch (e: IOException) {
			XLog.e("Could not sync edited file to visible folder", e)
			false
		}
	}

	fun importLocalFileToFolder(
		context: Context,
		sourceFile: File,
		targetFolderRelativePath: String,
		preferredFileName: String,
	): Result<File> {
		val safeName = sanitizeSegment(preferredFileName).ifEmpty { sourceFile.name }
		val internalRoot = getInternalRoot(context)
		val targetDir = File(internalRoot, targetFolderRelativePath)
		targetDir.mkdirs()

		val finalName = resolveUniqueName(targetDir, safeName)
		val destInternal = File(targetDir, finalName)

		try {
			sourceFile.inputStream().buffered(BUFFER_SIZE).use { inp ->
				destInternal.outputStream().buffered(BUFFER_SIZE).use { out ->
					inp.copyTo(out)
				}
			}
		} catch (e: IOException) {
			return Result.failure(e)
		}

		val treeUri = getSavedTreeUri(context)
		if (treeUri != null) {
			val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
			if (rootDoc != null && rootDoc.canWrite()) {
				val destDocDir = getOrCreateDocumentDir(rootDoc, targetFolderRelativePath)
				val destDoc = destDocDir?.createFile("application/octet-stream", finalName)
				if (destDoc != null) {
					try {
						context.contentResolver.openOutputStream(destDoc.uri)?.use { out ->
							destInternal.inputStream().buffered(BUFFER_SIZE).use { inp ->
								inp.copyTo(out)
							}
						}
					} catch (e: IOException) {
						XLog.e("Could not copy converted file to visible folder", e)
					}
				}
			}
		}

		bumpLibraryVersion(context)
		return Result.success(destInternal)
	}

	fun importUriToFolder(
		context: Context,
		sourceUri: Uri,
		targetFolderRelativePath: String,
		preferredFileName: String? = null,
		fallbackMime: String? = null,
	): Result<File> {
		val contentResolver = context.contentResolver
		val sniffedMime = sniffMimeType(context, sourceUri)
		val resolverMime = contentResolver.getType(sourceUri)
		val effectiveMime = sniffedMime ?: resolverMime ?: fallbackMime

		val rawName = preferredFileName ?: queryDisplayName(context, sourceUri) ?: guessFallbackName()
		val safeName = ensureExtension(
			name = sanitizeSegment(rawName).ifEmpty { guessFallbackName() },
			resolvedMime = effectiveMime,
			fromMagicBytes = sniffedMime != null,
		)

		val internalRoot = getInternalRoot(context)
		val targetDir = File(internalRoot, targetFolderRelativePath)
		targetDir.mkdirs()

		val finalName = resolveUniqueName(targetDir, safeName)
		val destInternal = File(targetDir, finalName)

		try {
			val input = contentResolver.openInputStream(sourceUri)
				?: return Result.failure(IOException("Cannot read shared file"))
			input.buffered(BUFFER_SIZE).use { inp ->
				destInternal.outputStream().buffered(BUFFER_SIZE).use { out ->
					inp.copyTo(out)
				}
			}
		} catch (e: IOException) {
			return Result.failure(e)
		}

		val treeUri = getSavedTreeUri(context)
		if (treeUri != null) {
			val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
			if (rootDoc != null && rootDoc.canWrite()) {
				val destDocDir = getOrCreateDocumentDir(rootDoc, targetFolderRelativePath)
				val destDoc = destDocDir?.createFile("application/octet-stream", finalName)
				if (destDoc != null) {
					try {
						contentResolver.openOutputStream(destDoc.uri)?.use { out ->
							destInternal.inputStream().buffered(BUFFER_SIZE).use { inp ->
								inp.copyTo(out)
							}
						}
					} catch (e: IOException) {
						XLog.e("Could not copy imported file to visible folder", e)
					}
				}
			}
		}

		bumpLibraryVersion(context)
		return Result.success(destInternal)
	}

	fun queryDisplayName(context: Context, uri: Uri): String? {
		if (uri.scheme == "content") {
			context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
				if (cursor.moveToFirst()) {
					val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
					if (idx >= 0) return cursor.getString(idx)
				}
			}
		}
		return uri.lastPathSegment?.substringAfterLast('/')
	}

	private fun guessFallbackName(): String {
		return "reaction_${System.currentTimeMillis()}"
	}

	private fun extensionForMime(mime: String?): String? {
		return when (mime?.lowercase()?.substringBefore(';')?.trim()) {
			"image/gif" -> "gif"
			"image/png" -> "png"
			"image/webp" -> "webp"
			"image/jpeg", "image/jpg" -> "jpg"
			"image/heif", "image/heic" -> "heic"
			"image/avif" -> "avif"
			"video/mp4" -> "mp4"
			"video/webm" -> "webm"
			"video/3gpp" -> "3gp"
			"video/quicktime" -> "mov"
			"video/x-matroska" -> "mkv"
			"audio/mpeg", "audio/mp3" -> "mp3"
			"audio/ogg", "application/ogg" -> "ogg"
			"audio/opus" -> "opus"
			"audio/mp4", "audio/m4a", "audio/x-m4a" -> "m4a"
			"audio/wav", "audio/x-wav" -> "wav"
			"audio/aac" -> "aac"
			"audio/flac" -> "flac"
			else -> null
		}
	}

	private fun ensureExtension(name: String, resolvedMime: String?, fromMagicBytes: Boolean): String {
		val expectedExt = extensionForMime(resolvedMime)
		val existingMime = Utils.getMimeTypeFromName(name)

		if (existingMime != null) {
			if (!fromMagicBytes || expectedExt == null || resolvedMime == null) {
				return name
			}
			val existingFamily = existingMime.substringBefore('/')
			val resolvedFamily = resolvedMime.substringBefore('/')
			val isCompatible = existingMime == resolvedMime ||
				(existingFamily != "image" && existingFamily == resolvedFamily)
			if (isCompatible) {
				return name
			}
			val base = name.substringBeforeLast('.')
			return "$base.$expectedExt"
		}

		return if (expectedExt != null) "$name.$expectedExt" else name
	}

	private fun resolveUniqueName(dir: File, originalName: String): String {
		if (!File(dir, originalName).exists()) return originalName
		val base = originalName.substringBeforeLast('.', originalName)
		val ext = if (originalName.contains('.')) "." + originalName.substringAfterLast('.') else ""
		var counter = 1
		while (File(dir, "${base}_$counter$ext").exists()) {
			counter++
		}
		return "${base}_$counter$ext"
	}
}

/** Outcome of [MediaStorageManager.saveEditedFile]. */
class SavedEdit(val file: File, val mirroredToVisibleFolder: Boolean)
