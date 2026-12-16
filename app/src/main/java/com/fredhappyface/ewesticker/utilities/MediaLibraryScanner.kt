package com.fredhappyface.ewesticker.utilities

import com.fredhappyface.ewesticker.model.StickerPack
import java.io.File

/** Immutable result of scanning the library folder. Safe to build off the main thread. */
class LibrarySnapshot(
	val packs: Map<String, StickerPack>,
	val allFiles: List<File>,
	/** Every file of a category, already sorted by name (used by the per-category "All" tab). */
	val allByCategory: Map<String, List<File>>,
) {
	companion object {
		val EMPTY = LibrarySnapshot(emptyMap(), emptyList(), emptyMap())
	}
}

object MediaLibraryScanner {

	/** Walks [root], skipping the send cache, and groups files into folders ("packs"). */
	fun scan(root: File, categoryOf: (String) -> String): LibrarySnapshot {
		if (!root.exists()) return LibrarySnapshot.EMPTY

		val packs = HashMap<String, StickerPack>()
		val all = ArrayList<File>()
		root.walkTopDown()
			.onEnter { it == root || it.name != SEND_CACHE_DIR }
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

		return LibrarySnapshot(packs, all, byCategory)
	}
}
