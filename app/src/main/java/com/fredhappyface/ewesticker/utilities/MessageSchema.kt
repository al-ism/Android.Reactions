package com.fredhappyface.ewesticker.utilities

import java.util.Random

/** One predefined text. [label] is an optional short title; [text] is what gets sent. */
class Message(val id: String, val label: String, val text: String)

/**
 * The format of a message list file:
 *
 *     { "schemaVersion": 1, "messages": [ { "id": "k3f9a2", "label": "Optional title", "text": "What is sent" } ] }
 *
 * Reading is strict: anything that does not match is reported with where and why, never guessed at.
 */
object MessageSchema {
	const val VERSION = 1L
	const val MAX_MESSAGES = 500
	const val MAX_TEXT = 4000
	const val MAX_LABEL = 100

	/** Same numbering as the other library warnings (see [MediaValidator]). */
	const val BAD_JSON = 8
	const val BAD_SCHEMA = 9

	sealed class Parsed {
		class Ok(val messages: List<Message>) : Parsed()
		class Error(val status: Int, val detail: String) : Parsed()
	}

	fun parse(text: String): Parsed {
		val root = try {
			StrictJson.parse(text)
		} catch (e: JsonSyntaxException) {
			return Parsed.Error(BAD_JSON, e.message ?: "Invalid JSON")
		}

		fun bad(detail: String) = Parsed.Error(BAD_SCHEMA, detail)

		if (root !is Map<*, *>) return bad("The file must contain one { } object")
		when (val version = root["schemaVersion"]) {
			null -> return bad("\"schemaVersion\" is missing")
			VERSION -> {}
			is Long -> return bad("schemaVersion $version is not supported (this app reads version $VERSION)")
			else -> return bad("\"schemaVersion\" must be a whole number")
		}
		val list = root["messages"] as? List<*> ?: return bad("\"messages\" must be a list")
		if (list.size > MAX_MESSAGES) return bad("More than $MAX_MESSAGES messages in one list")

		val seen = HashSet<String>()
		val messages = ArrayList<Message>(list.size)
		for ((index, item) in list.withIndex()) {
			val at = "messages[$index]"
			if (item !is Map<*, *>) return bad("$at must be an object { }")
			val id = item["id"]
			if (id !is String || id.isBlank()) return bad("$at.id must be non-empty text")
			if (!seen.add(id)) return bad("$at.id \"$id\" is used twice")
			val body = item["text"]
			if (body !is String || body.isBlank()) return bad("$at.text must be non-empty text")
			if (body.length > MAX_TEXT) return bad("$at.text is longer than $MAX_TEXT characters")
			val label = item["label"]
			if (label != null && label !is String) return bad("$at.label must be text")
			if (label is String && label.length > MAX_LABEL) return bad("$at.label is longer than $MAX_LABEL characters")
			messages += Message(id, (label as String?).orEmpty(), body)
		}
		return Parsed.Ok(messages)
	}

	/** Readable, standard JSON. Every value goes through [StrictJson.quote], so nothing needs to be banned. */
	fun serialize(messages: List<Message>): String {
		val out = StringBuilder()
		out.append("{\n  \"schemaVersion\": ").append(VERSION).append(",\n  \"messages\": [")
		messages.forEachIndexed { index, m ->
			out.append(if (index == 0) "\n" else ",\n")
			out.append("    {\n")
			out.append("      \"id\": ").append(StrictJson.quote(m.id)).append(",\n")
			out.append("      \"label\": ").append(StrictJson.quote(m.label)).append(",\n")
			out.append("      \"text\": ").append(StrictJson.quote(m.text)).append("\n")
			out.append("    }")
		}
		out.append(if (messages.isEmpty()) "]\n}\n" else "\n  ]\n}\n")
		return out.toString()
	}

	/** A short random id that is not in [existing]. */
	fun newId(existing: Set<String>, random: Random = Random()): String {
		while (true) {
			// 36^8 values, so the id is always exactly 8 characters.
			val id = java.lang.Long.toString(Math.floorMod(random.nextLong(), 2_821_109_907_456L), 36).padStart(8, '0')
			if (id !in existing) return id
		}
	}
}
