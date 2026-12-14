package com.fredhappyface.ewesticker.utilities

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.webkit.MimeTypeMap
import java.io.File
import kotlin.math.max

object Utils {
	val CATEGORIES = listOf("stickers", "audio", "gifs", "video")

	private val extensionMimeMap = mapOf(
		"svg" to "image/svg+xml",
		"gif" to "image/gif",
		"png" to "image/png",
		"webp" to "image/webp",
		"jpg" to "image/jpeg",
		"jpeg" to "image/jpeg",
		"heif" to "image/heif",
		"heic" to "image/heic",
		"3gp" to "video/3gpp",
		"3gpp" to "video/3gpp",
		"mp4" to "video/mp4",
		"m4v" to "video/mp4",
		"mkv" to "video/x-matroska",
		"webm" to "video/webm",
		"mov" to "video/quicktime",
		"mp3" to "audio/mpeg",
		"ogg" to "audio/ogg",
		"oga" to "audio/ogg",
		"opus" to "audio/opus",
		"m4a" to "audio/mp4",
		"aac" to "audio/aac",
		"wav" to "audio/wav",
		"flac" to "audio/flac",
		"weba" to "audio/webm",
		"amr" to "audio/amr",
	)

	fun getMimeType(file: File): String? {
		return getMimeTypeFromName(file.name)
	}

	fun getMimeTypeFromName(fileName: String?): String? {
		if (fileName.isNullOrBlank()) return null
		val ext = fileName.substringAfterLast('.', "").lowercase()
		if (ext.isEmpty()) return null
		return extensionMimeMap[ext] ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
	}

	fun getSupportedMimes(): MutableList<String> {
		return mutableListOf(
			// Images & Stickers
			"image/svg+xml",
			"image/gif",
			"image/png",
			"image/webp",
			"image/jpeg",
			"image/heif",
			"image/heic",
			// Short Videos
			"video/3gpp",
			"video/mp4",
			"video/x-matroska",
			"video/webm",
			"video/quicktime",
			// Audio
			"audio/mpeg",
			"audio/ogg",
			"application/ogg",
			"audio/opus",
			"audio/mp4",
			"audio/m4a",
			"audio/x-m4a",
			"audio/aac",
			"audio/wav",
			"audio/x-wav",
			"audio/flac",
			"audio/webm",
			"audio/amr",
			"audio/3gpp",
		)
	}

	fun isSupportedFile(fileName: String?, mimeType: String?): Boolean {
		val supported = getSupportedMimes()
		val normalizedMime = mimeType?.lowercase()
		if (normalizedMime != null && normalizedMime in supported) {
			return true
		}
		val fromName = getMimeTypeFromName(fileName)
		return fromName != null && fromName in supported
	}

	fun isAudio(file: File): Boolean = getMimeType(file)?.startsWith("audio/") == true

	fun isVideo(file: File): Boolean = getMimeType(file)?.startsWith("video/") == true

	fun isGif(file: File): Boolean = getMimeType(file) == "image/gif"

	fun defaultCategoryForMime(mimeType: String?, fileName: String? = null): String {
		val resolved = mimeType?.lowercase() ?: getMimeTypeFromName(fileName) ?: ""
		return when {
			resolved.startsWith("audio/") || resolved == "application/ogg" -> "audio"
			resolved.startsWith("video/") -> "video"
			resolved == "image/gif" -> "gifs"
			else -> "stickers"
		}
	}

	fun categoryOrder(relativePath: String): Int {
		val top = relativePath.substringBefore('/').lowercase()
		val idx = CATEGORIES.indexOf(top)
		return if (idx >= 0) idx else CATEGORIES.size
	}

	fun createAudioTileBitmap(title: String, sizePx: Int): Bitmap {
		val safeSize = max(sizePx, 96)
		val bitmap = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
		val canvas = Canvas(bitmap)
		val s = safeSize.toFloat()

		// Rounded dark card background
		val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
			color = Color.parseColor("#232730")
			style = Paint.Style.FILL
		}
		val pad = s * 0.05f
		canvas.drawRoundRect(RectF(pad, pad, s - pad, s - pad), s * 0.16f, s * 0.16f, bgPaint)

		// Speaker + sound waves icon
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

		// Filename label at bottom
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

	fun createFolderTabBitmap(folderName: String, category: String, sizePx: Int): Bitmap {
		val safeSize = max(sizePx, 72)
		val bitmap = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
		val canvas = Canvas(bitmap)
		val s = safeSize.toFloat()

		val badgeColor = when (category.lowercase()) {
			"audio" -> Color.parseColor("#0277BD")
			"video" -> Color.parseColor("#6A1B9A")
			"gifs" -> Color.parseColor("#2E7D32")
			else -> Color.parseColor("#455A64")
		}
		val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
			color = badgeColor
			style = Paint.Style.FILL
		}
		val pad = s * 0.08f
		canvas.drawRoundRect(RectF(pad, pad, s - pad, s - pad), s * 0.2f, s * 0.2f, bgPaint)

		val catPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
			color = Color.parseColor("#CCFFFFFF")
			textAlign = Paint.Align.CENTER
			textSize = max(9f, s * 0.16f)
			typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
		}
		val tag = when (category.lowercase()) {
			"audio" -> "AUD"
			"video" -> "VID"
			"gifs" -> "GIF"
			else -> "STK"
		}
		canvas.drawText(tag, s / 2f, s * 0.44f, catPaint)

		val namePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
			color = Color.WHITE
			textAlign = Paint.Align.CENTER
			textSize = max(10f, s * 0.17f)
		}
		val shortName = if (folderName.length > 7) folderName.take(6) + "…" else folderName
		canvas.drawText(shortName, s / 2f, s * 0.74f, namePaint)

		return bitmap
	}
}
