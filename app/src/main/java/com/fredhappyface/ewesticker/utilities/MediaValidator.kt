package com.fredhappyface.ewesticker.utilities

import android.graphics.BitmapFactory
import java.io.File

/** Checks that a file in the Stickers folder really is a sticker image. */
object MediaValidator {
	const val OK = 0
	const val VIDEO = 1
	const val AUDIO = 2
	const val NOT_IMAGE = 3
	const val MISMATCH = 4
	const val EMPTY = 5
	const val UNREADABLE = 6
	const val UNSUPPORTED = 7
	const val BAD_JSON = MessageSchema.BAD_JSON
	const val BAD_SCHEMA = MessageSchema.BAD_SCHEMA

	class Result(val status: Int, val detail: String = "")

	private const val HEAD_BYTES = 512

	/** Reads at most a few hundred bytes, plus the image header for dimensions. */
	fun validateSticker(file: File): Result {
		if (file.length() == 0L) return Result(EMPTY)

		val head = ByteArray(HEAD_BYTES)
		val read = try {
			file.inputStream().use { it.read(head) }
		} catch (_: Exception) {
			return Result(UNREADABLE)
		}
		val kind = FileSniffer.sniff(head, maxOf(read, 0))

		return when {
			kind == FileSniffer.Kind.VIDEO -> Result(VIDEO)
			kind == FileSniffer.Kind.AUDIO -> Result(AUDIO)
			!kind.isImage -> Result(NOT_IMAGE)
			else -> {
				val promised = FileSniffer.kindForExtension(file.extension.lowercase())
				when {
					promised != null && promised != kind -> Result(MISMATCH, kind.label)
					!hasReadableDimensions(file, kind) -> Result(UNREADABLE)
					else -> Result(OK)
				}
			}
		}
	}

	private fun hasReadableDimensions(file: File, kind: FileSniffer.Kind): Boolean {
		// Vector and very new formats can't be measured on every Android version; trust the header.
		if (kind == FileSniffer.Kind.SVG || kind == FileSniffer.Kind.AVIF) return true
		val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
		BitmapFactory.decodeFile(file.path, options)
		return options.outWidth > 0 && options.outHeight > 0
	}
}
