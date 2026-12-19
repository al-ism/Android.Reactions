package com.fredhappyface.ewesticker.utilities

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.elvishew.xlog.XLog
import com.fredhappyface.ewesticker.R
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

private const val MAX_FILES = 16384
private const val MAX_PACK_SIZE = 2048
private const val BUFFER_SIZE = 64 * 1024 // 64 KB

class StickerImporter(
	private val context: Context,
	private val toaster: Toaster,
	private val progressBar: LinearProgressIndicator,
) {
	/** What a file is checked for after it is copied. */
	private enum class Check { NONE, STICKER, MESSAGE_LIST }

	private class Planned(val item: SourceFile, val relPath: String, val check: Check)

	private val mainHandler = Handler(Looper.getMainLooper())
	private val completed = AtomicInteger(0)
	private val lastShownPercent = AtomicInteger(-1)

	/**
	 * Files finish in parallel and in any order, so progress is derived from a completed counter,
	 * and only ever moves forward. Updates are posted only when the whole percent changes, which
	 * keeps the bar smooth instead of flooding the UI thread with thousands of redraws.
	 */
	private fun reportProgress(totalCount: Int) {
		if (totalCount <= 0) return
		val percent = completed.incrementAndGet() * 100 / totalCount
		if (percent > lastShownPercent.getAndUpdate { maxOf(it, percent) }) {
			mainHandler.post {
				if (percent >= progressBar.progress) {
					progressBar.setProgressCompat(percent, true)
				}
			}
		}
	}

	private suspend fun showIndeterminate() = withContext(Dispatchers.Main) {
		progressBar.isIndeterminate = true
		progressBar.show()
	}

	private suspend fun finishProgress() {
		val determinate = withContext(Dispatchers.Main) {
			if (!progressBar.isIndeterminate) progressBar.setProgressCompat(100, true)
			!progressBar.isIndeterminate
		}
		if (determinate) delay(250) // let the bar finish filling before it fades out
		withContext(Dispatchers.Main) { progressBar.hide() }
	}

	/**
	 * Brings the app's private copy of the library in line with the root folder, touching only what
	 * changed: new and modified files are copied and checked, deleted ones are removed, and
	 * everything else is skipped. Returns the number of media files now in the library.
	 */
	suspend fun importStickers(stickerDirPath: String): Int {
		XLog.i("Refreshing media library...")
		val internalRoot = MediaStorageManager.getInternalRoot(context)
		val treeUri = Uri.parse(stickerDirPath)
		MediaStorageManager.ensureCategoryDirectories(context, treeUri)
		showIndeterminate()

		XLog.i("Walking $stickerDirPath...")
		val walked = try {
			withContext(Dispatchers.IO) { SafWalker.walk(context, treeUri, MAX_FILES) }
		} catch (e: Exception) {
			// Never delete anything when the folder could not be read.
			XLog.e("Could not read the root folder", e)
			toaster.setMessage(context.getString(R.string.imported_035))
			withContext(Dispatchers.Main) { progressBar.hide() }
			return MediaStorageManager.countInternalMediaFiles(context)
		}

		if (walked.files.size > MAX_FILES) {
			XLog.w("Found more than $MAX_FILES items, notify user")
			toaster.setMessage(context.getString(R.string.imported_031, MAX_FILES))
		}

		val cache = LibraryCache.load(context)
		val expected = HashSet<String>()
		val warnings = ArrayList<LibraryWarning>()
		val toCopy = ArrayList<Planned>()
		val packSizes = HashMap<String, Int>()

		for (item in walked.files.take(MAX_FILES)) {
			val isMessageList = MessageStore.isTemplatePath(item.relFolder)
			if (!isMessageList && Utils.isIgnoredFile(item.name)) continue
			val folder = item.relFolder.ifBlank { Utils.defaultCategoryForMime(item.mime, item.name) }
			val inStickers = folder == "stickers" || folder.startsWith("stickers/")
			val check = when {
				inStickers -> Check.STICKER
				isMessageList -> Check.MESSAGE_LIST
				else -> Check.NONE
			}
			val supported = if (isMessageList) {
				item.name.endsWith(".json", ignoreCase = true)
			} else {
				Utils.isSupportedFile(item.name, item.mime)
			}

			if (!supported) {
				XLog.w("'$folder/${item.name}' is not a supported format (${item.mime})")
				if (check != Check.NONE) {
					warnings += LibraryWarning("$folder/${item.name}", MediaValidator.UNSUPPORTED, "")
				} else {
					toaster.setMessage(
						context.getString(R.string.imported_033, item.mime ?: "unknown", folder, item.name),
					)
				}
				continue
			}

			val count = (packSizes[folder] ?: 0) + 1
			packSizes[folder] = count
			if (!isMessageList && count > MAX_PACK_SIZE) {
				if (count == MAX_PACK_SIZE + 1) {
					XLog.w("Found more than $MAX_PACK_SIZE items in '$folder'")
					toaster.setMessage(context.getString(R.string.imported_032, MAX_PACK_SIZE, folder))
				}
				continue
			}

			val relPath = "$folder/${item.name}"
			expected += relPath
			val cached = cache[relPath]
			val dest = File(internalRoot, relPath)
			val unchanged = cached != null && item.size >= 0 && item.lastModified > 0 &&
				cached.size == item.size && cached.mtime == item.lastModified &&
				dest.isFile && dest.length() == item.size

			if (unchanged && cached != null) {
				if (check != Check.NONE && cached.status != MediaValidator.OK) {
					warnings += LibraryWarning(relPath, cached.status, cached.detail)
				}
			} else {
				toCopy += Planned(item, relPath, check)
			}
		}

		withContext(Dispatchers.IO) {
			for (folder in walked.folders) File(internalRoot, folder).mkdirs()
		}
		XLog.i("${expected.size} items, ${toCopy.size} new or changed")

		val failed = ConcurrentHashMap.newKeySet<String>()
		val flagged = ConcurrentHashMap<String, LibraryWarning>()
		if (toCopy.isNotEmpty()) {
			withContext(Dispatchers.Main) {
				progressBar.isIndeterminate = false
				progressBar.setProgressCompat(0, false)
			}
			withContext(Dispatchers.IO) {
				toCopy.map { planned ->
					async {
						copyAndCheck(planned, internalRoot, cache, failed, flagged)
						reportProgress(toCopy.size)
					}
				}.awaitAll()
			}
		}
		warnings += flagged.values

		withContext(Dispatchers.IO) {
			removeStale(internalRoot, expected, walked.folders)
			cache.retainOnly(expected)
			cache.save(context)
			LibraryWarnings.save(context, warnings.sortedBy { it.path.lowercase() })
		}
		finishProgress()

		val total = expected.size - failed.size
		XLog.i("Library now holds $total items (${warnings.size} warnings)")
		return total
	}

	private fun copyAndCheck(
		planned: Planned,
		internalRoot: File,
		cache: LibraryCache,
		failed: MutableSet<String>,
		flagged: MutableMap<String, LibraryWarning>,
	) {
		val dest = File(internalRoot, planned.relPath)
		val partial = File(dest.parentFile, ".${dest.name}.part")
		try {
			dest.parentFile?.mkdirs()
			val input = context.contentResolver.openInputStream(planned.item.uri)
				?: throw IOException("Could not open ${planned.relPath}")
			input.buffered(BUFFER_SIZE).use { source ->
				partial.outputStream().buffered(BUFFER_SIZE).use { source.copyTo(it) }
			}
			Files.move(partial.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)

			val result = when (planned.check) {
				Check.STICKER -> MediaValidator.validateSticker(dest)
				Check.MESSAGE_LIST -> MessageStore.validateFile(dest)
				Check.NONE -> MediaValidator.Result(MediaValidator.OK)
			}
			cache[planned.relPath] = LibraryCache.Entry(
				planned.item.size.takeIf { it >= 0 } ?: dest.length(),
				planned.item.lastModified,
				result.status,
				result.detail,
			)
			if (result.status != MediaValidator.OK) {
				flagged[planned.relPath] = LibraryWarning(planned.relPath, result.status, result.detail)
			}
		} catch (e: IOException) {
			partial.delete()
			failed += planned.relPath
			XLog.e("IOException when copying '${planned.relPath}'!")
			XLog.e(e)
		}
	}

	/** Deletes private copies of files that were removed from the root folder, and empty folders. */
	private fun removeStale(internalRoot: File, expected: Set<String>, folders: Set<String>) {
		internalRoot.walkBottomUp().forEach { file ->
			if (file == internalRoot) return@forEach
			val rel = file.relativeTo(internalRoot).invariantSeparatorsPath
			if (rel == SEND_CACHE_DIR || rel.startsWith("$SEND_CACHE_DIR/")) return@forEach
			if (file.isFile) {
				if (rel !in expected) file.delete()
			} else if (file.isDirectory && rel !in folders && rel !in Utils.CATEGORIES && rel != MessageStore.ROOT) {
				file.delete() // only succeeds when the folder is empty
			}
		}
	}
}
