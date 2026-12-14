package com.fredhappyface.ewesticker

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build.VERSION.SDK_INT
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.Coil
import coil.ImageLoader
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.decode.SvgDecoder
import coil.decode.VideoFrameDecoder
import coil.dispose
import coil.load
import com.fredhappyface.ewesticker.utilities.MediaStorageManager
import com.fredhappyface.ewesticker.utilities.MediaTrimmer
import com.fredhappyface.ewesticker.utilities.Utils
import com.google.android.material.floatingactionbutton.FloatingActionButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.min

private const val MANAGER_ALL_PREFIX = "__all__:"
private const val MANAGER_OTHER_CATEGORY = "other"

class MediaManagerActivity : AppCompatActivity() {

	private lateinit var internalRoot: File
	private lateinit var topBar: LinearLayout
	private lateinit var importBtn: Button
	private lateinit var categoryRow: LinearLayout
	private lateinit var subfolderRow: LinearLayout
	private lateinit var emptyView: TextView
	private lateinit var recyclerView: RecyclerView

	private var activeCategory = "stickers"
	private var activeFolder = "stickers"
	private var allFolders: List<String> = emptyList()
	private var loadedLibraryVersion = -1L
	private var previewPlayer: MediaPlayer? = null
	private var previewSurface: Surface? = null

