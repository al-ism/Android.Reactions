package com.fredhappyface.ewesticker

import android.content.Intent
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build.VERSION.SDK_INT
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.IntentCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import coil.Coil
import coil.ImageLoader
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.decode.SvgDecoder
import coil.decode.VideoFrameDecoder
import coil.load
import com.fredhappyface.ewesticker.utilities.MediaStorageManager
import com.fredhappyface.ewesticker.utilities.Utils
import com.fredhappyface.ewesticker.utilities.WebpConverter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.min

class ShareImportActivity : AppCompatActivity() {
	private var sharedUris: List<Uri> = emptyList()
	private var selectedCategory: String = "stickers"
	private var folderOptions: List<String> = emptyList()
	private var previewPlayer: MediaPlayer? = null
	private var previewSurface: Surface? = null

	private var hasWebpInBatch: Boolean = false
	private var primaryWebpInfo: WebpConverter.WebpInfo =
		WebpConverter.WebpInfo(false, false, 0, 0, 0)
	private var webpFormatOptions: List<WebpConverter.TargetFormat> = emptyList()
	private var selectedWebpFormat: WebpConverter.TargetFormat = WebpConverter.TargetFormat.KEEP_WEBP

	private lateinit var categorySpinner: Spinner
	private lateinit var folderSpinner: Spinner
	private var formatSpinner: Spinner? = null
	private lateinit var fileNameInput: EditText
	private lateinit var saveButton: Button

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

		sharedUris = extractSharedUris(intent)
		if (sharedUris.isEmpty()) {
			Toast.makeText(this, "No media found to import", Toast.LENGTH_SHORT).show()
			finish()
			return
		}

		MediaStorageManager.ensureCategoryDirectories(this)

		val firstUri = sharedUris.first()
		val sniffedMime = MediaStorageManager.sniffMimeType(this, firstUri)
		val firstMime = sniffedMime ?: contentResolver.getType(firstUri) ?: intent.type
		val firstName = MediaStorageManager.queryDisplayName(this, firstUri)

		val webpUris = sharedUris.filter { isWebpUri(it) }
		hasWebpInBatch = webpUris.isNotEmpty()
		if (hasWebpInBatch) {
			primaryWebpInfo = WebpConverter.inspect(this, webpUris.first())
		}

		selectedCategory = if (hasWebpInBatch && primaryWebpInfo.isWebp) {
			if (primaryWebpInfo.isAnimated) "gifs" else "stickers"
		} else {
			Utils.defaultCategoryForMime(firstMime, firstName)
		}

