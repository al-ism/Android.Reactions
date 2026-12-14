package com.fredhappyface.ewesticker

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.fredhappyface.ewesticker.utilities.MediaStorageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MediaActionActivity : AppCompatActivity() {

	companion object {
		const val EXTRA_ACTION = "extra_action"
		const val EXTRA_FILE_PATH = "extra_file_path"

		const val ACTION_RENAME = "rename"
		const val ACTION_MOVE = "move"
		const val ACTION_DELETE = "delete"

		fun createIntent(context: Context, action: String, file: File): Intent {
			return Intent(context, MediaActionActivity::class.java).apply {
				putExtra(EXTRA_ACTION, action)
				putExtra(EXTRA_FILE_PATH, file.absolutePath)
				addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
			}
		}
	}

	private var switchingDialog = false

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)

		val action = intent.getStringExtra(EXTRA_ACTION)
		val filePath = intent.getStringExtra(EXTRA_FILE_PATH)
		if (action.isNullOrBlank() || filePath.isNullOrBlank()) {
			finish()
			return
		}

		val file = File(filePath)
		if (!file.exists() || !file.isFile) {
			Toast.makeText(this, "File no longer exists", Toast.LENGTH_SHORT).show()
			finish()
			return
		}

		when (action) {
			ACTION_RENAME -> showRenameDialog(file)
			ACTION_MOVE -> showMoveDialog(file, preselectFolder = null)
			ACTION_DELETE -> showDeleteDialog(file)
			else -> finish()
		}
	}

	private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

	private fun showRenameDialog(file: File) {
		val container = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(20), dp(12), dp(20), dp(4))
		}

		val hintText = TextView(this).apply {
			text = "Current: ${file.name}"
			setPadding(0, 0, 0, dp(8))
		}
		val input = EditText(this).apply {
			setText(file.name)
			setSingleLine(true)
			val dotIndex = file.name.lastIndexOf('.')
			if (dotIndex > 0) {
				setSelection(0, dotIndex)
			} else {
				selectAll()
			}
		}
		container.addView(hintText)
		container.addView(input)

		AlertDialog.Builder(this)
			.setTitle("Rename Media")
			.setView(container)
			.setPositiveButton("Rename") { _, _ ->
				val newName = input.text.toString().trim()
				lifecycleScope.launch(Dispatchers.IO) {
					val result = MediaStorageManager.renameMediaFile(applicationContext, file, newName)
					withContext(Dispatchers.Main) {
						result.onSuccess { renamed ->
							Toast.makeText(
								this@MediaActionActivity,
								"Renamed to ${renamed.name}",
								Toast.LENGTH_SHORT,
							).show()
						}.onFailure { err ->
							Toast.makeText(
								this@MediaActionActivity,
								err.message ?: "Could not rename file",
								Toast.LENGTH_LONG,
							).show()
						}
						finish()
					}
				}
			}
			.setNegativeButton("Cancel") { _, _ -> finish() }
			.setOnCancelListener { finish() }
			.show()
	}

	private fun showMoveDialog(file: File, preselectFolder: String?) {
		val folders = MediaStorageManager.listRelativeFolders(this)
		val internalRoot = MediaStorageManager.getInternalRoot(this)
		val currentFolder = file.parentFile?.let {
			try {
				MediaStorageManager.getRelativePath(internalRoot, it)
			} catch (_: Exception) {
				""
			}
		} ?: ""

		val container = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(20), dp(12), dp(20), dp(4))
		}

		val label = TextView(this).apply {
			text = "Move \"${file.name}\" to:"
			setPadding(0, 0, 0, dp(8))
		}
		val spinner = Spinner(this).apply {
			adapter = ArrayAdapter(
				this@MediaActionActivity,
				android.R.layout.simple_spinner_dropdown_item,
				folders,
			)
		}

		val targetSelect = preselectFolder ?: currentFolder
		val initialIdx = folders.indexOf(targetSelect)
		if (initialIdx >= 0) {
			spinner.setSelection(initialIdx)
		}

		container.addView(label)
		container.addView(spinner)

		switchingDialog = false
		AlertDialog.Builder(this)
			.setTitle("Move Media")
			.setView(container)
			.setPositiveButton("Move") { _, _ ->
				val destination = spinner.selectedItem as? String ?: return@setPositiveButton
				lifecycleScope.launch(Dispatchers.IO) {
					val result = MediaStorageManager.moveMediaFile(applicationContext, file, destination)
					withContext(Dispatchers.Main) {
						result.onSuccess {
							Toast.makeText(
								this@MediaActionActivity,
								"Moved to $destination",
								Toast.LENGTH_SHORT,
							).show()
						}.onFailure { err ->
							Toast.makeText(
								this@MediaActionActivity,
								err.message ?: "Could not move file",
								Toast.LENGTH_LONG,
							).show()
						}
						finish()
					}
				}
			}
			.setNeutralButton("+ New Subfolder") { _, _ ->
				switchingDialog = true
				val parent = spinner.selectedItem as? String ?: "stickers"
				showNewSubfolderForMove(file, parent)
			}
			.setNegativeButton("Cancel") { _, _ -> finish() }
			.setOnCancelListener {
				if (!switchingDialog) finish()
			}
			.show()
	}

	private fun showNewSubfolderForMove(file: File, parentFolder: String) {
		val container = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(20), dp(12), dp(20), dp(4))
		}
		val input = EditText(this).apply {
			hint = "Subfolder name"
			setSingleLine(true)
		}
		container.addView(input)

		AlertDialog.Builder(this)
			.setTitle("New Subfolder inside $parentFolder")
			.setView(container)
			.setPositiveButton("Create") { _, _ ->
				val name = input.text.toString().trim()
				lifecycleScope.launch(Dispatchers.IO) {
					val result = MediaStorageManager.createSubdirectory(applicationContext, parentFolder, name)
					withContext(Dispatchers.Main) {
						result.onSuccess { createdPath ->
							Toast.makeText(
								this@MediaActionActivity,
								"Created $createdPath",
								Toast.LENGTH_SHORT,
							).show()
							showMoveDialog(file, preselectFolder = createdPath)
						}.onFailure { err ->
							Toast.makeText(
								this@MediaActionActivity,
								err.message ?: "Could not create folder",
								Toast.LENGTH_SHORT,
							).show()
							showMoveDialog(file, preselectFolder = parentFolder)
						}
					}
				}
			}
			.setNegativeButton("Back") { _, _ ->
				showMoveDialog(file, preselectFolder = parentFolder)
			}
			.setOnCancelListener {
				showMoveDialog(file, preselectFolder = parentFolder)
			}
			.show()
	}

	private fun showDeleteDialog(file: File) {
		AlertDialog.Builder(this)
			.setTitle("Delete Media")
			.setMessage("Delete \"${file.name}\" from your Reaktions library and storage?")
			.setPositiveButton("Delete") { _, _ ->
				lifecycleScope.launch(Dispatchers.IO) {
					val result = MediaStorageManager.deleteMediaFile(applicationContext, file)
					withContext(Dispatchers.Main) {
						result.onSuccess {
							Toast.makeText(
								this@MediaActionActivity,
								"Deleted ${file.name}",
								Toast.LENGTH_SHORT,
							).show()
						}.onFailure { err ->
							Toast.makeText(
								this@MediaActionActivity,
								err.message ?: "Could not delete file",
								Toast.LENGTH_LONG,
							).show()
						}
						finish()
					}
				}
			}
			.setNegativeButton("Cancel") { _, _ -> finish() }
			.setOnCancelListener { finish() }
			.show()
	}
}
