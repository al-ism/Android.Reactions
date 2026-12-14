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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import coil.load
import com.fredhappyface.ewesticker.utilities.MediaStorageManager
import com.fredhappyface.ewesticker.utilities.Utils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ShareImportActivity : AppCompatActivity() {
	private var sharedUris: List<Uri> = emptyList()
	private var selectedCategory: String = "stickers"
	private var folderOptions: List<String> = emptyList()

	private lateinit var categorySpinner: Spinner
	private lateinit var folderSpinner: Spinner
	private lateinit var fileNameInput: EditText
	private lateinit var saveButton: Button

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)

		sharedUris = extractSharedUris(intent)
		if (sharedUris.isEmpty()) {
			Toast.makeText(this, "No media found to import", Toast.LENGTH_SHORT).show()
			finish()
			return
		}

		MediaStorageManager.ensureCategoryDirectories(this)

		val firstUri = sharedUris.first()
		val firstMime = contentResolver.getType(firstUri) ?: intent.type
		val firstName = MediaStorageManager.queryDisplayName(this, firstUri)
		selectedCategory = Utils.defaultCategoryForMime(firstMime, firstName)

		buildUi(firstUri, firstMime, firstName)
	}

	private fun dp(value: Int): Int {
		return (value * resources.displayMetrics.density).toInt()
	}

	private fun extractSharedUris(incoming: Intent?): List<Uri> {
		if (incoming == null) return emptyList()
		return when (incoming.action) {
			Intent.ACTION_SEND -> {
				val single = IntentCompat.getParcelableExtra(incoming, Intent.EXTRA_STREAM, Uri::class.java)
				if (single != null) listOf(single) else emptyList()
			}
			Intent.ACTION_SEND_MULTIPLE -> {
				IntentCompat.getParcelableArrayListExtra(incoming, Intent.EXTRA_STREAM, Uri::class.java)
					?.toList()
					?: emptyList()
			}
			else -> emptyList()
		}
	}

	private fun buildUi(firstUri: Uri, firstMime: String?, firstName: String?) {
		val scroll = ScrollView(this)
		val root = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(20), dp(24), dp(20), dp(24))
		}
		scroll.addView(root)

		val title = TextView(this).apply {
			text = getString(R.string.share_import_title)
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
			setTypeface(null, Typeface.BOLD)
		}
		root.addView(title)

		val subtitle = TextView(this).apply {
			text = if (sharedUris.size == 1) {
				"Importing 1 item (${firstMime ?: "media"})"
			} else {
				"Importing ${sharedUris.size} items"
			}
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
			setPadding(0, dp(4), 0, dp(14))
		}
		root.addView(subtitle)

		val isWebpImport = sharedUris.any { uri ->
			val mime = (contentResolver.getType(uri) ?: intent.type)?.lowercase()
			val name = MediaStorageManager.queryDisplayName(this, uri)?.lowercase()
			mime == "image/webp" || name?.endsWith(".webp") == true
		}

		if (isWebpImport) {
			val webpNotice = TextView(this).apply {
				text = getString(R.string.whatsapp_sticker_notice)
				setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
				setTextColor(Color.parseColor("#E6EAF0"))
				setPadding(dp(12), dp(10), dp(12), dp(10))
				background = GradientDrawable().apply {
					cornerRadius = dp(10).toFloat()
					setColor(Color.parseColor("#333846"))
				}
				layoutParams = LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.MATCH_PARENT,
					LinearLayout.LayoutParams.WRAP_CONTENT,
				).apply {
					bottomMargin = dp(14)
				}
			}
			root.addView(webpNotice)
		}

		if (MediaStorageManager.getSavedTreeUri(this) == null) {
			val warning = TextView(this).apply {
				text = "No root folder selected. Items will save inside the app until a root folder is set."
				setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
				setPadding(0, 0, 0, dp(12))
			}
			root.addView(warning)
		}

		val preview = ImageView(this).apply {
			layoutParams = LinearLayout.LayoutParams(dp(140), dp(140)).apply {
				gravity = Gravity.CENTER_HORIZONTAL
				bottomMargin = dp(16)
			}
			scaleType = ImageView.ScaleType.FIT_CENTER
		}
		val resolvedMime = firstMime ?: Utils.getMimeTypeFromName(firstName) ?: ""
		if (resolvedMime.startsWith("audio/") || resolvedMime == "application/ogg") {
			preview.setImageBitmap(
				Utils.createAudioTileBitmap(
					firstName?.substringBeforeLast('.') ?: "Audio",
					dp(140),
				),
			)
		} else {
			preview.load(firstUri)
		}
		root.addView(preview)

		fileNameInput = EditText(this).apply {
			hint = "File name"
			setText(firstName ?: "")
			setSingleLine(true)
		}
		if (sharedUris.size == 1) {
			val nameLabel = TextView(this).apply {
				text = "File Name"
				setTypeface(null, Typeface.BOLD)
				setPadding(0, dp(4), 0, dp(4))
			}
			root.addView(nameLabel)
			root.addView(fileNameInput)
		}

		val catLabel = TextView(this).apply {
			text = "Category"
			setTypeface(null, Typeface.BOLD)
			setPadding(0, dp(14), 0, dp(4))
		}
		root.addView(catLabel)

		categorySpinner = Spinner(this)
		val catAdapter = ArrayAdapter(
			this,
			android.R.layout.simple_spinner_dropdown_item,
			Utils.CATEGORIES,
		)
		categorySpinner.adapter = catAdapter
		val defaultCatIndex = Utils.CATEGORIES.indexOf(selectedCategory).coerceAtLeast(0)
		categorySpinner.setSelection(defaultCatIndex)
		root.addView(categorySpinner)

		val folderLabel = TextView(this).apply {
			text = "Target Folder"
			setTypeface(null, Typeface.BOLD)
			setPadding(0, dp(14), 0, dp(4))
		}
		root.addView(folderLabel)

		folderSpinner = Spinner(this)
		root.addView(folderSpinner)

		val newFolderButton = Button(this).apply {
			text = "+ Create New Subfolder"
			layoutParams = LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.MATCH_PARENT,
				LinearLayout.LayoutParams.WRAP_CONTENT,
			).apply {
				topMargin = dp(8)
			}
			setOnClickListener { promptCreateSubfolder() }
		}
		root.addView(newFolderButton)

		val buttonRow = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			layoutParams = LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.MATCH_PARENT,
				LinearLayout.LayoutParams.WRAP_CONTENT,
			).apply {
				topMargin = dp(20)
			}
		}

		val cancelButton = Button(this).apply {
			text = "Cancel"
			layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
				marginEnd = dp(8)
			}
			setOnClickListener { finish() }
		}
		saveButton = Button(this).apply {
			text = "Save"
			layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
			setOnClickListener { performImport() }
		}
		buttonRow.addView(cancelButton)
		buttonRow.addView(saveButton)
		root.addView(buttonRow)

		categorySpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
			override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
				selectedCategory = Utils.CATEGORIES[position]
				reloadFolderSpinner(preferredFolder = null)
			}

			override fun onNothingSelected(parent: AdapterView<*>?) {}
		}

		reloadFolderSpinner(preferredFolder = selectedCategory)
		setContentView(scroll)
	}

	private fun reloadFolderSpinner(preferredFolder: String?) {
		val allFolders = MediaStorageManager.listRelativeFolders(this)
		folderOptions = allFolders.filter {
			it.equals(selectedCategory, ignoreCase = true) ||
				it.startsWith("$selectedCategory/", ignoreCase = true)
		}.ifEmpty { listOf(selectedCategory) }

		val adapter = ArrayAdapter(
			this,
			android.R.layout.simple_spinner_dropdown_item,
			folderOptions,
		)
		folderSpinner.adapter = adapter
		if (preferredFolder != null) {
			val idx = folderOptions.indexOf(preferredFolder)
			if (idx >= 0) folderSpinner.setSelection(idx)
		}
	}

	private fun promptCreateSubfolder() {
		val currentParent = folderSpinner.selectedItem as? String ?: selectedCategory
		val input = EditText(this).apply {
			hint = "Subfolder name (e.g. Memes)"
			setSingleLine(true)
		}
		AlertDialog.Builder(this)
			.setTitle("New Subfolder inside $currentParent")
			.setView(input)
			.setPositiveButton("Create") { _, _ ->
				val name = input.text.toString().trim()
				val result = MediaStorageManager.createSubdirectory(this, currentParent, name)
				result.onSuccess { createdPath ->
					reloadFolderSpinner(preferredFolder = createdPath)
					Toast.makeText(this, "Created $createdPath", Toast.LENGTH_SHORT).show()
				}.onFailure { err ->
					Toast.makeText(this, err.message ?: "Could not create folder", Toast.LENGTH_SHORT).show()
				}
			}
			.setNegativeButton("Cancel", null)
			.show()
	}

	private fun performImport() {
		val targetFolder = folderSpinner.selectedItem as? String ?: selectedCategory
		val customName = if (sharedUris.size == 1) {
			fileNameInput.text.toString().trim().ifEmpty { null }
		} else {
			null
		}

		saveButton.isEnabled = false
		saveButton.text = "Saving..."

		lifecycleScope.launch(Dispatchers.IO) {
			var savedCount = 0
			for ((index, uri) in sharedUris.withIndex()) {
				val preferredName = if (index == 0) customName else null
				val result = MediaStorageManager.importUriToFolder(
					context = applicationContext,
					sourceUri = uri,
					targetFolderRelativePath = targetFolder,
					preferredFileName = preferredName,
				)
				if (result.isSuccess) {
					savedCount++
				}
			}

			withContext(Dispatchers.Main) {
				if (savedCount > 0) {
					Toast.makeText(
						this@ShareImportActivity,
						"Saved $savedCount item(s) to $targetFolder",
						Toast.LENGTH_LONG,
					).show()
					finish()
				} else {
					saveButton.isEnabled = true
					saveButton.text = "Save"
					Toast.makeText(
						this@ShareImportActivity,
						"Could not save shared media",
						Toast.LENGTH_LONG,
					).show()
				}
			}
		}
	}
}
