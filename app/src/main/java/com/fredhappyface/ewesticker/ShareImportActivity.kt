package com.fredhappyface.ewesticker

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.fredhappyface.ewesticker.utilities.MediaStorageManager
import com.fredhappyface.ewesticker.utilities.Utils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ShareImportActivity : AppCompatActivity() {

	private var sharedUris: List<Uri> = emptyList()
	private var selectedCategory: String = "stickers"
	private var selectedFolder: String = "stickers"
	private var currentFolders: List<String> = emptyList()
	private var singleFileOriginalExt: String = ""

	private val categoryButtons = mutableMapOf<String, TextView>()
	private lateinit var folderSpinner: Spinner
	private lateinit var fileNameInput: EditText
	private lateinit var importButton: Button
	private lateinit var cancelButton: Button
	private lateinit var progressBar: ProgressBar

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)

		sharedUris = extractSharedUris(intent)
		if (sharedUris.isEmpty()) {
			Toast.makeText(this, "No media file received to import.", Toast.LENGTH_SHORT).show()
			finish()
			return
		}

		// Auto-select category based on first shared item
		val firstUri = sharedUris.first()
		val firstMime = contentResolver.getType(firstUri)
		val firstName = MediaStorageManager.queryDisplayName(this, firstUri)
		selectedCategory = Utils.defaultCategoryForMime(firstMime, firstName)
		selectedFolder = selectedCategory

		if (sharedUris.size == 1 && !firstName.isNullOrBlank() && firstName.contains('.')) {
			singleFileOriginalExt = firstName.substringAfterLast('.')
		}

		buildUi(firstName)
		selectCategory(selectedCategory, preferredFolder = selectedCategory)
	}

	private fun extractSharedUris(intent: Intent?): List<Uri> {
		if (intent == null) return emptyList()
		return when (intent.action) {
			Intent.ACTION_SEND -> {
				val uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
				if (uri != null) listOf(uri) else emptyList()
			}
			Intent.ACTION_SEND_MULTIPLE -> {
				IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
					?.filterNotNull()
					?: emptyList()
			}
			else -> emptyList()
		}
	}

	private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

	private fun buildUi(firstName: String?) {
		val scrollView = ScrollView(this).apply {
			isFillViewport = true
		}

		val root = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(20), dp(24), dp(20), dp(24))
		}
		scrollView.addView(root)

		// Title
		root.addView(
			TextView(this).apply {
				text = getString(R.string.share_import_title)
				setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
				setTypeface(null, Typeface.BOLD)
			},
		)

		// Subtitle
		val subtitle = if (sharedUris.size == 1) {
			"File: ${firstName ?: "Shared reaction"}"
		} else {
			"${sharedUris.size} files selected"
		}
		root.addView(
			TextView(this).apply {
				text = subtitle
				setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
				setPadding(0, dp(4), 0, dp(16))
			},
		)

		// Notice if visible root folder hasn't been configured yet
		if (MediaStorageManager.getSavedTreeUri(this) == null) {
			root.addView(
				TextView(this).apply {
					text = "Note: Choose a root folder in Reaktions first if you also want imported files mirrored to your file manager."
					setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
					setTextColor(Color.parseColor("#E65100"))
					setPadding(0, 0, 0, dp(14))
				},
			)
		}

		// Optional file name editor (single file import)
		fileNameInput = EditText(this).apply {
			hint = "File name (optional)"
			setSingleLine(true)
			if (sharedUris.size == 1 && !firstName.isNullOrBlank()) {
				val base = if (firstName.contains('.')) firstName.substringBeforeLast('.') else firstName
				setText(base)
			}
		}
		if (sharedUris.size == 1) {
			root.addView(
				TextView(this).apply {
					text = if (singleFileOriginalExt.isNotEmpty()) {
						"File Name (.$singleFileOriginalExt kept automatically)"
					} else {
						"File Name"
					}
					setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
					setTypeface(null, Typeface.BOLD)
				},
			)
			root.addView(
				fileNameInput,
				LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.MATCH_PARENT,
					LinearLayout.LayoutParams.WRAP_CONTENT,
				).apply {
					bottomMargin = dp(16)
				},
			)
		}

		// Category selector
		root.addView(
			TextView(this).apply {
				text = "Category"
				setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
				setTypeface(null, Typeface.BOLD)
				setPadding(0, 0, 0, dp(8))
			},
		)

		val categoryRow = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			layoutParams = LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.MATCH_PARENT,
				LinearLayout.LayoutParams.WRAP_CONTENT,
			).apply {
				bottomMargin = dp(18)
			}
		}

		val labels = listOf(
			"stickers" to "Stickers",
			"audio" to "Audio",
			"gifs" to "GIFs",
			"video" to "Video",
		)
		for ((catKey, catLabel) in labels) {
			val pill = TextView(this).apply {
				text = catLabel
				gravity = Gravity.CENTER
				setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
				setPadding(dp(8), dp(10), dp(8), dp(10))
				layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
					marginEnd = dp(6)
				}
				setOnClickListener {
					selectCategory(catKey, preferredFolder = catKey)
				}
			}
			categoryButtons[catKey] = pill
			categoryRow.addView(pill)
		}
		root.addView(categoryRow)

		// Target folder header + "+ New Folder" button
		val folderHeader = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
			layoutParams = LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.MATCH_PARENT,
				LinearLayout.LayoutParams.WRAP_CONTENT,
			).apply {
				bottomMargin = dp(6)
			}
		}
		folderHeader.addView(
			TextView(this).apply {
				text = "Target Folder"
				setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
				setTypeface(null, Typeface.BOLD)
				layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
			},
		)
		folderHeader.addView(
			Button(this).apply {
				text = "+ New Folder"
				setOnClickListener { promptNewSubfolder() }
			},
		)
		root.addView(folderHeader)

		// Folder spinner
		folderSpinner = Spinner(this)
		root.addView(
			folderSpinner,
			LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.MATCH_PARENT,
				LinearLayout.LayoutParams.WRAP_CONTENT,
			).apply {
				bottomMargin = dp(20)
			},
		)

		progressBar = ProgressBar(this).apply {
			visibility = View.GONE
		}
		root.addView(
			progressBar,
			LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.WRAP_CONTENT,
				LinearLayout.LayoutParams.WRAP_CONTENT,
			).apply {
				gravity = Gravity.CENTER_HORIZONTAL
				bottomMargin = dp(12)
			},
		)

		// Action buttons
		val actionsRow = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.END
		}
		cancelButton = Button(this).apply {
			text = "Cancel"
			setOnClickListener { finish() }
		}
		importButton = Button(this).apply {
			text = if (sharedUris.size == 1) "Save Reaction" else "Save ${sharedUris.size} Files"
			setOnClickListener { performImport() }
		}
		actionsRow.addView(
			cancelButton,
			LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.WRAP_CONTENT,
				LinearLayout.LayoutParams.WRAP_CONTENT,
			).apply {
				marginEnd = dp(10)
			},
		)
		actionsRow.addView(importButton)
		root.addView(actionsRow)

		setContentView(scrollView)
	}

	private fun styleCategoryPills() {
		for ((cat, pill) in categoryButtons) {
			val selected = (cat == selectedCategory)
			val bg = GradientDrawable().apply {
				cornerRadius = dp(14).toFloat()
				if (selected) {
					setColor(getColor(R.color.accent))
				} else {
					setColor(Color.parseColor("#2A2F3A"))
				}
			}
			pill.background = bg
			pill.setTextColor(if (selected) getColor(R.color.onAccent) else Color.parseColor("#E6EAF0"))
			pill.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
		}
	}

	private fun selectCategory(category: String, preferredFolder: String?) {
		selectedCategory = category
		styleCategoryPills()
		refreshFolderSpinner(preferredFolder ?: category)
	}

	private fun refreshFolderSpinner(targetSelection: String) {
		currentFolders = MediaStorageManager.listFoldersForCategory(this, selectedCategory)
		val displayLabels = currentFolders.map { path ->
			if (path.equals(selectedCategory, ignoreCase = true)) {
				"$path (Main)"
			} else {
				path
			}
		}

		val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, displayLabels).apply {
			setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
		}
		folderSpinner.adapter = adapter
		folderSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
			override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
				if (position in currentFolders.indices) {
					selectedFolder = currentFolders[position]
				}
			}

			override fun onNothingSelected(parent: AdapterView<*>?) {}
		}

		val idx = currentFolders.indexOf(targetSelection).takeIf { it >= 0 } ?: 0
		folderSpinner.setSelection(idx)
		selectedFolder = currentFolders.getOrElse(idx) { selectedCategory }
	}

	private fun promptNewSubfolder() {
		val input = EditText(this).apply {
			hint = "Subfolder name (e.g. memes)"
			setSingleLine(true)
		}
		val container = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(20), dp(12), dp(20), dp(4))
			addView(input)
		}

		AlertDialog.Builder(this)
			.setTitle("New Subfolder")
			.setMessage("Create inside: $selectedFolder/")
			.setView(container)
			.setPositiveButton("Create") { _, _ ->
				val folderName = input.text.toString().trim()
				if (folderName.isEmpty()) {
					Toast.makeText(this, "Folder name cannot be empty.", Toast.LENGTH_SHORT).show()
					return@setPositiveButton
				}
				lifecycleScope.launch(Dispatchers.IO) {
					MediaStorageManager.ensureCategoryDirectories(applicationContext)
					val result = MediaStorageManager.createSubdirectory(
						applicationContext,
						selectedFolder,
						folderName,
					)
					withContext(Dispatchers.Main) {
						result.onSuccess { createdPath ->
							refreshFolderSpinner(createdPath)
							Toast.makeText(this@ShareImportActivity, "Created $createdPath/", Toast.LENGTH_SHORT).show()
						}.onFailure { err ->
							Toast.makeText(this@ShareImportActivity, err.message ?: "Could not create folder", Toast.LENGTH_SHORT).show()
						}
					}
				}
			}
			.setNegativeButton("Cancel", null)
			.show()
	}

	private fun performImport() {
		importButton.isEnabled = false
		cancelButton.isEnabled = false
		progressBar.visibility = View.VISIBLE

		val customSingleName = if (sharedUris.size == 1) {
			val raw = fileNameInput.text.toString().trim()
			if (raw.isNotEmpty() && !raw.contains('.') && singleFileOriginalExt.isNotEmpty()) {
				"$raw.$singleFileOriginalExt"
			} else {
				raw.ifEmpty { null }
			}
		} else {
			null
		}

		val destination = selectedFolder

		lifecycleScope.launch(Dispatchers.IO) {
			MediaStorageManager.ensureCategoryDirectories(applicationContext)
			var importedCount = 0
			for (uri in sharedUris) {
				val res = MediaStorageManager.importUriToFolder(
					applicationContext,
					uri,
					destination,
					preferredFileName = if (sharedUris.size == 1) customSingleName else null,
				)
				if (res.isSuccess) {
					importedCount++
				}
			}

			val totalLocal = MediaStorageManager.countLocalMediaFiles(applicationContext)
			PreferenceManager.getDefaultSharedPreferences(applicationContext)
				.edit()
				.putInt("numStickersImported", totalLocal)
				.apply()

			withContext(Dispatchers.Main) {
				progressBar.visibility = View.GONE
				if (importedCount > 0) {
					Toast.makeText(
						this@ShareImportActivity,
						"Saved $importedCount item(s) to $destination/",
						Toast.LENGTH_LONG,
					).show()
					finish()
				} else {
					Toast.makeText(
						this@ShareImportActivity,
						"Could not import shared file(s).",
						Toast.LENGTH_LONG,
					).show()
					importButton.isEnabled = true
					cancelButton.isEnabled = true
				}
			}
		}
	}
}