		buildUi(firstUri, firstMime, firstName)
	}

	override fun onPause() {
		super.onPause()
		stopPreviewMedia()
	}

	override fun onDestroy() {
		stopPreviewMedia()
		super.onDestroy()
	}

	private fun dp(value: Int): Int {
		return (value * resources.displayMetrics.density).toInt()
	}

	private fun isWebpUri(uri: Uri): Boolean {
		val sniffed = MediaStorageManager.sniffMimeType(this, uri)?.lowercase()
		if (sniffed != null) return sniffed == "image/webp"
		val resolverMime = contentResolver.getType(uri)?.lowercase()
		if (resolverMime == "image/webp") return true
		val name = MediaStorageManager.queryDisplayName(this, uri)?.lowercase()
		return name?.endsWith(".webp") == true
	}

	private fun extractSharedUris(incoming: Intent?): List<Uri> {
		if (incoming == null) return emptyList()
		val results = LinkedHashSet<Uri>()

		when (incoming.action) {
			Intent.ACTION_SEND -> {
				IntentCompat.getParcelableExtra(incoming, Intent.EXTRA_STREAM, Uri::class.java)?.let {
					results.add(it)
				}
			}
			Intent.ACTION_SEND_MULTIPLE -> {
				IntentCompat.getParcelableArrayListExtra(incoming, Intent.EXTRA_STREAM, Uri::class.java)?.forEach {
					results.add(it)
				}
			}
		}

		val clip = incoming.clipData
		if (clip != null) {
			for (i in 0 until clip.itemCount) {
				clip.getItemAt(i).uri?.let { results.add(it) }
			}
		}

		return results.toList()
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

	private fun startVideoPreview(uri: Uri, surfaceTexture: SurfaceTexture, textureView: TextureView, boxSize: Int) {
		stopPreviewMedia()
		try {
			val surface = Surface(surfaceTexture)
			previewSurface = surface
			previewPlayer = MediaPlayer().apply {
				setDataSource(this@ShareImportActivity, uri)
				setSurface(surface)
				isLooping = true
				setOnPreparedListener { mp ->
					val vw = mp.videoWidth
					val vh = mp.videoHeight
					if (vw > 0 && vh > 0) {
						val scale = min(boxSize.toFloat() / vw, boxSize.toFloat() / vh)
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

	private fun addBanner(parent: LinearLayout, message: String) {
		val banner = TextView(this).apply {
			text = message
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
				bottomMargin = dp(12)
			}
		}
		parent.addView(banner)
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

		val resolvedMime = firstMime?.lowercase() ?: Utils.getMimeTypeFromName(firstName) ?: ""

		val detectedSummary = when {
			hasWebpInBatch && primaryWebpInfo.isAnimated ->
				"Detected: Animated WebP (${primaryWebpInfo.frameCount} frames)"
			hasWebpInBatch && primaryWebpInfo.isWebp ->
				"Detected: Static WebP"
			sharedUris.size == 1 ->
				"Detected format: ${resolvedMime.ifBlank { "unknown" }}"
			else ->
				"Importing ${sharedUris.size} items (${resolvedMime.ifBlank { "media" }})"
		}

		val subtitle = TextView(this).apply {
			text = detectedSummary
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
			setPadding(0, dp(4), 0, dp(14))
		}
		root.addView(subtitle)

		val fromWhatsApp = sharedUris.any { uri ->
			uri.authority?.contains("whatsapp", ignoreCase = true) == true
		}

		if (hasWebpInBatch) {
			addBanner(root, getString(R.string.whatsapp_sticker_notice))
		} else if (fromWhatsApp && (resolvedMime == "image/jpeg" || resolvedMime == "image/png")) {
			addBanner(
				root,
				"WhatsApp shared a static image ($resolvedMime). If this was a GIF, copy or share the animated clip from Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Animated Gifs/ instead.",
			)
		} else if (fromWhatsApp && resolvedMime.startsWith("video/")) {
			addBanner(
				root,
				"WhatsApp exports GIFs as silent MP4 videos. You can save this in video/ or switch Category to gifs/ below.",
			)
		}

		if (MediaStorageManager.getSavedTreeUri(this) == null) {
			val warning = TextView(this).apply {
				text = "No root folder selected. Items will save inside the app until a root folder is set."
				setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
				setPadding(0, 0, 0, dp(12))
			}
			root.addView(warning)
		}

		// Live preview (plays MP4 videos & animates GIF/WebP)
		val boxSize = dp(170)
		if (resolvedMime.startsWith("video/")) {
			val frame = FrameLayout(this).apply {
				layoutParams = LinearLayout.LayoutParams(boxSize, boxSize).apply {
					gravity = Gravity.CENTER_HORIZONTAL
					bottomMargin = dp(16)
				}
				background = GradientDrawable().apply {
					cornerRadius = dp(10).toFloat()
					setColor(Color.parseColor("#161A22"))
				}
			}
			val textureView = TextureView(this).apply {
				layoutParams = FrameLayout.LayoutParams(boxSize, boxSize, Gravity.CENTER)
				surfaceTextureListener = object : TextureView.SurfaceTextureListener {
					override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
						startVideoPreview(firstUri, surface, this@apply, boxSize)
					}

					override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}

					override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
						stopPreviewMedia()
						return true
					}

					override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
				}
			}
			frame.addView(textureView)
			root.addView(frame)
		} else {
			val preview = ImageView(this).apply {
				layoutParams = LinearLayout.LayoutParams(boxSize, boxSize).apply {
					gravity = Gravity.CENTER_HORIZONTAL
					bottomMargin = dp(16)
				}
				scaleType = ImageView.ScaleType.FIT_CENTER
			}
			if (resolvedMime.startsWith("audio/") || resolvedMime == "application/ogg") {
				preview.setImageBitmap(
					Utils.createAudioTileBitmap(
						firstName?.substringBeforeLast('.') ?: "Audio",
						boxSize,
					),
				)
			} else {
				preview.load(firstUri)
			}
			root.addView(preview)
		}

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

		// WebP conversion format selector (shown ONLY when WebP files are being shared)
		if (hasWebpInBatch) {
			val fmtLabel = TextView(this).apply {
				text = "Convert WebP As"
				setTypeface(null, Typeface.BOLD)
				setPadding(0, dp(14), 0, dp(4))
			}
			root.addView(fmtLabel)

			val fmtSpinner = Spinner(this)
			formatSpinner = fmtSpinner
			root.addView(fmtSpinner)

			val fmtHint = TextView(this).apply {
				text = "Only .webp files are converted. MP4 is available when Category is set to video."
				setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
				setPadding(0, dp(4), 0, 0)
			}
			root.addView(fmtHint)

			fmtSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
				override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
					if (position in webpFormatOptions.indices) {
						selectedWebpFormat = webpFormatOptions[position]
					}
				}

				override fun onNothingSelected(parent: AdapterView<*>?) {}
			}
		}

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
				if (hasWebpInBatch) {
					reloadWebpFormatSpinner()
				}
			}

			override fun onNothingSelected(parent: AdapterView<*>?) {}
		}

		ViewCompat.setOnApplyWindowInsetsListener(scroll) { _, insets ->
			val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
			root.setPadding(dp(20), bars.top + dp(16), dp(20), bars.bottom + dp(24))
			insets
		}

		reloadFolderSpinner(preferredFolder = selectedCategory)
		if (hasWebpInBatch) {
			reloadWebpFormatSpinner()
		}
		setContentView(scroll)
	}

	private fun reloadWebpFormatSpinner() {
		val spinner = formatSpinner ?: return
		val inVideoCategory = selectedCategory.equals("video", ignoreCase = true)

		val options = mutableListOf<WebpConverter.TargetFormat>()
		if (inVideoCategory) {
			options.add(WebpConverter.TargetFormat.MP4)
		}
		if (primaryWebpInfo.isAnimated) {
			options.add(WebpConverter.TargetFormat.GIF)
			options.add(WebpConverter.TargetFormat.PNG)
		} else {
			options.add(WebpConverter.TargetFormat.PNG)
			options.add(WebpConverter.TargetFormat.GIF)
		}
		options.add(WebpConverter.TargetFormat.KEEP_WEBP)

		webpFormatOptions = options
		val defaultTarget = when {
			inVideoCategory -> WebpConverter.TargetFormat.MP4
			selectedCategory.equals("gifs", ignoreCase = true) -> WebpConverter.TargetFormat.GIF
			selectedCategory.equals("stickers", ignoreCase = true) && !primaryWebpInfo.isAnimated ->
				WebpConverter.TargetFormat.PNG
			primaryWebpInfo.isAnimated -> WebpConverter.TargetFormat.GIF
			else -> WebpConverter.TargetFormat.PNG
		}
		selectedWebpFormat = defaultTarget

		val labels = options.map { it.label }
		spinner.adapter = ArrayAdapter(
			this,
			android.R.layout.simple_spinner_dropdown_item,
			labels,
		)
		val idx = options.indexOf(defaultTarget).coerceAtLeast(0)
		spinner.setSelection(idx)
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

	private fun buildConvertedFileName(rawName: String?, newExt: String): String {
		val cleaned = MediaStorageManager.sanitizeSegment(rawName ?: "")
			.ifEmpty { "reaction_${System.currentTimeMillis()}" }
		val base = if (cleaned.contains('.')) cleaned.substringBeforeLast('.') else cleaned
		return "${base.ifEmpty { "reaction_${System.currentTimeMillis()}" }}.$newExt"
	}

	private fun performImport() {
		val targetFolder = folderSpinner.selectedItem as? String ?: selectedCategory
		val isVideoFolder = targetFolder.equals("video", ignoreCase = true) ||
			targetFolder.startsWith("video/", ignoreCase = true)
		val customName = if (sharedUris.size == 1) {
			fileNameInput.text.toString().trim().ifEmpty { null }
		} else {
			null
		}

		val chosenFormat = selectedWebpFormat
		val willConvert = hasWebpInBatch && chosenFormat != WebpConverter.TargetFormat.KEEP_WEBP

		stopPreviewMedia()
		saveButton.isEnabled = false
		saveButton.text = if (willConvert) "Converting…" else "Saving…"

		lifecycleScope.launch(Dispatchers.IO) {
			var savedCount = 0
			var lastError: String? = null

			for ((index, uri) in sharedUris.withIndex()) {
				val preferredName = if (index == 0) customName else null
				val isWebp = isWebpUri(uri)

				if (isWebp && chosenFormat != WebpConverter.TargetFormat.KEEP_WEBP) {
					val uriInfo = WebpConverter.inspect(applicationContext, uri)
					// Strictly enforce MP4 only inside video/ folders
					val effectiveFormat = if (chosenFormat == WebpConverter.TargetFormat.MP4 && !isVideoFolder) {
						if (uriInfo.isAnimated) WebpConverter.TargetFormat.GIF else WebpConverter.TargetFormat.PNG
					} else {
						chosenFormat
					}

					val tempOut = File(
						cacheDir,
						"webp_conv_${System.currentTimeMillis()}_$index.${effectiveFormat.extension}",
					)
					val convResult = WebpConverter.convert(
						context = applicationContext,
						sourceUri = uri,
						outputFile = tempOut,
						targetFormat = effectiveFormat,
					)
					convResult.onSuccess { converted ->
						val origName = preferredName ?: MediaStorageManager.queryDisplayName(applicationContext, uri)
						val outName = buildConvertedFileName(origName, effectiveFormat.extension)
						val importResult = MediaStorageManager.importLocalFileToFolder(
							context = applicationContext,
							sourceFile = converted,
							targetFolderRelativePath = targetFolder,
							preferredFileName = outName,
						)
						converted.delete()
						if (importResult.isSuccess) {
							savedCount++
						} else {
							lastError = importResult.exceptionOrNull()?.message
						}
					}.onFailure { err ->
						tempOut.delete()
						lastError = err.message
					}
				} else {
					val result = MediaStorageManager.importUriToFolder(
						context = applicationContext,
						sourceUri = uri,
						targetFolderRelativePath = targetFolder,
						preferredFileName = preferredName,
						fallbackMime = intent.type,
					)
					if (result.isSuccess) {
						savedCount++
					} else {
						lastError = result.exceptionOrNull()?.message
					}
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
						lastError ?: "Could not save shared media",
						Toast.LENGTH_LONG,
					).show()
				}
			}
		}
	}
}
