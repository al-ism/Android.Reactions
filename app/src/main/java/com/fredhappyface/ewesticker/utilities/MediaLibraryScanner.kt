package com.fredhappyface.ewesticker.utilities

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
	 * Every file is included, even in the "wrong" folder: problems are reported as warnings, never hidden.
	 */
	fun scan(root: File, categoryOf: (String) -> String): LibrarySnapshot {
		if (!root.exists()) return LibrarySnapshot.EMPTY

		val packs = HashMap<String, StickerPack>()
		val all = ArrayList<File>()
		root.walkTopDown()
			.onEnter { it == root || (it.name != SEND_CACHE_DIR && !(it.parentFile == root && it.name == MessageStore.ROOT)) }
			.forEach { dir ->
				if (dir.isDirectory && dir != root) {
					val relPath = MediaStorageManager.getRelativePath(root, dir)
					val pack = StickerPack(dir, relPath)
					if (pack.stickerList.isNotEmpty()) {
						packs[relPath] = pack
						all.addAll(pack.stickerList)
					}
				}
			}

		val byCategory = packs.entries
			.groupBy({ categoryOf(it.key) }, { it.value.stickerList.toList() })
			.mapValues { (_, lists) -> lists.flatten().sortedBy { it.name.lowercase() } }

		return LibrarySnapshot(packs, all, byCategory, MessageStore.listPacks(root))
	}
}