	private val importFilesLauncher =
		registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
			if (uris.isNotEmpty()) {
				importSelectedFiles(uris)
			}
		}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)

		val imageLoader = ImageLoader.Builder(this)
			.components {
				if (SDK_INT >= 28) {
					add(ImageDecoderDecoder.Factory())
				} else {
					add(GifDecoder.Factory())
				}
				add(VideoFrameDecoder.Factory())
				add(SvgDecoder.Factory())
			}
			.build()
		Coil.setImageLoader(imageLoader)

		internalRoot = MediaStorageManager.getInternalRoot(this)
		MediaStorageManager.ensureCategoryDirectories(this)

		buildLayout()
		refreshAll()
	}

	override fun onResume() {
		super.onResume()
		val currentVersion = MediaStorageManager.getLibraryVersion(this)
		if (currentVersion != loadedLibraryVersion) {
			refreshAll()
		}
	}

	override fun onDestroy() {
		stopPreviewMedia()
		super.onDestroy()
	}

	private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

	private fun isDarkTheme(): Boolean = ColorUtils.calculateLuminance(getColor(R.color.bg)) < 0.5

	private fun buildLayout() {
		val frameRoot = FrameLayout(this).apply {
			setBackgroundColor(getColor(R.color.bg))
		}

		val mainColumn = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			layoutParams = FrameLayout.LayoutParams(
				FrameLayout.LayoutParams.MATCH_PARENT,
				FrameLayout.LayoutParams.MATCH_PARENT,
			)
		}
		frameRoot.addView(mainColumn)

		topBar = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
			setBackgroundColor(getColor(R.color.accent))
			setPadding(dp(12), dp(12), dp(12), dp(12))
		}

		val backBtn = TextView(this).apply {
			text = "←"
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
			setTextColor(getColor(R.color.onAccent))
			setTypeface(null, Typeface.BOLD)
			setPadding(dp(6), dp(4), dp(10), dp(4))
			setOnClickListener { finish() }
		}
		topBar.addView(backBtn)

		val titleView = TextView(this).apply {
			text = "Media Manager"
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
			setTextColor(getColor(R.color.onAccent))
			setTypeface(null, Typeface.BOLD)
			maxLines = 1
			ellipsize = TextUtils.TruncateAt.END
			layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
		}
		topBar.addView(titleView)

		importBtn = Button(this).apply {
			text = "Import"
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
			minWidth = 0
			minimumWidth = 0
			setPadding(dp(10), dp(4), dp(10), dp(4))
			layoutParams = LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.WRAP_CONTENT,
				LinearLayout.LayoutParams.WRAP_CONTENT,
			).apply {
				marginEnd = dp(6)
			}
			setOnClickListener {
				importFilesLauncher.launch(
					arrayOf("image/*", "video/*", "audio/*", "application/ogg"),
				)
			}
		}
		topBar.addView(importBtn)

		val newFolderBtn = Button(this).apply {
			text = "+ Folder"
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
			minWidth = 0
			minimumWidth = 0
			setPadding(dp(10), dp(4), dp(10), dp(4))
			setOnClickListener { promptCreateSubfolder() }
		}
		topBar.addView(newFolderBtn)
		mainColumn.addView(topBar)

		val categoryScroll = HorizontalScrollView(this).apply {
			isHorizontalScrollBarEnabled = false
			setPadding(dp(10), dp(10), dp(10), dp(4))
		}
		categoryRow = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
		}
		categoryScroll.addView(categoryRow)
		mainColumn.addView(categoryScroll)

		val subfolderScroll = HorizontalScrollView(this).apply {
			isHorizontalScrollBarEnabled = false
			setPadding(dp(10), dp(4), dp(10), dp(6))
		}
		subfolderRow = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
		}
		subfolderScroll.addView(subfolderRow)
		mainColumn.addView(subfolderScroll)

		val hintText = TextView(this).apply {
			text = "Tap to preview • Long-press to Rename, Move, Trim, or Delete"
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
			setTextColor(if (isDarkTheme()) Color.parseColor("#AAB2C0") else Color.parseColor("#5F6368"))
			setPadding(dp(12), dp(2), dp(12), dp(6))
		}
		mainColumn.addView(hintText)

		val contentFrame = FrameLayout(this).apply {
			layoutParams = LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.MATCH_PARENT,
				0,
				1f,
			)
		}

		recyclerView = RecyclerView(this).apply {
			layoutManager = GridLayoutManager(this@MediaManagerActivity, 3)
			clipToPadding = false
			setPadding(dp(8), dp(4), dp(8), dp(88))
			layoutParams = FrameLayout.LayoutParams(
				FrameLayout.LayoutParams.MATCH_PARENT,
				FrameLayout.LayoutParams.MATCH_PARENT,
			)
		}
		contentFrame.addView(recyclerView)

		emptyView = TextView(this).apply {
			text = "This folder is empty.\nTap Import above, share media to Reaktions, or drop files in your root folder."
			gravity = Gravity.CENTER
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
			setTextColor(if (isDarkTheme()) Color.parseColor("#AAB2C0") else Color.parseColor("#5F6368"))
			setPadding(dp(24), dp(24), dp(24), dp(24))
			visibility = View.GONE
			layoutParams = FrameLayout.LayoutParams(
				FrameLayout.LayoutParams.MATCH_PARENT,
				FrameLayout.LayoutParams.MATCH_PARENT,
			)
		}
		contentFrame.addView(emptyView)
		mainColumn.addView(contentFrame)

		val switchFab = FloatingActionButton(this).apply {
			contentDescription = "Switch keyboard"
			setImageResource(R.drawable.ic_keyboard)
			backgroundTintList = ColorStateList.valueOf(getColor(R.color.accent))
			imageTintList = ColorStateList.valueOf(getColor(R.color.onAccent))
			layoutParams = FrameLayout.LayoutParams(
				FrameLayout.LayoutParams.WRAP_CONTENT,
				FrameLayout.LayoutParams.WRAP_CONTENT,
				Gravity.BOTTOM or Gravity.END,
			).apply {
				setMargins(dp(16), dp(16), dp(16), dp(16))
			}
			setOnClickListener {
				val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
				imm.showInputMethodPicker()
			}
		}
		frameRoot.addView(switchFab)

		ViewCompat.setOnApplyWindowInsetsListener(frameRoot) { _, insets ->
			val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
			topBar.setPadding(dp(12), bars.top + dp(10), dp(12), dp(10))
			(switchFab.layoutParams as FrameLayout.LayoutParams).bottomMargin = bars.bottom + dp(16)
			switchFab.requestLayout()
			insets
		}

		setContentView(frameRoot)
	}

	private fun resolveImportTargetFolder(): String {
		return when {
			!activeFolder.startsWith(MANAGER_ALL_PREFIX) -> activeFolder
			activeCategory in Utils.CATEGORIES -> activeCategory
			else -> foldersForCategory(activeCategory).firstOrNull() ?: "stickers"
		}
	}

	private fun importSelectedFiles(uris: List<Uri>) {
		val targetFolder = resolveImportTargetFolder()
		importBtn.isEnabled = false
		importBtn.text = "Importing…"

		lifecycleScope.launch(Dispatchers.IO) {
			var savedCount = 0
			for (uri in uris) {
				val result = MediaStorageManager.importUriToFolder(
					context = applicationContext,
					sourceUri = uri,
					targetFolderRelativePath = targetFolder,
				)
				if (result.isSuccess) {
					savedCount++
				}
			}

			withContext(Dispatchers.Main) {
				importBtn.isEnabled = true
				importBtn.text = "Import"

				val message = when {
					savedCount == uris.size -> "Imported $savedCount item(s) to $targetFolder"
					savedCount > 0 -> "Imported $savedCount of ${uris.size} items to $targetFolder"
					else -> "Could not import selected file(s)"
				}
				Toast.makeText(this@MediaManagerActivity, message, Toast.LENGTH_LONG).show()
				if (savedCount > 0) {
					refreshAll()
				}
			}
		}
	}

	private fun categoryOf(folderPath: String): String {
		val top = folderPath.substringBefore('/').lowercase()
		return if (top in Utils.CATEGORIES) top else MANAGER_OTHER_CATEGORY
	}

	private fun categoryDisplayName(category: String): String {
		return when (category) {
			"stickers" -> "Stickers"
			"audio" -> "Audio"
			"gifs" -> "GIFs"
			"video" -> "Video"
			else -> "Other"
		}
	}

	private fun folderDisplayName(folderPath: String, category: String): String {
		if (folderPath.startsWith(MANAGER_ALL_PREFIX)) return "All"
		if (folderPath.equals(category, ignoreCase = true)) return "Main"
		val prefix = "$category/"
		val trimmed = if (folderPath.startsWith(prefix, ignoreCase = true)) {
			folderPath.substring(prefix.length)
		} else {
			folderPath
		}
		return trimmed.replace("/", " / ")
	}

	private fun filesInFolder(folderPath: String): List<File> {
		val dir = File(internalRoot, folderPath)
		if (!dir.exists() || !dir.isDirectory) return emptyList()
		return dir.listFiles { f -> f.isFile && !f.name.startsWith(".") }
			?.sortedBy { it.name.lowercase() }
			?: emptyList()
	}

	private fun foldersForCategory(category: String): List<String> {
		return allFolders
			.filter { categoryOf(it) == category }
			.sortedWith(
				compareBy<String> { !it.equals(category, ignoreCase = true) }
					.thenBy { it.lowercase() },
			)
	}

	private fun stylePill(pill: TextView, selected: Boolean, isCategory: Boolean) {
		val dark = isDarkTheme()
		val bg = GradientDrawable().apply {
			cornerRadius = dp(if (isCategory) 16 else 14).toFloat()
			if (selected) {
				setColor(getColor(R.color.accent))
			} else {
				setColor(if (dark) Color.parseColor("#2A2F3A") else Color.parseColor("#E8ECF2"))
				setStroke(dp(1), if (dark) Color.parseColor("#3E4554") else Color.parseColor("#CFD6E0"))
			}
		}
		pill.background = bg
		pill.setTextColor(
			when {
				selected -> getColor(R.color.onAccent)
				dark -> Color.parseColor("#E6EAF0")
				else -> Color.parseColor("#1F242D")
			},
		)
		pill.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
	}

	private fun createPill(label: String, selected: Boolean, isCategory: Boolean, onClick: () -> Unit): TextView {
		return TextView(this).apply {
			text = label
			setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCategory) 13f else 12f)
			gravity = Gravity.CENTER
			maxLines = 1
			setPadding(
				dp(if (isCategory) 12 else 11),
				dp(if (isCategory) 7 else 5),
				dp(if (isCategory) 12 else 11),
				dp(if (isCategory) 7 else 5),
			)
			layoutParams = LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.WRAP_CONTENT,
				LinearLayout.LayoutParams.WRAP_CONTENT,
			).apply {
				marginEnd = dp(6)
			}
			stylePill(this, selected, isCategory)
			setOnClickListener { onClick() }
		}
	}

	private fun refreshAll() {
		loadedLibraryVersion = MediaStorageManager.getLibraryVersion(this)
		allFolders = MediaStorageManager.listRelativeFolders(this)

		val categories = Utils.CATEGORIES.toMutableList()
		if (foldersForCategory(MANAGER_OTHER_CATEGORY).isNotEmpty()) {
			categories.add(MANAGER_OTHER_CATEGORY)
		}
		if (activeCategory !in categories) {
			activeCategory = categories.first()
		}

		categoryRow.removeAllViews()
		for (cat in categories) {
			val total = foldersForCategory(cat).sumOf { filesInFolder(it).size }
			val label = "${categoryDisplayName(cat)} ($total)"
			val pill = createPill(label, selected = (cat == activeCategory), isCategory = true) {
				activeCategory = cat
				activeFolder = foldersForCategory(cat).firstOrNull() ?: cat
				refreshAll()
			}
			categoryRow.addView(pill)
		}

		val catFolders = foldersForCategory(activeCategory)
		val validTargets = mutableListOf<String>()
		subfolderRow.removeAllViews()

		if (catFolders.size > 1) {
			val allTag = "$MANAGER_ALL_PREFIX$activeCategory"
			val total = catFolders.sumOf { filesInFolder(it).size }
			validTargets.add(allTag)
			val pill = createPill("All ($total)", selected = (activeFolder == allTag), isCategory = false) {
				activeFolder = allTag
				refreshAll()
			}
			subfolderRow.addView(pill)
		}

		for (folder in catFolders) {
			val count = filesInFolder(folder).size
			val label = "${folderDisplayName(folder, activeCategory)} ($count)"
			validTargets.add(folder)
			val pill = createPill(label, selected = (activeFolder == folder), isCategory = false) {
				activeFolder = folder
				refreshAll()
			}
			subfolderRow.addView(pill)
		}

		if (activeFolder !in validTargets) {
			activeFolder = catFolders.firstOrNull() ?: activeCategory
			refreshSubfolderAndGrid(catFolders)
			return
		}

		refreshGrid(catFolders)
	}

	private fun refreshSubfolderAndGrid(catFolders: List<String>) {
		subfolderRow.removeAllViews()
		if (catFolders.size > 1) {
			val allTag = "$MANAGER_ALL_PREFIX$activeCategory"
			val total = catFolders.sumOf { filesInFolder(it).size }
			subfolderRow.addView(
				createPill("All ($total)", selected = (activeFolder == allTag), isCategory = false) {
					activeFolder = allTag
					refreshAll()
				},
			)
		}
		for (folder in catFolders) {
			val count = filesInFolder(folder).size
			val label = "${folderDisplayName(folder, activeCategory)} ($count)"
			subfolderRow.addView(
				createPill(label, selected = (activeFolder == folder), isCategory = false) {
					activeFolder = folder
					refreshAll()
				},
			)
		}
		refreshGrid(catFolders)
	}

	private fun refreshGrid(catFolders: List<String>) {
		val items: List<File> = if (activeFolder.startsWith(MANAGER_ALL_PREFIX)) {
			catFolders.flatMap { filesInFolder(it) }.sortedBy { it.name.lowercase() }
		} else {
			filesInFolder(activeFolder)
		}

		if (items.isEmpty()) {
			emptyView.visibility = View.VISIBLE
			recyclerView.visibility = View.GONE
		} else {
			emptyView.visibility = View.GONE
			recyclerView.visibility = View.VISIBLE
			recyclerView.adapter = MediaGridAdapter(items)
		}
	}

	private fun promptCreateSubfolder() {
		val parentFolder = if (activeFolder.startsWith(MANAGER_ALL_PREFIX)) {
			activeCategory
		} else {
			activeFolder
		}
		val container = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(20), dp(12), dp(20), dp(4))
		}
		val input = EditText(this).apply {
			hint = "Subfolder name (e.g. Memes)"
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
							activeCategory = categoryOf(createdPath)
							activeFolder = createdPath
							Toast.makeText(
								this@MediaManagerActivity,
								"Created $createdPath",
								Toast.LENGTH_SHORT,
							).show()
							refreshAll()
						}.onFailure { err ->
							Toast.makeText(
								this@MediaManagerActivity,
								err.message ?: "Could not create folder",
								Toast.LENGTH_SHORT,
							).show()
						}
					}
				}
			}
			.setNegativeButton("Cancel", null)
			.show()
	}

	private fun showItemContextMenu(file: File) {
		val canTrimItem = (Utils.isAudio(file) || Utils.isVideo(file)) && MediaTrimmer.canTrim(file)
		val options = if (canTrimItem) {
			arrayOf("Rename", "Move", "Trim", "Delete", "Preview")
		} else {
			arrayOf("Rename", "Move", "Delete", "Preview")
		}
		AlertDialog.Builder(this)
			.setTitle(file.name)
			.setItems(options) { _, which ->
				when (options[which]) {
					"Rename" -> showRenameDialog(file)
					"Move" -> showMoveDialog(file, preselectFolder = null)
					"Trim" -> startActivity(MediaTrimActivity.createIntent(this, file))
					"Delete" -> showDeleteDialog(file)
					"Preview" -> showPreviewDialog(file)
				}
			}
			.show()
	}

	private fun showPreviewDialog(file: File) {
		stopPreviewMedia()
		var dialogDismissed = false

		val container = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			gravity = Gravity.CENTER_HORIZONTAL
			setPadding(dp(20), dp(16), dp(20), dp(8))
		}

		val boxSize = dp(240)
		if (Utils.isVideo(file)) {
			val videoFrame = FrameLayout(this).apply {
				layoutParams = LinearLayout.LayoutParams(boxSize, boxSize)
				background = GradientDrawable().apply {
					cornerRadius = dp(10).toFloat()
					setColor(Color.parseColor("#161A22"))
				}
			}
			val textureView = TextureView(this).apply {
				layoutParams = FrameLayout.LayoutParams(boxSize, boxSize, Gravity.CENTER)
				surfaceTextureListener = object : TextureView.SurfaceTextureListener {
					override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
						playPreviewVideo(file, surface, this@apply, boxSize) { dialogDismissed }
					}

					override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}

					override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
						stopPreviewMedia()
						return true
					}

					override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
				}
				setOnClickListener {
					try {
						val mp = previewPlayer ?: return@setOnClickListener
						if (mp.isPlaying) mp.pause() else mp.start()
					} catch (_: Exception) {
					}
				}
			}
			videoFrame.addView(textureView)
			container.addView(videoFrame)
		} else {
			val previewImg = ImageView(this).apply {
				layoutParams = LinearLayout.LayoutParams(dp(220), dp(220))
				scaleType = ImageView.ScaleType.FIT_CENTER
			}
			if (Utils.isAudio(file)) {
				previewImg.setImageBitmap(Utils.createAudioTileBitmap(file.nameWithoutExtension, dp(220)))
				playPreviewAudio(file)
				previewImg.setOnClickListener { playPreviewAudio(file) }
			} else {
				previewImg.load(file)
			}
			container.addView(previewImg)
		}

		val relFolder = file.parentFile?.let {
			try {
				MediaStorageManager.getRelativePath(internalRoot, it)
			} catch (_: Exception) {
				it.name
			}
		} ?: ""
		val info = TextView(this).apply {
			text = when {
				Utils.isAudio(file) -> "Folder: $relFolder\n(Tap icon to replay audio)"
				Utils.isVideo(file) -> "Folder: $relFolder\n(Tap video to pause or resume)"
				else -> "Folder: $relFolder"
			}
			gravity = Gravity.CENTER
			setPadding(0, dp(10), 0, 0)
		}
		container.addView(info)

		val builder = AlertDialog.Builder(this)
			.setTitle(file.name)
			.setView(container)
			.setPositiveButton("Close") { _, _ ->
				dialogDismissed = true
				stopPreviewMedia()
			}
			.setNeutralButton("Manage") { _, _ ->
				dialogDismissed = true
				stopPreviewMedia()
				showItemContextMenu(file)
			}
			.setOnDismissListener {
				dialogDismissed = true
				stopPreviewMedia()
			}

		if ((Utils.isAudio(file) || Utils.isVideo(file)) && MediaTrimmer.canTrim(file)) {
			builder.setNegativeButton("Trim") { _, _ ->
				dialogDismissed = true
				stopPreviewMedia()
				startActivity(MediaTrimActivity.createIntent(this, file))
			}
		}
		builder.show()
	}

	private fun showRenameDialog(file: File) {
		val container = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(20), dp(12), dp(20), dp(4))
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
		container.addView(input)

		AlertDialog.Builder(this)
			.setTitle("Rename")
			.setView(container)
			.setPositiveButton("Rename") { _, _ ->
				val newName = input.text.toString().trim()
				lifecycleScope.launch(Dispatchers.IO) {
					val result = MediaStorageManager.renameMediaFile(applicationContext, file, newName)
					withContext(Dispatchers.Main) {
						result.onSuccess { renamed ->
							Toast.makeText(
								this@MediaManagerActivity,
								"Renamed to ${renamed.name}",
								Toast.LENGTH_SHORT,
							).show()
							refreshAll()
						}.onFailure { err ->
							Toast.makeText(
								this@MediaManagerActivity,
								err.message ?: "Could not rename file",
								Toast.LENGTH_LONG,
							).show()
						}
					}
				}
			}
			.setNegativeButton("Cancel", null)
			.show()
	}

	private fun showMoveDialog(file: File, preselectFolder: String?) {
		val folders = MediaStorageManager.listRelativeFolders(this)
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
		val spinner = Spinner(this).apply {
			adapter = ArrayAdapter(
				this@MediaManagerActivity,
				android.R.layout.simple_spinner_dropdown_item,
				folders,
			)
		}
		val idx = folders.indexOf(preselectFolder ?: currentFolder)
		if (idx >= 0) spinner.setSelection(idx)
		container.addView(spinner)

		AlertDialog.Builder(this)
			.setTitle("Move \"${file.name}\" to")
			.setView(container)
			.setPositiveButton("Move") { _, _ ->
				val destination = spinner.selectedItem as? String ?: return@setPositiveButton
				lifecycleScope.launch(Dispatchers.IO) {
					val result = MediaStorageManager.moveMediaFile(applicationContext, file, destination)
					withContext(Dispatchers.Main) {
						result.onSuccess {
							Toast.makeText(
								this@MediaManagerActivity,
								"Moved to $destination",
								Toast.LENGTH_SHORT,
							).show()
							refreshAll()
						}.onFailure { err ->
							Toast.makeText(
								this@MediaManagerActivity,
								err.message ?: "Could not move file",
								Toast.LENGTH_LONG,
							).show()
						}
					}
				}
			}
			.setNegativeButton("Cancel", null)
			.show()
	}

	private fun showDeleteDialog(file: File) {
		AlertDialog.Builder(this)
			.setTitle("Delete")
			.setMessage("Delete \"${file.name}\" from storage?")
			.setPositiveButton("Delete") { _, _ ->
				lifecycleScope.launch(Dispatchers.IO) {
					val result = MediaStorageManager.deleteMediaFile(applicationContext, file)
					withContext(Dispatchers.Main) {
						result.onSuccess {
							Toast.makeText(
								this@MediaManagerActivity,
								"Deleted ${file.name}",
								Toast.LENGTH_SHORT,
							).show()
							refreshAll()
						}.onFailure { err ->
							Toast.makeText(
								this@MediaManagerActivity,
								err.message ?: "Could not delete file",
								Toast.LENGTH_LONG,
							).show()
						}
					}
				}
			}
			.setNegativeButton("Cancel", null)
			.show()
	}

	private fun stopPreviewMedia() {
		try {
			previewPlayer?.let { player ->
				if (player.isPlaying) player.stop()
				player.release()
			}
		} catch (_: Exception) {
		} finally {
			previewPlayer = null
		}
		try {
			previewSurface?.release()
		} catch (_: Exception) {
		} finally {
			previewSurface = null
		}
	}

	private fun playPreviewAudio(file: File) {
		stopPreviewMedia()
		try {
			previewPlayer = MediaPlayer().apply {
				setDataSource(file.absolutePath)
				setOnPreparedListener { it.start() }
				setOnCompletionListener { stopPreviewAudio() }
				setOnErrorListener { _, _, _ ->
					stopPreviewMedia()
					true
				}
				prepareAsync()
			}
		} catch (_: Exception) {
			stopPreviewMedia()
		}
	}

	private fun stopPreviewAudio() {
		stopPreviewMedia()
	}

	private fun playPreviewVideo(
		file: File,
		surfaceTexture: SurfaceTexture,
		textureView: TextureView,
		maxSizePx: Int,
		isDismissed: () -> Boolean,
	) {
		stopPreviewMedia()
		if (isDismissed()) return
		try {
			val surface = Surface(surfaceTexture)
			previewSurface = surface
			previewPlayer = MediaPlayer().apply {
				setDataSource(file.absolutePath)
				setSurface(surface)
				isLooping = true
				setOnPreparedListener { mp ->
					if (isDismissed()) {
						stopPreviewMedia()
						return@setOnPreparedListener
					}
					val vw = mp.videoWidth
					val vh = mp.videoHeight
					if (vw > 0 && vh > 0) {
						val scale = min(maxSizePx.toFloat() / vw, maxSizePx.toFloat() / vh)
						textureView.layoutParams = FrameLayout.LayoutParams(
							(vw * scale).toInt().coerceAtLeast(1),
							(vh * scale).toInt().coerceAtLeast(1),
							Gravity.CENTER,
						)
					}
					mp.start()
				}
				setOnErrorListener { _, _, _ ->
					stopPreviewMedia()
					true
				}
				prepareAsync()
			}
		} catch (_: Exception) {
			stopPreviewMedia()
		}
	}

	private inner class MediaGridAdapter(
		private val files: List<File>,
	) : RecyclerView.Adapter<MediaGridAdapter.Holder>() {

		private val thumbSizePx = (resources.displayMetrics.widthPixels - dp(64)) / 3

		inner class Holder(
			val root: LinearLayout,
			val image: ImageView,
			val label: TextView,
		) : RecyclerView.ViewHolder(root)

		override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
			val dark = isDarkTheme()
			val card = LinearLayout(parent.context).apply {
				orientation = LinearLayout.VERTICAL
				gravity = Gravity.CENTER_HORIZONTAL
				setPadding(dp(6), dp(6), dp(6), dp(6))
				background = GradientDrawable().apply {
					cornerRadius = dp(10).toFloat()
					setColor(if (dark) Color.parseColor("#1E222B") else Color.parseColor("#F1F3F6"))
				}
				layoutParams = RecyclerView.LayoutParams(
					RecyclerView.LayoutParams.MATCH_PARENT,
					RecyclerView.LayoutParams.WRAP_CONTENT,
				).apply {
					setMargins(dp(4), dp(4), dp(4), dp(4))
				}
			}

			val img = ImageView(parent.context).apply {
				layoutParams = LinearLayout.LayoutParams(thumbSizePx, thumbSizePx)
				scaleType = ImageView.ScaleType.FIT_CENTER
			}

			val txt = TextView(parent.context).apply {
				setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
				maxLines = 1
				ellipsize = TextUtils.TruncateAt.END
				gravity = Gravity.CENTER
				setTextColor(if (dark) Color.parseColor("#E6EAF0") else Color.parseColor("#1F242D"))
				setPadding(dp(2), dp(4), dp(2), 0)
				layoutParams = LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.MATCH_PARENT,
					LinearLayout.LayoutParams.WRAP_CONTENT,
				)
			}

			card.addView(img)
			card.addView(txt)
			return Holder(card, img, txt)
		}

		override fun onBindViewHolder(holder: Holder, position: Int) {
			val file = files[position]
			holder.label.text = file.name

			if (Utils.isAudio(file)) {
				holder.image.dispose()
				holder.image.setImageBitmap(
					Utils.createAudioTileBitmap(file.nameWithoutExtension, thumbSizePx),
				)
			} else {
				holder.image.load(file)
			}

			holder.root.setOnClickListener {
				showPreviewDialog(file)
			}
			holder.root.setOnLongClickListener {
				showItemContextMenu(file)
				true
			}
		}

		override fun getItemCount(): Int = files.size
	}
}
