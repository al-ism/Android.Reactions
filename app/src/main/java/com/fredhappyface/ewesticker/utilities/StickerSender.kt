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
		val stickerType = Utils.getMimeType(file) ?: "__unknown__"

		// Audio and video should not be converted to static PNGs; send directly if supported, else share sheet.
		if (stickerType.startsWith("audio/") || stickerType.startsWith("video/")) {
			val directSupported = stickerType in supportedMimes ||
				(stickerType.startsWith("audio/") && "audio/*" in supportedMimes) ||
				(stickerType.startsWith("video/") && "video/*" in supportedMimes)

			if (!directSupported || !doCommitContent(stickerType, file)) {
				openShareSheet(stickerType, file)
			}
			return
		}

		if ((stickerType in supportedMimes || ("image/*" in supportedMimes && stickerType.startsWith("image/")))
			&& stickerType != "image/svg+xml"
		) {
			if (!doCommitContent(stickerType, file)) {
				CoroutineScope(Dispatchers.Main).launch {
					doFallbackCommitContent(stickerType, file)
				}
			}
		} else {
			CoroutineScope(Dispatchers.Main).launch {
				doFallbackCommitContent(stickerType, file)
			}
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
			return InputConnectionCompat.commitContent(
				currentInputConnection,
				currentInputEditorInfo,
				inputContentInfoCompat,
				InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION,
				null,
			)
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
		XLog.i("Opening share sheet for ${file.name} ($mimeType) targeting $packageName")
		val uri = FileProvider.getUriForFile(
			context,
			fileProviderAuthority,
			file,
		)

		val shareIntent = Intent(Intent.ACTION_SEND).apply {
			putExtra(Intent.EXTRA_STREAM, uri)
			type = mimeType
			addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
			if (!packageName.isNullOrBlank()) {
				setPackage(packageName)
			}
		}

		try {
			val chooserIntent = Intent.createChooser(shareIntent, "Share Reaction").apply {
				addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
			}
			context.startActivity(chooserIntent)
		} catch (_: ActivityNotFoundException) {
			shareIntent.setPackage(null)
			val fallbackChooser = Intent.createChooser(shareIntent, "Share Reaction").apply {
				addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
			}
			context.startActivity(fallbackChooser)
		}
	}
}
