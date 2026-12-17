package com.fredhappyface.ewesticker.utilities

import java.io.File

/**
 * Hand-over from an activity (pick / trim) back to the keyboard: "send this file as soon as the chat
 * shows the keyboard again". The keyboard and the activities share one process, so a plain
 * in-memory holder is enough. It expires so an abandoned request is never sent later by surprise.
 */
object PendingSend {
	private const val MAX_AGE_MS = 2 * 60_000L

	@Volatile
	private var path: String? = null

	@Volatile
	private var requestedAt = 0L

	fun set(file: File) {
		path = file.absolutePath
		requestedAt = System.currentTimeMillis()
	}

	fun hasFresh(): Boolean = path != null && System.currentTimeMillis() - requestedAt <= MAX_AGE_MS

	/** Returns the file to send (once), or null if nothing is pending or it has expired. */
	fun take(): File? {
		val file = if (hasFresh()) path?.let(::File) else null
		path = null
		return file?.takeIf { it.isFile }
	}
}
