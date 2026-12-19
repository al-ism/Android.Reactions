package com.fredhappyface.ewesticker.utilities

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.provider.DocumentsContract
import android.util.LruCache
import android.webkit.MimeTypeMap
import java.io.File
import kotlin.math.max

object Utils {
	val CATEGORIES = listOf("stickers", "audio", "gifs", "video")

	private val ignoredFileNames = setOf(
		"thumbs.db",
		"desktop.ini",
		".ds_store",
	)

	private val ignoredExtensions = setOf(
		"txt",
		"tmp",
		"json",
		"xml",
		"md",
		"ini",
		"db",
		"log",
		"tmp",
		"bak",
		"nomedia",
	)

	private val extensionMimeMap = mapOf(
		// Images & Stickers
		"svg" to "image/svg+xml",
		"gif" to "image/gif",
		"png" to "image/png",
		"apng" to "image/apng",
		"webp" to "image/webp",
		"jpg" to "image/jpeg",
		"jpeg" to "image/jpeg",
		"jfif" to "image/jpeg",
		"heif" to "image/heif",
		"heic" to "image/heic",
		"bmp" to "image/bmp",
		"avif" to "image/avif",
		// Videos
		"3gp" to "video/3gpp",
		"3gpp" to "video/3gpp",
		"mp4" to "video/mp4",
		"m4v" to "video/mp4",
		"mkv" to "video/x-matroska",
		"webm" to "video/webm",
		"mov" to "video/quicktime",
		"avi" to "video/x-msvideo",
		"mpg" to "video/mpeg",
		"mpeg" to "video/mpeg",
		"ogv" to "video/ogg",
		"ts" to "video/mp2t",
		"flv" to "video/x-flv",
		"wmv" to "video/x-ms-wmv",
		// Audio
		"mp3" to "audio/mpeg",
		"mp2" to "audio/mpeg",
		"mpga" to "audio/mpeg",
		"ogg" to "audio/ogg",
		"oga" to "audio/ogg",
		"opus" to "audio/opus",
		"m4a" to "audio/mp4",
		"aac" to "audio/aac",
		"wav" to "audio/wav",
		"flac" to "audio/flac",
		"weba" to "audio/webm",
		"amr" to "audio/amr",
		"awb" to "audio/amr-wb",
		"3ga" to "audio/3gpp",
		"mka" to "audio/x-matroska",
		"wma" to "audio/x-ms-wma",
		"mid" to "audio/midi",
		"midi" to "audio/midi",
		"aif" to "audio/aiff",
		"aiff" to "audio/aiff",
		"spx" to "audio/ogg",
		"caf" to "audio/x-caf",
	)

	fun getMimeType(file: File): String? {
		return getMimeTypeFromName(file.name)
	}

	fun getMimeTypeFromName(fileName: String?): String? {
		if (fileName.isNullOrBlank()) return null
		val ext = fileName.substringAfterLast('.', "").lowercase()
		if (ext.isEmpty() || ext == fileName.lowercase()) return null
		return extensionMimeMap[ext] ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
	}

	fun isIgnoredFile(fileName: String?): Boolean {
		if (fileName.isNullOrBlank()) return true
		val lower = fileName.lowercase()
		if (lower.startsWith(".") || lower in ignoredFileNames) return true
		val ext = lower.substringAfterLast('.', "")
		return ext.isNotEmpty() && ext != lower && ext in ignoredExtensions
	}

	fun isSupportedMime(mimeType: String?): Boolean {
		val normalized = mimeType?.lowercase()?.substringBefore(';')?.trim() ?: return false
		if (normalized == "application/ogg") return true
		if (normalized == "image/vnd.adobe.photoshop") return false
		return normalized.startsWith("image/") ||
			normalized.startsWith("video/") ||
			normalized.startsWith("audio/")
	}

	fun isSupportedFile(fileName: String?, mimeType: String?): Boolean {
		if (isSupportedMime(mimeType)) return true
		return isSupportedMime(getMimeTypeFromName(fileName))
	}

	fun isAudio(file: File): Boolean = getMimeType(file)?.startsWith("audio/") == true

	fun isVideo(file: File): Boolean = getMimeType(file)?.startsWith("video/") == true

	fun defaultCategoryForMime(mimeType: String?, fileName: String? = null): String {
		val resolved = mimeType?.lowercase() ?: getMimeTypeFromName(fileName) ?: ""
		return when {
			resolved.startsWith("audio/") || resolved == "application/ogg" -> "audio"
			resolved.startsWith("video/") -> "video"
			resolved == "image/gif" -> "gifs"
			else -> "stickers"
		}
	}

