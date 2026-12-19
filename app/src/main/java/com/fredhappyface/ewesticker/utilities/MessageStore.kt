package com.fredhappyface.ewesticker.utilities

import android.content.Context
import android.system.Os
import com.elvishew.xlog.XLog
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Predefined messages. Every `.json` file inside the `templates` folder is one list, in the same way
 * every folder inside `stickers` is one pack, and lists can sit in sub-folders too.
 *
 * A list is identified by its path without the extension, for example `templates/Quotes` or
 * `templates/Funny/Greetings`. Lists are read only when asked for and remembered until the file changes,
 * so a broken file affects only itself.
 */
object MessageStore {
	const val ROOT = "templates"
	private const val MAX_FILE_BYTES = 2L * 1024 * 1024

	private class Cached(val modified: Long, val size: Long, val parsed: MessageSchema.Parsed)

	private val memory = ConcurrentHashMap<String, Cached>()

	class SaveResult(val saved: Boolean, val mirrored: Boolean)

	fun fileFor(context: Context, pack: String): File =
		File(MediaStorageManager.getInternalRoot(context), "$pack.json")

	fun displayName(pack: String): String = pack.removePrefix("$ROOT/")

	fun isTemplatePath(relPath: String): Boolean = relPath == ROOT || relPath.startsWith("$ROOT/")

	/** Reads one list. Never throws: a file that cannot be used comes back as an error to show. */
	fun load(context: Context, pack: String): MessageSchema.Parsed {
		val file = fileFor(context, pack)
		if (!file.isFile) return MessageSchema.Parsed.Error(MessageSchema.BAD_JSON, "The file is missing")
		val cached = memory[pack]
		if (cached != null && cached.modified == file.lastModified() && cached.size == file.length()) {
			return cached.parsed
		}
		val parsed = read(file)
		memory[pack] = Cached(file.lastModified(), file.length(), parsed)
		return parsed
	}

	private fun read(file: File): MessageSchema.Parsed = try {
		if (file.length() > MAX_FILE_BYTES) {
			MessageSchema.Parsed.Error(MessageSchema.BAD_SCHEMA, "The file is larger than 2 MB")
		} else {
			MessageSchema.parse(file.readText(Charsets.UTF_8))
		}
	} catch (e: Exception) {
		MessageSchema.Parsed.Error(MessageSchema.BAD_JSON, "The file could not be read")
	}

	/** For the library scan: the same check as [load], reported like any other file warning. */
	fun validateFile(file: File): MediaValidator.Result = when (val parsed = read(file)) {
		is MessageSchema.Parsed.Ok -> MediaValidator.Result(MediaValidator.OK)
		is MessageSchema.Parsed.Error -> MediaValidator.Result(parsed.status, parsed.detail)
	}

	/** Every list file, as pack paths such as `templates/Quotes`, sorted by name. */
	fun listPacks(internalRoot: File): List<String> {
		val root = File(internalRoot, ROOT)
		if (!root.isDirectory) return emptyList()
		return root.walkTopDown()
			.filter { it.isFile && !it.name.startsWith(".") && it.extension.equals("json", ignoreCase = true) }
			.map { it.relativeTo(internalRoot).invariantSeparatorsPath.removeSuffix(".json") }
			.sortedBy { it.lowercase() }
			.toList()
	}

	/** Turns what the user typed into a safe relative list name, or null if nothing usable is left. */
	fun cleanName(input: String): String? {
		val parts = input.split('/', '\\')
			.map { part -> part.replace(Regex("[:*?\"<>|\\u0000-\\u001F]"), "").trim().trimStart('.') }
			.filter { it.isNotEmpty() }
		if (parts.isEmpty() || parts.any { it.length > 80 }) return null
		return parts.joinToString("/")
	}

	fun save(context: Context, pack: String, messages: List<Message>): SaveResult {
		val file = fileFor(context, pack)
		val bytes = MessageSchema.serialize(messages).toByteArray(Charsets.UTF_8)
		val parent = file.parentFile ?: return SaveResult(saved = false, mirrored = false)
		parent.mkdirs()
		val tmp = File(parent, ".${file.name}.tmp")
		try {
			FileOutputStream(tmp).use { out ->
				out.write(bytes)
				out.flush()
				out.fd.sync() // on disk before it replaces the old file
			}
			Os.rename(tmp.path, file.path) // all or nothing
		} catch (e: Exception) {
			tmp.delete()
			XLog.e("Could not save $pack", e)
			return SaveResult(saved = false, mirrored = false)
		}
		memory.remove(pack)
		val mirrored = MediaStorageManager.writeVisibleFile(context, pack.substringBeforeLast('/', ROOT), file.name, bytes)
		MediaStorageManager.bumpLibraryVersion(context)
		return SaveResult(saved = true, mirrored = mirrored)
	}

	fun delete(context: Context, pack: String): Boolean {
		val file = fileFor(context, pack)
		memory.remove(pack)
		val removed = !file.exists() || file.delete()
		MediaStorageManager.deleteVisibleFile(context, "$pack.json")
		MediaStorageManager.bumpLibraryVersion(context)
		return removed
	}
}
