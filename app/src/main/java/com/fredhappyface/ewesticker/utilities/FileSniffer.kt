package com.fredhappyface.ewesticker.utilities

/** Recognises a file's real type from its first bytes, ignoring what its name claims. */
object FileSniffer {
	enum class Kind(val label: String, val isImage: Boolean) {
		PNG("PNG", true),
		JPEG("JPEG", true),
		GIF("GIF", true),
		WEBP("WebP", true),
		BMP("BMP", true),
		AVIF("AVIF", true),
		SVG("SVG", true),
		VIDEO("video", false),
		AUDIO("audio", false),
		UNKNOWN("unknown", false),
	}

	private val AVIF_BRANDS = setOf("avif", "avis", "heic", "heix", "heif", "mif1", "msf1")
	private val AUDIO_BRANDS = setOf("M4A ", "M4B ", "M4P ")

	/** The kind a (lower-case) file extension promises, or null when it promises nothing specific. */
	fun kindForExtension(ext: String): Kind? = when (ext) {
		"png", "apng" -> Kind.PNG
		"jpg", "jpeg", "jfif" -> Kind.JPEG
		"gif" -> Kind.GIF
		"webp" -> Kind.WEBP
		"bmp" -> Kind.BMP
		"avif" -> Kind.AVIF
		"svg" -> Kind.SVG
		else -> null
	}

	fun sniff(head: ByteArray, length: Int = head.size): Kind {
		val n = minOf(length, head.size)
		fun b(i: Int) = if (i in 0 until n) head[i].toInt() and 0xFF else -1
		fun has(offset: Int, text: String) = text.indices.all { b(offset + it) == text[it].code }

		return when {
			b(0) == 0x89 && has(1, "PNG") -> Kind.PNG
			b(0) == 0xFF && b(1) == 0xD8 && b(2) == 0xFF -> Kind.JPEG
			has(0, "GIF8") -> Kind.GIF
			has(0, "RIFF") && has(8, "WEBP") -> Kind.WEBP
			has(0, "RIFF") && has(8, "WAVE") -> Kind.AUDIO
			has(0, "RIFF") && has(8, "AVI ") -> Kind.VIDEO
			has(4, "ftyp") -> {
				val brand = if (n >= 12) String(head, 8, 4, Charsets.ISO_8859_1) else ""
				when {
					brand in AVIF_BRANDS -> Kind.AVIF
					brand in AUDIO_BRANDS -> Kind.AUDIO
					else -> Kind.VIDEO
				}
			}
			b(0) == 0x1A && b(1) == 0x45 && b(2) == 0xDF && b(3) == 0xA3 -> Kind.VIDEO // Matroska / WebM
			has(0, "OggS") || has(0, "fLaC") || has(0, "ID3") -> Kind.AUDIO
			b(0) == 0xFF && (b(1) and 0xE0) == 0xE0 -> Kind.AUDIO // MP3 / AAC frame sync
			has(0, "BM") && b(14) in setOf(12, 40, 52, 56, 64, 108, 124) && b(15) == 0 -> Kind.BMP
			looksLikeSvg(head, n) -> Kind.SVG
			else -> Kind.UNKNOWN
		}
	}

	private fun looksLikeSvg(head: ByteArray, n: Int): Boolean {
		var i = 0
		if (n >= 3 && head[0] == 0xEF.toByte() && head[1] == 0xBB.toByte() && head[2] == 0xBF.toByte()) i = 3
		while (i < n && head[i].toInt().toChar().isWhitespace()) i++
		if (i >= n || head[i] != '<'.code.toByte()) return false
		return String(head, i, n - i, Charsets.ISO_8859_1).contains("<svg", ignoreCase = true)
	}
}
