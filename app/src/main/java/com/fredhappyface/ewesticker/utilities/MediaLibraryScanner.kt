package com.fredhappyface.ewesticker.utilities

import android.content.Context
import com.fredhappyface.ewesticker.model.StickerPack
import java.io.File

/** Immutable result of scanning the library folder. Safe to build off the main thread. */
class LibrarySnapshot(
	val packs: Map<String, StickerPack>,
	val allFiles: List<File>,
	/** Every file of a category, already sorted by name (used by the per-category "All" tab). */
	val allByCategory: Map<String, List<File>>,
	/** Pack paths of the message lists (`templates/Quotes`), shown as their own section. */
	val messagePacks: List<String> = emptyList(),
) {
	companion object {
		val EMPTY = LibrarySnapshot(emptyMap(), emptyList(), emptyMap())
	}
}

object MediaLibraryScanner {

	/**
	 * Walks [root], skipping the send cache and the message lists, and groups files into folders ("packs").
	 *
	 * The Stickers section is strict: only files that really are sticker images are included. Anything
	 * else is left out here and explained in the warning panel (see [LibraryWarnings]).
	 */
	fun scan(context: Context, root: File, categoryOf: (String) -> String): LibrarySnapshot {
		if (!root.exists()) return LibrarySnapshot.EMPTY

		val cache by lazy { LibraryCache.load(context) }
		fun isSendableSticker(file: File, packPath: String): Boolean {
			val status = cache["$packPath/${file.name}"]?.status ?: MediaValidator.validateSticker(file).status
			return status == MediaValidator.OK
		}

		val packs = HashMap<String, StickerPack>()
		val all = ArrayList<File>()
		root.walkTopDown()
			.onEnter { it == root || (it.name != SEND_CACHE_DIR && !(it.parentFile == root && it.name == MessageStore.ROOT)) }
			.forEach { dir ->
				if (dir.isDirectory && dir != root) {
					val relPath = MediaStorageManager.getRelativePath(root, dir)
					val strict = relPath == "stickers" || relPath.startsWith("stickers/")
					val pack = StickerPack(dir, relPath) { file -> !strict || isSendableSticker(file, relPath) }
					if (pack.stickerList.isNotEmpty()) {
						packs[relPath] = pack
						all.addAll(pack.stickerList)
					}
				}
			}

		val byCategory = packs.entries
			.groupBy({ categoryOf(it.key) }, { it.value.stickerList.toList() })
			.mapValues { (_, lists) -> lists.flatten().sortedBy { it.name.lowercase() } }

		val skipped = LibraryWarnings.load(context).map { it.path }.toSet()
		val messagePacks = MessageStore.listPacks(root).filter { "$it.json" !in skipped }

		return LibrarySnapshot(packs, all, byCategory, messagePacks)
	}
}
