package com.fredhappyface.ewesticker.utilities

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import androidx.preference.PreferenceManager
import com.elvishew.xlog.XLog
import java.io.File
import java.io.IOException

object MediaStorageManager {
	private const val BUFFER_SIZE = 64 * 1024

	fun getInternalRoot(context: Context): File = File(context.filesDir, "stickers")

	fun getSavedTreeUri(context: Context): Uri? {
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		val raw = prefs.getString("stickerDirPath", null) ?: return null
		return try {
			Uri.parse(raw)
		} catch (_: Exception) {
			null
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
		val mime = Utils.getMimeType(internalFile) ?: "application/octet-stream"

		// Update visible folder first if writable
		val treeUri = getSavedTreeUri(context)
		if (treeUri != null) {
			val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
			if (rootDoc != null && rootDoc.canWrite()) {
				val destDocDir = getOrCreateDocumentDir(rootDoc, targetFolderRelativePath)
				val newDoc = destDocDir?.createFile(mime, uniqueName)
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
			Result.success(Unit)
		} else {
			Result.failure(IOException("Could not delete file"))
		}
	}

	fun importUriToFolder(
		context: Context,
		sourceUri: Uri,
		targetFolderRelativePath: String,
		preferredFileName: String? = null,
	): Result<File> {
		val contentResolver = context.contentResolver
		val mime = contentResolver.getType(sourceUri)
		val rawName = preferredFileName ?: queryDisplayName(context, sourceUri) ?: guessFallbackName(mime)
		val safeName = ensureExtension(sanitizeSegment(rawName).ifEmpty { guessFallbackName(mime) }, mime)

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

		// Mirror to visible user folder if configured and writable
		val treeUri = getSavedTreeUri(context)
		if (treeUri != null) {
			val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
			if (rootDoc != null && rootDoc.canWrite()) {
				val destDocDir = getOrCreateDocumentDir(rootDoc, targetFolderRelativePath)
				val effectiveMime = mime ?: Utils.getMimeType(destInternal) ?: "application/octet-stream"
				val destDoc = destDocDir?.createFile(effectiveMime, finalName)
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

	private fun guessFallbackName(mime: String?): String {
		val stamp = System.currentTimeMillis()
		return "reaction_$stamp"
	}

	private fun ensureExtension(name: String, mime: String?): String {
		if (name.contains('.')) return name
		val ext = when (mime?.lowercase()) {
			"image/gif" -> "gif"
			"image/png" -> "png"
			"image/webp" -> "webp"
			"image/jpeg" -> "jpg"
			"video/mp4" -> "mp4"
			"video/webm" -> "webm"
			"video/x-matroska" -> "mkv"
			"audio/mpeg" -> "mp3"
			"audio/ogg", "application/ogg" -> "ogg"
			"audio/opus" -> "opus"
			"audio/mp4", "audio/m4a", "audio/x-m4a" -> "m4a"
			"audio/wav", "audio/x-wav" -> "wav"
			"audio/aac" -> "aac"
			else -> null
		}
		return if (ext != null) "$name.$ext" else name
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
