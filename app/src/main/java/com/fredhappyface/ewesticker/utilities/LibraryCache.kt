package com.fredhappyface.ewesticker.utilities

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Remembers what the last scan learned about every library file (size, modified time and what the
 * validation found), so a reload only has to look at files that are new or changed.
 *
 * It is written with [AtomicFile], so a force-close during a save can never leave a half-written cache.
 */
class LibraryCache private constructor(private val entries: ConcurrentHashMap<String, Entry>) {

	class Entry(val size: Long, val mtime: Long, val status: Int, val detail: String)

	operator fun get(path: String): Entry? = entries[path]

	operator fun set(path: String, entry: Entry) {
		entries[path] = entry
	}

	/** Forgets every file that is no longer in the library. */
	fun retainOnly(paths: Set<String>) {
		entries.keys.retainAll(paths)
	}

	fun save(context: Context) {
		val array = JSONArray()
		for ((path, e) in entries) {
			array.put(JSONArray().put(path).put(e.size).put(e.mtime).put(e.status).put(e.detail))
		}
		val bytes = JSONObject().put("v", VERSION).put("entries", array).toString().toByteArray(Charsets.UTF_8)
		write(file(context), bytes)
	}

	companion object {
		private const val VERSION = 1
		private const val FILE_NAME = "library_cache.json"

		private fun file(context: Context) = File(context.filesDir, FILE_NAME)

		fun load(context: Context): LibraryCache {
			val map = ConcurrentHashMap<String, Entry>()
			try {
				val file = file(context)
				if (file.exists()) {
					val root = JSONObject(String(AtomicFile(file).readFully(), Charsets.UTF_8))
					if (root.optInt("v") == VERSION) {
						val array = root.getJSONArray("entries")
						for (i in 0 until array.length()) {
							val e = array.getJSONArray(i)
							map[e.getString(0)] = Entry(e.getLong(1), e.getLong(2), e.getInt(3), e.optString(4, ""))
						}
					}
				}
			} catch (_: Exception) {
				map.clear() // unreadable cache: everything is simply checked again
			}
			return LibraryCache(map)
		}

		internal fun write(file: File, bytes: ByteArray) {
			val atomic = AtomicFile(file)
			val out = atomic.startWrite()
			try {
				out.write(bytes)
				atomic.finishWrite(out)
			} catch (e: Exception) {
				atomic.failWrite(out)
			}
		}
	}
}

/** One file in the Stickers folder that is not a proper sticker, and why. */
class LibraryWarning(val path: String, val status: Int, val detail: String)

/** The current warnings, kept in their own small file so the home screen can read them instantly. */
object LibraryWarnings {
	private const val FILE_NAME = "library_warnings.json"

	private fun file(context: Context) = File(context.filesDir, FILE_NAME)

	fun save(context: Context, warnings: List<LibraryWarning>) {
		val array = JSONArray()
		for (w in warnings) array.put(JSONArray().put(w.path).put(w.status).put(w.detail))
		LibraryCache.write(file(context), array.toString().toByteArray(Charsets.UTF_8))
	}

	fun load(context: Context): List<LibraryWarning> = try {
		val file = file(context)
		if (!file.exists()) {
			emptyList()
		} else {
			val array = JSONArray(String(AtomicFile(file).readFully(), Charsets.UTF_8))
			val root = MediaStorageManager.getInternalRoot(context)
			List(array.length()) {
				val e = array.getJSONArray(it)
				LibraryWarning(e.getString(0), e.getInt(1), e.optString(2, ""))
			}.filter {
				// Files renamed, moved or deleted inside the app since the last scan are already resolved.
				it.status == MediaValidator.UNSUPPORTED || File(root, it.path).exists()
			}
		}
	} catch (_: Exception) {
		emptyList()
	}
}
