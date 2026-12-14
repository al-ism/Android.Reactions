package com.fredhappyface.ewesticker.utilities

import android.content.ActivityNotFoundException
import android.content.ClipDescription
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import coil.ImageLoader
import coil.request.ImageRequest
import com.elvishew.xlog.XLog
import com.fredhappyface.ewesticker.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

class StickerSender(
	private val context: Context,
	private val toaster: Toaster,
	private val internalDir: File,
	private val currentInputConnection: InputConnection?,
	private val currentInputEditorInfo: EditorInfo?,
	private val compatCache: Cache,
	private val imageLoader: ImageLoader,
	private val isPngFallback: Boolean,
) {

	private val supportedMimes = this.currentInputEditorInfo?.contentMimeTypes ?: emptyArray()
	private val packageName = this.currentInputEditorInfo?.packageName
	private val fileProviderAuthority = "${context.packageName}.inputcontent"

	init {
		XLog.i("Connecting to $packageName which supports [${supportedMimes.joinToString(", ")}]")
	}

	private fun showToast(message: String) {
		CoroutineScope(Dispatchers.Main).launch {
			toaster.toast(message)
		}
	}

	private fun isAnimatedWebp(file: File): Boolean {
		return try {
			file.inputStream().use { input ->
				val buf = ByteArray(512)
				val len = input.read(buf)
				if (len < 21) return false
				val riff = String(buf, 0, 4, Charsets.US_ASCII)
				val webp = String(buf, 8, 4, Charsets.US_ASCII)
				if (riff != "RIFF" || webp != "WEBP") return false
				val chunk = String(buf, 12, 4, Charsets.US_ASCII)
				if (chunk == "VP8X" && (buf[20].toInt() and 0x02) != 0) {
					return true
				}
				for (i in 12..(len - 4)) {
					if (buf[i] == 'A'.code.toByte() &&
						buf[i + 1] == 'N'.code.toByte() &&
						buf[i + 2] == 'I'.code.toByte() &&
						buf[i + 3] == 'M'.code.toByte()
					) {
						return true
					}
				}
				false
			}
		} catch (_: Exception) {
			false
		}
	}

	private suspend fun createCompatSticker(file: File): File? {
		val compatStickerName = file.hashCode().toString()
		val compatSticker = File(internalDir, "__compatSticker__/$compatStickerName.png")

		if (!compatSticker.exists()) {
			XLog.i("Create a fallback png sticker '__compatSticker__/$compatStickerName.png'")

			compatSticker.parentFile?.mkdirs()
			try {
				val request = ImageRequest.Builder(context)
					.data(file)
					.target { result ->
						val bitmap = result.toBitmap()
						bitmap.compress(
							Bitmap.CompressFormat.PNG,
							90,
							FileOutputStream(compatSticker),
						)
					}
					.build()
				imageLoader.execute(request)
			} catch (ignore: IOException) {
				showToast(context.getString(R.string.fallback_041))
				return null
			}
		}

		compatCache.add(compatStickerName)?.let {
			File(internalDir, "__compatSticker__/$it.png").delete()
		}

		return compatSticker
	}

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

		val isAnimated = stickerType == "image/gif" ||
			(stickerType == "image/webp" && isAnimatedWebp(file))

		XLog.i("Preparing ${file.name} (mime=$stickerType, animated=$isAnimated) for $packageName")

		if (stickerType == "image/webp") {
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
		} else if ((stickerType in supportedMimes || ("image/*" in supportedMimes && stickerType.startsWith("image/")))
			&& stickerType != "image/svg+xml"
		) {
			if (doCommitContent(stickerType, file)) {
				return
			}
		}

		// Never flatten animated GIF or animated WebP into a static PNG
		if (isAnimated) {
			XLog.i("Skipping static PNG fallback for animated ${file.name}; using share intent")
			openShareSheet(stickerType, file)
			return
		}

		CoroutineScope(Dispatchers.Main).launch {
			doFallbackCommitContent(stickerType, file)
		}
	}

	private fun doCommitContent(mimeType: String, file: File): Boolean {
		XLog.i("Sending ${file.name} ($mimeType) to ${this.packageName}")
		val inputContentInfoCompat = InputContentInfoCompat(
			FileProvider.getUriForFile(
				context,
				fileProviderAuthority,
				file,
			),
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
