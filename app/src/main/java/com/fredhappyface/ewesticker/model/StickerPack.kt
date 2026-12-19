package com.fredhappyface.ewesticker.model

import java.io.File

class StickerPack(
	packDir: File,
	internal val displayPath: String = packDir.name,
	accept: (File) -> Boolean = { true },
) {
	private val stickers: Array<File>? =
		packDir.listFiles { obj: File -> obj.isFile && !obj.name.startsWith(".") && accept(obj) }?.sortedArray()

	internal val name: String = packDir.name

	internal val category: String = displayPath.substringBefore('/').lowercase()

	val stickerList: Array<File>
		get() = this.stickers ?: arrayOf()

	val thumbSticker: File?
		get() = this.stickers?.firstOrNull()
}
