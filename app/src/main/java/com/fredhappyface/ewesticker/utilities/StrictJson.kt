package com.fredhappyface.ewesticker.utilities

/** A syntax error with the place it was found, so a broken file can be fixed by hand. */
class JsonSyntaxException(message: String, val line: Int, val column: Int) :
	Exception("line $line, column $column: $message")

/**
 * A small, strict JSON reader (RFC 8259). Android's built-in parser silently accepts comments, single
 * quotes and trailing commas, which would hide mistakes in hand-edited files, and it reports no line.
 *
 * Objects become [Map]s, arrays [List]s, integers [Long], other numbers [Double].
 */
object StrictJson {
	private const val MAX_DEPTH = 32

	fun parse(text: String): Any? {
		val parser = Parser(text.removePrefix("\uFEFF")) // editors on Windows add a BOM
		parser.skipSpace()
		val value = parser.readValue(0)
		parser.skipSpace()
		if (!parser.atEnd()) parser.fail("Unexpected text after the end of the data")
		return value
	}

	/** [text] as a JSON string literal. Quotes, backslashes and line breaks are escaped; emoji stay as they are. */
	fun quote(text: String): String {
		val out = StringBuilder(text.length + 2).append('"')
		var i = 0
		while (i < text.length) {
			val c = text[i]
			when {
				c == '"' -> out.append("\\\"")
				c == '\\' -> out.append("\\\\")
				c == '\n' -> out.append("\\n")
				c == '\r' -> out.append("\\r")
				c == '\t' -> out.append("\\t")
				c == '\b' -> out.append("\\b")
				c == '\u000C' -> out.append("\\f")
				c < ' ' || c == '\u2028' || c == '\u2029' -> out.append("\\u%04x".format(c.code))
				Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1]) -> {
					out.append(c).append(text[i + 1]) // a real emoji or other supplementary character
					i++
				}
				Character.isSurrogate(c) -> out.append("\\u%04x".format(c.code)) // unpaired: keep the file valid
				else -> out.append(c)
			}
			i++
		}
		return out.append('"').toString()
	}

	private class Parser(private val s: String) {
		private var i = 0

		fun atEnd() = i >= s.length

		fun fail(message: String, at: Int = i): Nothing {
			val upTo = minOf(at, s.length)
			var line = 1
			var lineStart = 0
			for (k in 0 until upTo) {
				if (s[k] == '\n') {
					line++
					lineStart = k + 1
				}
			}
			throw JsonSyntaxException(message, line, upTo - lineStart + 1)
		}

		fun skipSpace() {
			while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n' || s[i] == '\r')) i++
		}

		fun readValue(depth: Int): Any? {
			if (depth > MAX_DEPTH) fail("Nested too deeply")
			if (atEnd()) fail("The file ends too early")
			return when (val c = s[i]) {
				'{' -> readObject(depth)
				'[' -> readArray(depth)
				'"' -> readString()
				't' -> readWord("true", true)
				'f' -> readWord("false", false)
				'n' -> readWord("null", null)
				'-', in '0'..'9' -> readNumber()
				else -> fail("Unexpected character '$c'")
			}
		}

		private fun readWord(word: String, value: Any?): Any? {
			if (!s.startsWith(word, i)) fail("Unexpected character '${s[i]}'")
			i += word.length
			return value
		}

		private fun readObject(depth: Int): Map<String, Any?> {
			val map = LinkedHashMap<String, Any?>()
			i++
			skipSpace()
			if (!atEnd() && s[i] == '}') {
				i++
				return map
			}
			while (true) {
				skipSpace()
				if (atEnd() || s[i] != '"') fail("Expected a name in quotes")
				val keyAt = i
				val key = readString()
				if (map.containsKey(key)) fail("The name \"$key\" appears twice", keyAt)
				skipSpace()
				if (atEnd() || s[i] != ':') fail("Expected ':' after the name")
				i++
				skipSpace()
				map[key] = readValue(depth + 1)
				skipSpace()
				if (atEnd()) fail("The file ends too early")
				when (s[i]) {
					',' -> i++
					'}' -> {
						i++
						return map
					}
					else -> fail("Expected ',' or '}'")
				}
			}
		}

		private fun readArray(depth: Int): List<Any?> {
			val list = ArrayList<Any?>()
			i++
			skipSpace()
			if (!atEnd() && s[i] == ']') {
				i++
				return list
			}
			while (true) {
				skipSpace()
				list.add(readValue(depth + 1))
				skipSpace()
				if (atEnd()) fail("The file ends too early")
				when (s[i]) {
					',' -> i++
					']' -> {
						i++
						return list
					}
					else -> fail("Expected ',' or ']'")
				}
			}
		}

		private fun readString(): String {
			val out = StringBuilder()
			i++ // opening quote
			while (true) {
				if (atEnd()) fail("The text in quotes is never closed")
				val c = s[i]
				when {
					c == '"' -> {
						i++
						return out.toString()
					}
					c < ' ' -> fail("A line break or control character must be written as \\n or \\uXXXX inside text")
					c == '\\' -> {
						i++
						if (atEnd()) fail("The file ends too early")
						when (val e = s[i]) {
							'"', '\\', '/' -> out.append(e)
							'b' -> out.append('\b')
							'f' -> out.append('\u000C')
							'n' -> out.append('\n')
							'r' -> out.append('\r')
							't' -> out.append('\t')
							'u' -> {
								if (i + 4 >= s.length) fail("Incomplete \\u escape")
								val hex = s.substring(i + 1, i + 5)
								if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) fail("Invalid \\u escape")
								out.append(hex.toInt(16).toChar())
								i += 4
							}
							else -> fail("Invalid escape '\\$e'")
						}
						i++
					}
					else -> {
						out.append(c)
						i++
					}
				}
			}
		}

		private fun readNumber(): Any {
			val start = i
			if (s[i] == '-') i++
			if (atEnd() || s[i] !in '0'..'9') fail("Invalid number")
			if (s[i] == '0') {
				i++
				if (!atEnd() && s[i] in '0'..'9') fail("Numbers cannot start with 0")
			} else {
				while (!atEnd() && s[i] in '0'..'9') i++
			}
			var isInteger = true
			if (!atEnd() && s[i] == '.') {
				isInteger = false
				i++
				if (atEnd() || s[i] !in '0'..'9') fail("Invalid number")
				while (!atEnd() && s[i] in '0'..'9') i++
			}
			if (!atEnd() && (s[i] == 'e' || s[i] == 'E')) {
				isInteger = false
				i++
				if (!atEnd() && (s[i] == '+' || s[i] == '-')) i++
				if (atEnd() || s[i] !in '0'..'9') fail("Invalid number")
				while (!atEnd() && s[i] in '0'..'9') i++
			}
			val text = s.substring(start, i)
			return if (isInteger) text.toLongOrNull() ?: text.toDouble() else text.toDouble()
		}
	}
}