	/**
	 * Turns a SAF tree URI into something readable: `content://…/tree/primary%3AReaktions` becomes
	 * `Reaktions`, and a folder on a memory card becomes `SD Card/Reaktions`.
	 */
	fun friendlyTreePath(raw: String): String {
		val uri = Uri.parse(raw)
		val docId = try {
			DocumentsContract.getTreeDocumentId(uri)
		} catch (_: Exception) {
			null
		}
		if (docId.isNullOrEmpty()) return Uri.decode(raw)

		val volume = docId.substringBefore(':')
		val path = if (docId.contains(':')) docId.substringAfter(':') else ""
		return when {
			uri.authority != "com.android.externalstorage.documents" -> docId
			volume.equals("primary", ignoreCase = true) -> path.ifEmpty { "Internal storage" }
			volume.equals("home", ignoreCase = true) -> path.ifEmpty { "Documents" }
			else -> if (path.isEmpty()) "SD Card" else "SD Card/$path"
		}
	}

	const val TEMPLATES = MessageStore.ROOT

	fun categoryDisplayName(category: String): String = when (category) {
		TEMPLATES -> "Messages"
		"stickers" -> "Stickers"
		"audio" -> "Audio"
		"gifs" -> "GIFs"
		"video" -> "Video"
		else -> "Other"
	}

	fun categoryOrder(relativePath: String): Int {
		val top = relativePath.substringBefore('/').lowercase()
		val idx = CATEGORIES.indexOf(top)
		return if (idx >= 0) idx else CATEGORIES.size
	}

	// Audio tiles are redrawn on every RecyclerView bind otherwise. Bounded by bytes, not count.
	private val audioTileCache = object : LruCache<String, Bitmap>(4 * 1024 * 1024) {
		override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
	}

	fun createAudioTileBitmap(title: String, sizePx: Int): Bitmap {
		val key = "$sizePx|$title"
		synchronized(audioTileCache) { audioTileCache.get(key) }?.let { return it }
		val bitmap = renderAudioTile(title, sizePx)
		synchronized(audioTileCache) { audioTileCache.put(key, bitmap) }
		return bitmap
	}

	private fun renderAudioTile(title: String, sizePx: Int): Bitmap {
		val safeSize = max(sizePx, 96)
		val bitmap = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
		val canvas = Canvas(bitmap)
		val s = safeSize.toFloat()

		val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
			color = Color.parseColor("#232730")
			style = Paint.Style.FILL
		}
		val pad = s * 0.05f
		canvas.drawRoundRect(RectF(pad, pad, s - pad, s - pad), s * 0.16f, s * 0.16f, bgPaint)

		val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
			color = Color.parseColor("#4FC3F7")
			style = Paint.Style.FILL
		}
		val cx = s * 0.44f
		val cy = s * 0.40f
		val speakerPath = Path().apply {
			moveTo(cx - s * 0.16f, cy - s * 0.07f)
			lineTo(cx - s * 0.06f, cy - s * 0.07f)
			lineTo(cx + s * 0.06f, cy - s * 0.16f)
			lineTo(cx + s * 0.06f, cy + s * 0.16f)
			lineTo(cx - s * 0.06f, cy + s * 0.07f)
			lineTo(cx - s * 0.16f, cy + s * 0.07f)
			close()
		}
		canvas.drawPath(speakerPath, iconPaint)

		val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
			color = Color.parseColor("#81D4FA")
			style = Paint.Style.STROKE
			strokeWidth = max(2f, s * 0.032f)
			strokeCap = Paint.Cap.ROUND
		}
		canvas.drawArc(
			RectF(cx, cy - s * 0.10f, cx + s * 0.18f, cy + s * 0.10f),
			-50f,
			100f,
			false,
			wavePaint,
		)
		canvas.drawArc(
			RectF(cx + s * 0.03f, cy - s * 0.17f, cx + s * 0.27f, cy + s * 0.17f),
			-50f,
			100f,
			false,
			wavePaint,
		)

		val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
			color = Color.WHITE
			textAlign = Paint.Align.CENTER
			textSize = max(11f, s * 0.125f)
			typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
		}
		val cleanLabel = title.ifBlank { "Audio" }
		val maxChars = 11
		val display = if (cleanLabel.length > maxChars) cleanLabel.take(maxChars - 1) + "…" else cleanLabel
		canvas.drawText(display, s / 2f, s * 0.84f, textPaint)

		return bitmap
	}
}
