package com.fredhappyface.ewesticker.utilities

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.documentfile.provider.DocumentFile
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
	private data class WalkedFile(val doc: DocumentFile, val relativeFolder: String)

	private val packSizes = ConcurrentHashMap<String, AtomicInteger>()
	private val detectedStickers = AtomicInteger(0)
	private val totalStickers = AtomicInteger(0)
	private val discoveredFolders = mutableSetOf<String>()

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

	suspend fun importStickers(stickerDirPath: String): Int {
		XLog.i("Refreshing media library...")
		val internalRoot = MediaStorageManager.getInternalRoot(context)
		internalRoot.deleteRecursively()

		val treeUri = Uri.parse(stickerDirPath)
		MediaStorageManager.ensureCategoryDirectories(context, treeUri)

		withContext(Dispatchers.Main) {
			progressBar.isIndeterminate = true
			progressBar.show()
		}

		XLog.i("Walking $stickerDirPath...")
		val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
		val leafNodes = fileWalk(rootDoc)

		for (folder in discoveredFolders) {
			File(internalRoot, folder).mkdirs()
		}

		if (leafNodes.size > MAX_FILES) {
			XLog.w("Found more than $MAX_FILES items, notify user")
			toaster.setMessage(context.getString(R.string.imported_031, MAX_FILES))
		}

		withContext(Dispatchers.Main) {
			progressBar.isIndeterminate = false
			progressBar.setProgressCompat(0, false)
		}

		val toCopy = leafNodes.take(MAX_FILES)
		withContext(Dispatchers.IO) {
			toCopy.map { item ->
				async {
					importSticker(item)
					reportProgress(toCopy.size)
				}
			}.awaitAll()
		}

		withContext(Dispatchers.Main) {
			progressBar.setProgressCompat(100, true)
		}
		delay(250) // let the bar finish filling before it fades out
		withContext(Dispatchers.Main) {
			progressBar.hide()
		}

		XLog.i("Copied ${totalStickers.get()} / ${detectedStickers.get()}")
		return totalStickers.get()
	}

	private suspend fun importSticker(item: WalkedFile) {
		val sticker = item.doc
		val fileName = sticker.name ?: return
		if (Utils.isIgnoredFile(fileName)) {
			return
		}

		val targetFolder = item.relativeFolder.ifBlank {
			Utils.defaultCategoryForMime(sticker.type, fileName)
		}

		if (!Utils.isSupportedFile(fileName, sticker.type)) {
			XLog.w("'$targetFolder/$fileName' is not a supported format (${sticker.type})")
			toaster.setMessage(
				context.getString(
					R.string.imported_033,
					sticker.type ?: "unknown",
					targetFolder,
					fileName,
				),
			)
			return
		}

		val count = packSizes.computeIfAbsent(targetFolder) { AtomicInteger(0) }.incrementAndGet()
		if (count > MAX_PACK_SIZE) {
			XLog.w("Found more than $MAX_PACK_SIZE items in '$targetFolder'")
			toaster.setMessage(context.getString(R.string.imported_032, MAX_PACK_SIZE, targetFolder))
			return
		}

		val contentResolver = context.contentResolver
		try {
			val inputStream = contentResolver.openInputStream(sticker.uri)
			if (inputStream != null) {
				val destSticker = File(MediaStorageManager.getInternalRoot(context), "$targetFolder/$fileName")
				destSticker.parentFile?.mkdirs()

				withContext(Dispatchers.IO) {
					inputStream.buffered(BUFFER_SIZE).use { input ->
						destSticker.outputStream().buffered(BUFFER_SIZE).use { output ->
							input.copyTo(output)
						}
					}
				}
				totalStickers.incrementAndGet()
			}
		} catch (e: IOException) {
			XLog.e("IOException when copying '$targetFolder/$fileName'!")
			XLog.e(e)
		}
	}

	private fun fileWalk(rootNode: DocumentFile?): List<WalkedFile> {
		val leafNodes = mutableListOf<WalkedFile>()
		val stack = ArrayDeque<Pair<DocumentFile, String>>()

		if (rootNode != null) {
			stack.addLast(rootNode to "")
		}

		while (stack.isNotEmpty() && leafNodes.size < MAX_FILES + 1) {
			val (currentDir, currentRelPath) = stack.removeLast()

			currentDir.listFiles().forEach { child ->
				val childName = child.name ?: return@forEach
				if (childName.startsWith(".") || childName == "__compatSticker__") {
					return@forEach
				}
				if (child.isDirectory) {
					val nextRel = if (currentRelPath.isEmpty()) childName else "$currentRelPath/$childName"
					discoveredFolders.add(nextRel)
					stack.addLast(child to nextRel)
				} else if (child.isFile) {
					leafNodes.add(WalkedFile(child, currentRelPath))
					detectedStickers.incrementAndGet()
					if (leafNodes.size > MAX_FILES) {
						return leafNodes
					}
				}
			}
		}
		return leafNodes
	}
}
