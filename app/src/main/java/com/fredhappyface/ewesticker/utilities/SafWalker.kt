package com.fredhappyface.ewesticker.utilities

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document

/** A file found in the user's root folder, with everything the scan needs already in hand. */
class SourceFile(
	val uri: Uri,
	val name: String,
	val mime: String?,
	val size: Long,
	val lastModified: Long,
	val relFolder: String,
)

/**
 * Lists a SAF folder tree with one query per folder that returns name, type, size and modified
 * time together. `DocumentFile` does one query per property per file, which is what made large
 * libraries slow to scan.
 */
object SafWalker {
	class Result(val files: List<SourceFile>, val folders: Set<String>)

	private val PROJECTION = arrayOf(
		Document.COLUMN_DOCUMENT_ID,
		Document.COLUMN_DISPLAY_NAME,
		Document.COLUMN_MIME_TYPE,
		Document.COLUMN_SIZE,
		Document.COLUMN_LAST_MODIFIED,
	)

	/** Stops after [limit] + 1 files, so callers can tell the library is over the limit. */
	fun walk(context: Context, treeUri: Uri, limit: Int): Result {
		val resolver = context.contentResolver
		val files = ArrayList<SourceFile>()
		val folders = LinkedHashSet<String>()
		val stack = ArrayDeque<Pair<String, String>>()
		stack.addLast(DocumentsContract.getTreeDocumentId(treeUri) to "")

		while (stack.isNotEmpty() && files.size <= limit) {
			val (docId, relPath) = stack.removeLast()
			val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
			val cursor = resolver.query(childrenUri, PROJECTION, null, null, null)
				?: throw IllegalStateException("The folder could not be listed")
			cursor.use {
				while (it.moveToNext() && files.size <= limit) {
					val id = it.getString(0) ?: continue
					val name = it.getString(1) ?: continue
					if (name.startsWith(".") || name == SEND_CACHE_DIR) continue
					val mime = it.getString(2)
					if (mime == Document.MIME_TYPE_DIR) {
						val next = if (relPath.isEmpty()) name else "$relPath/$name"
						folders.add(next)
						stack.addLast(id to next)
					} else {
						files.add(
							SourceFile(
								uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id),
								name = name,
								mime = mime,
								size = if (it.isNull(3)) -1L else it.getLong(3),
								lastModified = if (it.isNull(4)) 0L else it.getLong(4),
								relFolder = relPath,
							),
						)
					}
				}
			}
		}
		return Result(files, folders)
	}
}
