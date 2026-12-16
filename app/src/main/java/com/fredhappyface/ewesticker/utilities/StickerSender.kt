package com.fredhappyface.ewesticker.utilities

import android.content.ActivityNotFoundException
import android.content.ClipDescription
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import coil.ImageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.elvishew.xlog.XLog
import com.fredhappyface.ewesticker.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.math.min
import kotlin.math.roundToInt

private const val WA_STICKER_SIZE = 512
private const val WA_MAX_STATIC_BYTES = 100L * 1024L
private const val WA_MAX_ANIMATED_BYTES = 500L * 1024L
internal const val SEND_CACHE_DIR = "__compatSticker__"
private const val SEND_CACHE_PREFIX = "send_"
private const val SEND_CACHE_MAX = 24

private val WHATSAPP_PACKAGES = setOf(
	"com.whatsapp",
	"com.whatsapp.w4b",
)

// Apps that flatten animated image/webp received from third-party keyboards
private val FLATTENING_PACKAGES = setOf(
	"org.thoughtcrime.securesms",
	"im.molly.app",
	"org.telegram.messenger",
	"org.telegram.messenger.web",
	"org.telegram.plus",
	"org.thunderdog.challegram",
)

class StickerSender(
	private val context: Context,
	private val toaster: Toaster,
	private val internalDir: File,
	private val currentInputConnection: InputConnection?,
	private val currentInputEditorInfo: EditorInfo?,
	private val compatCache: Cache,
	private val imageLoader: ImageLoader,
	private val isPngFallback: Boolean,
	/** Owned by the keyboard service and cancelled with it. */
	private val scope: CoroutineScope,
) {

	private val supportedMimes = this.currentInputEditorInfo?.contentMimeTypes ?: emptyArray()
	private val packageName = this.currentInputEditorInfo?.packageName
	private val fileProviderAuthority = "${context.packageName}.inputcontent"

	private val isWhatsApp = packageName in WHATSAPP_PACKAGES
	private val flattensAnimatedWebp = packageName in FLATTENING_PACKAGES

	init {
		XLog.i("Connecting to $packageName which supports [${supportedMimes.joinToString(", ")}]")
	}

	private fun showToast(message: String) {
		scope.launch {
			toaster.toast(message)
		}
	}

	private suspend fun createCompatSticker(file: File): File? {
		// Path + mtime + size: a replaced or trimmed file never reuses a stale PNG.
		val compatStickerName = Integer.toHexString(file.absolutePath.hashCode()) + "_" +
			file.lastModified().toString(16) + "_" + file.length().toString(16)
		val compatSticker = File(internalDir, "$SEND_CACHE_DIR/$compatStickerName.png")

		if (!compatSticker.exists() || compatSticker.length() == 0L) {
			XLog.i("Create a fallback png sticker '$SEND_CACHE_DIR/$compatStickerName.png'")
			compatSticker.parentFile?.mkdirs()
			val tmp = File(compatSticker.parentFile, "$compatStickerName.png.tmp")
			val created = try {
				val result = imageLoader.execute(ImageRequest.Builder(context).data(file).build())
				val bitmap = (result as? SuccessResult)?.drawable?.toBitmap()
				bitmap != null && withContext(Dispatchers.IO) {
					FileOutputStream(tmp).use { bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) } &&
						tmp.renameTo(compatSticker)
				}
			} catch (e: IOException) {
				XLog.e("Failed creating fallback for ${file.name}", e)
				false
			}
			if (!created) {
				tmp.delete()
				showToast(context.getString(R.string.fallback_041))
				return null
			}
		}

		compatCache.add(compatStickerName)?.let {
			File(internalDir, "$SEND_CACHE_DIR/$it.png").delete()
		}

		return compatSticker
	}

	// ---------------------------------------------------------------------
	// Entry point
	// ---------------------------------------------------------------------

	fun sendSticker(file: File) {
		val stickerType = MediaStorageManager.sniffMimeType(file)
			?: Utils.getMimeType(file)
			?: "__unknown__"

		if (stickerType.startsWith("audio/") || stickerType.startsWith("video/")) {
			if (!doCommitContent(stickerType, file)) {
				openShareSheet(stickerType, file)
			}
			return
		}

		if (stickerType == "image/webp") {
			scope.launch {
				sendWebp(file)
			}
			return
		}

		val isAnimated = stickerType == "image/gif"

		XLog.i("Preparing ${file.name} (mime=$stickerType, animated=$isAnimated) for $packageName")

		if ((stickerType in supportedMimes || ("image/*" in supportedMimes && stickerType.startsWith("image/")))
			&& stickerType != "image/svg+xml"
		) {
			if (doCommitContent(stickerType, file)) {
				return
			}
		}

		// Never flatten animated GIF into a static PNG
		if (isAnimated) {
			XLog.i("Skipping static PNG fallback for animated ${file.name}; using share intent")
			openShareSheet(stickerType, file)
			return
		}

		scope.launch {
			doFallbackCommitContent(stickerType, file)
		}
	}

	// ---------------------------------------------------------------------
	// WebP handling
	// ---------------------------------------------------------------------

	private suspend fun sendWebp(file: File) {
		val info = withContext(Dispatchers.IO) {
			WebpConverter.inspect(context, Uri.fromFile(file))
		}
		val animated = info.isAnimated
		XLog.i(
			"Preparing ${file.name} (webp, animated=$animated, " +
				"${info.width}x${info.height}, ${file.length()} bytes) for $packageName",
		)

		when {
			isWhatsApp -> sendWebpToWhatsApp(file, animated, info)
			animated && flattensAnimatedWebp -> sendConverted(
				file,
				animated,
				WebpConverter.TargetFormat.GIF,
				"Converting to GIF...",
			)
			else -> sendWebpAsIs(file, animated)
		}
	}

	private suspend fun sendWebpAsIs(file: File, animated: Boolean) {
		if ("image/webp.wasticker" in supportedMimes) {
			if (doCommitContent("image/webp.wasticker", file)) {
				return
			}
		}
		if ("image/webp" in supportedMimes || "image/*" in supportedMimes) {
			if (doCommitContent("image/webp", file)) {
				return
			}
		}
		if (animated) {
			XLog.i("Skipping static PNG fallback for animated ${file.name}; using share intent")
			openShareSheet("image/webp", file)
			return
		}
		doFallbackCommitContent("image/webp", file)
	}

	private suspend fun sendWebpToWhatsApp(file: File, animated: Boolean, info: WebpConverter.WebpInfo) {
		val canUseStickerMime = "image/webp.wasticker" in supportedMimes

		if (isWhatsAppSticker(file, animated, info)) {
			if (canUseStickerMime && doCommitContent("image/webp.wasticker", file)) {
				return
			}
			sendWebpAsIs(file, animated)
			return
		}

		XLog.i("${file.name} does not meet WhatsApp sticker limits")

		if (!animated) {
			// Static: re-fit onto a 512x512 canvas under 100 KB so it still works as a sticker
			val refit = withContext(Dispatchers.IO) { refitStaticWebp(file) }
			if (refit != null && canUseStickerMime && doCommitContent("image/webp.wasticker", refit)) {
				return
			}
			sendConverted(file, false, WebpConverter.TargetFormat.PNG, null)
			return
		}

		// Animated and not sticker-compliant: cannot be re-encoded without an encoder, send as GIF
		sendConverted(
			file,
			true,
			WebpConverter.TargetFormat.GIF,
			"Not sticker-sized. Sending as GIF...",
		)
	}

	private fun webpSize(file: File, info: WebpConverter.WebpInfo): Pair<Int, Int> {
		if (info.width > 0 && info.height > 0) {
			return info.width to info.height
		}
		val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
		BitmapFactory.decodeFile(file.path, opts)
		return opts.outWidth to opts.outHeight
	}

	private fun isWhatsAppSticker(file: File, animated: Boolean, info: WebpConverter.WebpInfo): Boolean {
		val (w, h) = webpSize(file, info)
		val maxBytes = if (animated) WA_MAX_ANIMATED_BYTES else WA_MAX_STATIC_BYTES
		return w == WA_STICKER_SIZE && h == WA_STICKER_SIZE && file.length() <= maxBytes
	}

	private fun refitStaticWebp(file: File): File? {
		val dest = sendCacheFile(file, "512.webp")
		if (dest.exists() && dest.length() in 1..WA_MAX_STATIC_BYTES) {
			return dest
		}
		return try {
			val src = BitmapFactory.decodeFile(file.path) ?: return null
			val canvasBitmap = Bitmap.createBitmap(WA_STICKER_SIZE, WA_STICKER_SIZE, Bitmap.Config.ARGB_8888)
			val scale = min(
				WA_STICKER_SIZE.toFloat() / src.width,
				WA_STICKER_SIZE.toFloat() / src.height,
			)
			val w = (src.width * scale).roundToInt().coerceAtLeast(1)
			val h = (src.height * scale).roundToInt().coerceAtLeast(1)
			val left = (WA_STICKER_SIZE - w) / 2f
			val top = (WA_STICKER_SIZE - h) / 2f
			Canvas(canvasBitmap).drawBitmap(
				src,
				null,
				RectF(left, top, left + w, top + h),
				Paint(Paint.FILTER_BITMAP_FLAG),
			)
			src.recycle()

			@Suppress("DEPRECATION")
			val format = if (Build.VERSION.SDK_INT >= 30) {
				Bitmap.CompressFormat.WEBP_LOSSY
			} else {
				Bitmap.CompressFormat.WEBP
			}

			var quality = 90
			var bytes: ByteArray
			while (true) {
				val bos = ByteArrayOutputStream()
				canvasBitmap.compress(format, quality, bos)
				bytes = bos.toByteArray()
				if (bytes.size <= WA_MAX_STATIC_BYTES || quality <= 20) break
				quality -= 10
			}
			canvasBitmap.recycle()

			if (bytes.size > WA_MAX_STATIC_BYTES) {
				XLog.w("Could not fit ${file.name} under ${WA_MAX_STATIC_BYTES / 1024} KB")
				return null
			}
			dest.parentFile?.mkdirs()
			dest.writeBytes(bytes)
			trimSendCache()
			dest
		} catch (e: Exception) {
			XLog.e("Failed re-fitting ${file.name}", e)
			null
		}
	}

	private suspend fun sendConverted(
		file: File,
		animated: Boolean,
		format: WebpConverter.TargetFormat,
		notice: String?,
	) {
		val mime = if (format == WebpConverter.TargetFormat.PNG) "image/png" else "image/gif"
		val dest = sendCacheFile(file, format.extension)

		if (!(dest.exists() && dest.length() > 0L)) {
			notice?.let { showToast(it) }
			val ok = withContext(Dispatchers.IO) {
				dest.parentFile?.mkdirs()
				val result = WebpConverter.convert(context, Uri.fromFile(file), dest, format)
				trimSendCache()
				result.isSuccess
			}
			if (!ok) {
				showToast("Conversion failed")
				sendWebpAsIs(file, animated)
				return
			}
		}

		val accepted = (mime in supportedMimes || "image/*" in supportedMimes) && doCommitContent(mime, dest)
		if (!accepted) {
			openShareSheet(mime, dest)
		}
	}

	private fun sendCacheFile(source: File, suffix: String): File {
		val key = Integer.toHexString(source.name.hashCode()) + "_" +
			source.lastModified().toString(16) + "_" +
			source.length().toString(16)
		return File(internalDir, "$SEND_CACHE_DIR/$SEND_CACHE_PREFIX$key.$suffix")
	}

	private fun trimSendCache() {
		val dir = File(internalDir, SEND_CACHE_DIR)
		val files = dir.listFiles { f -> f.isFile && f.name.startsWith(SEND_CACHE_PREFIX) } ?: return
		if (files.size <= SEND_CACHE_MAX) return
		files.sortedBy { it.lastModified() }
			.take(files.size - SEND_CACHE_MAX)
			.forEach { it.delete() }
	}

	// ---------------------------------------------------------------------
	// Sending primitives
	// ---------------------------------------------------------------------

	private fun doCommitContent(mimeType: String, file: File): Boolean {
		XLog.i("Sending ${file.name} ($mimeType) to ${this.packageName}")
		val uri = try {
			FileProvider.getUriForFile(context, fileProviderAuthority, file)
		} catch (e: IllegalArgumentException) {
			XLog.e("FileProvider cannot serve ${file.path}", e)
			return false
		}

		val inputContentInfoCompat = InputContentInfoCompat(
			uri,
			ClipDescription(file.name, arrayOf(mimeType)),
			null,
		)

		if (currentInputConnection != null && currentInputEditorInfo != null) {
			val ok = InputConnectionCompat.commitContent(
				currentInputConnection,
				currentInputEditorInfo,
				inputContentInfoCompat,
				InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION,
				null,
			)
			XLog.i("commitContent result for ${file.name} ($mimeType): $ok")
			return ok
		}
		return false
	}

	private suspend fun doFallbackCommitContent(mimeType: String, file: File) {
		if (isPngFallback && ("image/png" in supportedMimes || "image/*" in supportedMimes)) {
			val compatSticker = createCompatSticker(file)
			if (compatSticker != null) {
				if (!doCommitContent("image/png", compatSticker)) {
					openShareSheet(mimeType, file)
				}
				return
			}
		}
		openShareSheet(mimeType, file)
	}

	private fun openShareSheet(mimeType: String, file: File) {
		XLog.i("Forwarding ${file.name} ($mimeType) directly to $packageName")
		val uri = FileProvider.getUriForFile(
			context,
			fileProviderAuthority,
			file,
		)

		val shareIntent = Intent(Intent.ACTION_SEND).apply {
			putExtra(Intent.EXTRA_STREAM, uri)
			type = mimeType
			addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
			addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
		}

		if (!packageName.isNullOrBlank()) {
			try {
				val directIntent = Intent(shareIntent).apply {
					setPackage(packageName)
				}
				context.startActivity(directIntent)
				return
			} catch (_: ActivityNotFoundException) {
				XLog.i("$packageName did not accept direct ACTION_SEND for $mimeType; falling back to chooser")
			}
		}

		val chooserIntent = Intent.createChooser(shareIntent, "Share Reaction").apply {
			addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
		}
		context.startActivity(chooserIntent)
	}
}
