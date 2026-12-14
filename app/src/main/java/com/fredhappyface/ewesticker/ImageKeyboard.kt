package com.fredhappyface.ewesticker

import android.content.Context
import android.content.SharedPreferences
import android.inputmethodservice.InputMethodService
import android.media.MediaPlayer
import android.os.Build
import android.os.Build.VERSION.SDK_INT
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.core.view.iterator
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.Coil
import coil.ImageLoader
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.decode.SvgDecoder
import coil.decode.VideoFrameDecoder
import coil.dispose
import coil.imageLoader
import coil.load
import com.elvishew.xlog.XLog
import com.fredhappyface.ewesticker.adapter.StickerPackAdapter
import com.fredhappyface.ewesticker.model.StickerPack
import com.fredhappyface.ewesticker.utilities.Cache
import com.fredhappyface.ewesticker.utilities.MediaStorageManager
import com.fredhappyface.ewesticker.utilities.StickerClickListener
import com.fredhappyface.ewesticker.utilities.StickerSender
import com.fredhappyface.ewesticker.utilities.Toaster
import com.fredhappyface.ewesticker.utilities.Utils
import com.fredhappyface.ewesticker.utilities.startLogger
import java.io.File
import kotlin.math.abs
import kotlin.math.min

private const val SWIPE_THRESHOLD = 1
private const val SWIPE_VELOCITY_THRESHOLD = 1

class ImageKeyboard : InputMethodService(), StickerClickListener {
	private lateinit var sharedPreferences: SharedPreferences
	private lateinit var backupSharedPreferences: SharedPreferences
	private var restoreOnClose = false
	private var vertical = false
	private var scroll = false
	private var vibrate = false
	private var iconsPerX = 0
	private var iconSize = 0
	private var insensitiveSort = false
	private var isPngFallback = true

	private lateinit var internalDir: File
	private var totalIconPadding = 0
	private lateinit var toaster: Toaster

	private lateinit var loadedPacks: HashMap<String, StickerPack>
	private var allStickers: List<File> = listOf()
	private var activePack = ""

	private var compatCache = Cache()
	private var recentCache = Cache()

	private lateinit var stickerSender: StickerSender

	private lateinit var keyboardRoot: ViewGroup
	private lateinit var packsList: ViewGroup
	private lateinit var packContent: ViewGroup
	private var keyboardHeight = 0
	private var fullIconSize = 0
	private var qwertyWidth = 0

	private lateinit var gestureDetector: GestureDetector
	private var previewPlayer: MediaPlayer? = null

	override fun onCreate() {
		super.onCreate()
		startLogger(filesDir)

		XLog.i("=".repeat(80))
		XLog.i("Loaded $packageName:${javaClass.name}")

		val scale = baseContext.resources.displayMetrics.density
		val imageLoader =
			ImageLoader.Builder(baseContext)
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

		this.sharedPreferences = PreferenceManager.getDefaultSharedPreferences(baseContext)
		this.backupSharedPreferences =
			this.getSharedPreferences("backup_prefs", Context.MODE_PRIVATE)

		this.restoreOnClose = this.backupSharedPreferences.getBoolean("restoreOnClose", false)
		this.vertical = this.backupSharedPreferences.getBoolean("vertical", false)
		this.scroll = this.backupSharedPreferences.getBoolean("scroll", false)
		this.vibrate = this.backupSharedPreferences.getBoolean("vibrate", true)
		this.insensitiveSort = this.backupSharedPreferences.getBoolean("insensitiveSort", false)
		this.isPngFallback = this.backupSharedPreferences.getBoolean("isPngFallback", true)

		this.iconsPerX = this.backupSharedPreferences.getInt("iconsPerX", 3)
		this.totalIconPadding =
			(resources.getDimension(R.dimen.sticker_padding) * 2 * (this.iconsPerX + 1)).toInt()
		this.internalDir = MediaStorageManager.getInternalRoot(this)
		this.iconSize =
			(
				if (this.vertical) {
					(resources.displayMetrics.widthPixels - this.totalIconPadding) / this.iconsPerX.toFloat()
				} else {
					(this.backupSharedPreferences.getInt("iconSize", 80) * scale)
				}
				).toInt()
		this.toaster = Toaster(baseContext)

		loadPacksRecursively()

		XLog.i("Loaded all packs: [${this.loadedPacks.keys.joinToString(", ")}]")
		this.activePack = this.sharedPreferences.getString("activePack", "").toString()
		this.sharedPreferences.getString("recentCache", "")?.let {
			this.recentCache.fromSharedPref(it)
		}
		this.sharedPreferences.getString("compatCache", "")?.let {
			this.compatCache.fromSharedPref(it)
		}
		window.window?.navigationBarColor = getColor(R.color.bg)
	}

	private fun loadPacksRecursively() {
		this.loadedPacks = HashMap()
		val collected = mutableListOf<File>()
		if (!this.internalDir.exists()) {
			this.allStickers = emptyList()
			return
		}

		this.internalDir.walkTopDown().forEach { dir ->
			if (dir.isDirectory && dir != this.internalDir && !dir.absolutePath.contains("__compatSticker__")) {
				val relPath = MediaStorageManager.getRelativePath(this.internalDir, dir)
				val pack = StickerPack(dir, relPath)
				if (pack.stickerList.isNotEmpty()) {
					this.loadedPacks[relPath] = pack
					collected.addAll(pack.stickerList)
				}
			}
		}
		this.allStickers = collected
	}

	private fun getSortedPackNames(): List<String> {
		val comparator = compareBy<String> { Utils.categoryOrder(it) }
			.then(if (this.insensitiveSort) String.CASE_INSENSITIVE_ORDER else naturalOrder())
		return this.loadedPacks.keys.sortedWith(comparator)
	}

	override fun onCreateInputView(): View {
		val keyboardLayout = View.inflate(baseContext, R.layout.keyboard_layout, null)
		gestureDetector = GestureDetector(baseContext, GestureListener())

		this.keyboardRoot = keyboardLayout.findViewById(R.id.keyboardRoot)
		this.packsList = keyboardLayout.findViewById(R.id.packsList)
		this.packContent = keyboardLayout.findViewById(R.id.packContent)
		this.keyboardHeight =
			if (this.vertical) {
				800
			} else {
				this.iconSize * this.iconsPerX + this.totalIconPadding
			}
		this.packContent.layoutParams?.height = this.keyboardHeight
		this.fullIconSize =
			(
				min(
					resources.displayMetrics.widthPixels,
					this.keyboardHeight -
						resources.getDimensionPixelOffset(R.dimen.text_size_body) * 2,
				) * 0.95
				)
				.toInt()
		createPackIcons()
		return keyboardLayout
	}

	override fun onEvaluateFullscreenMode(): Boolean = false

	override fun onStartInput(info: EditorInfo?, restarting: Boolean) {
		this.stickerSender = StickerSender(
			this.baseContext,
			this.toaster,
			this.internalDir,
			this.currentInputConnection,
			this.currentInputEditorInfo,
			this.compatCache,
			this.imageLoader,
			this.isPngFallback,
		)
	}

	override fun onFinishInput() {
		stopPreviewAudio()
		XLog.i("Updating sharedPreferences based on use, and closing...")
		val editor = this.sharedPreferences.edit()
		editor.putString("recentCache", this.recentCache.toSharedPref())
		editor.putString("compatCache", this.compatCache.toSharedPref())
		editor.putString("activePack", this.activePack)
		editor.apply()
		super.onFinishInput()
		if (restoreOnClose) {
			closeKeyboard()
		}
	}

	override fun onDestroy() {
		stopPreviewAudio()
		super.onDestroy()
	}

	private fun stopPreviewAudio() {
		try {
			previewPlayer?.let { player ->
				if (player.isPlaying) {
					player.stop()
				}
				player.release()
			}
		} catch (_: Exception) {
		} finally {
			previewPlayer = null
		}
	}

	private fun playPreviewAudio(file: File) {
		stopPreviewAudio()
		try {
			previewPlayer = MediaPlayer().apply {
				setDataSource(file.absolutePath)
				setOnPreparedListener { it.start() }
				setOnCompletionListener { stopPreviewAudio() }
				setOnErrorListener { _, _, _ ->
					stopPreviewAudio()
					true
				}
				prepareAsync()
			}
		} catch (e: Exception) {
			XLog.e("Failed to play preview audio: ${file.name}", e)
			stopPreviewAudio()
		}
	}

	private fun switchPackLayout(packName: String) {
		XLog.i("Switching pack to '$packName'")
		this.activePack = packName
		for (packCard in this.packsList) {
			val packButton = packCard.findViewById<ImageButton>(R.id.stickerButton)
			if (packButton.tag == packName) {
				packButton.setColorFilter(getColor(R.color.accent_a))
			} else {
				packButton.setColorFilter(getColor(R.color.transparent))
			}
		}

		val stickers: Array<File> = if (packName == "__recentSticker__") {
			this.recentCache.toFiles().filter { it.exists() }.reversed().toTypedArray()
		} else {
			loadedPacks[packName]?.stickerList ?: return
		}
		val recyclerView = RecyclerView(this)
		val adapter = StickerPackAdapter(
			iconSize,
			stickers,
			this,
			gestureDetector,
			this.vibrate,
		)
		val layoutManager = GridLayoutManager(
			this,
			iconsPerX,
			if (vertical) RecyclerView.VERTICAL else RecyclerView.HORIZONTAL,
			false,
		)
		recyclerView.layoutManager = layoutManager
		recyclerView.adapter = adapter
		packContent.removeAllViewsInLayout()
		packContent.addView(recyclerView)
	}

	private fun searchView() {
		XLog.i("Switching to search")
		for (packCard in this.packsList) {
			val packButton = packCard.findViewById<ImageButton>(R.id.stickerButton)
			if (packButton.tag == "__search__") {
				packButton.setColorFilter(getColor(R.color.accent_a))
			} else {
				packButton.setColorFilter(getColor(R.color.transparent))
			}
		}

		qwertyWidth = (resources.displayMetrics.widthPixels / 10.4).toInt()

		val qwertyLayout = layoutInflater.inflate(R.layout.qwerty_layout, packContent, false)
		val searchText = qwertyLayout.findViewById<TextView>(R.id.search_text)
		val searchResults = qwertyLayout.findViewById<LinearLayout>(R.id.search_results)

		val searchResultsHeight =
			packContent.layoutParams.height -
				(
					resources.getDimension(R.dimen.qwerty_row_height) +
						resources.getDimension(R.dimen.qwerty_row_height) * 4
					)

		searchResults.layoutParams.height = searchResultsHeight.toInt()

		fun searchStickers(query: String): List<File> {
			return this.allStickers.filter {
				it.name.contains(query, ignoreCase = true) ||
					(it.parentFile?.name?.contains(query, ignoreCase = true) == true)
			}
		}

		fun updateSearchResults(stickers: List<File>) {
			val recyclerView = RecyclerView(baseContext)
			val adapter = StickerPackAdapter(
				(searchResultsHeight * 0.9).toInt(),
				stickers.take(128).toTypedArray(),
				this,
				gestureDetector,
				this.vibrate,
			)
			val layoutManager = GridLayoutManager(
				baseContext,
				1,
				RecyclerView.HORIZONTAL,
				false,
			)
			recyclerView.layoutManager = layoutManager
			recyclerView.adapter = adapter
			searchResults.removeAllViewsInLayout()
			searchResults.addView(recyclerView)
		}

		fun searchAppend(char: String) {
			searchText.append(char)
			updateSearchResults(searchStickers(searchText.text.toString()))
		}

		fun searchBack(@Suppress("UNUSED_PARAMETER") char: String) {
			if (searchText.text.isNotEmpty()) {
				searchText.text = searchText.text.substring(0, searchText.text.length - 1)
			}
			updateSearchResults(searchStickers(searchText.text.toString()))
		}

		fun searchClear(@Suppress("UNUSED_PARAMETER") char: String) {
			searchText.text = ""
			searchResults.removeAllViews()
		}

		fun addKey(
			char: String,
			secondaryChar: String,
			tap: (String) -> Unit = ::searchAppend,
			longTap: (String) -> Unit = ::searchAppend,
		): RelativeLayout {
			val buttonView = layoutInflater.inflate(R.layout.qwerty_key, null, false)
			val button = buttonView.findViewById<RelativeLayout>(R.id.btn)
			val layoutParams =
				LinearLayout.LayoutParams(qwertyWidth, LinearLayout.LayoutParams.WRAP_CONTENT)
			button.layoutParams = layoutParams
			button.layoutParams.width = qwertyWidth
			button.tag = arrayOf(char.lowercase(), secondaryChar)

			val pText = buttonView.findViewById<TextView>(R.id.primaryText)
			pText.text = char
			val sText = buttonView.findViewById<TextView>(R.id.secondaryText)
			sText.text = secondaryChar
			button.setOnClickListener {
				if (this.vibrate && SDK_INT >= Build.VERSION_CODES.O_MR1) {
					it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_PRESS)
				}
				tap((it.tag as Array<String>)[0])
			}
			button.setOnLongClickListener {
				longTap((it.tag as Array<String>)[1])
				return@setOnLongClickListener true
			}
			return button
		}

		fun addRow(row: LinearLayout, chars: List<String>, secondaryChars: List<String>) {
			for ((index, key) in chars.withIndex()) {
				row.addView(addKey(key, secondaryChars[index]))
			}
		}

		val row1 = qwertyLayout.findViewById<LinearLayout>(R.id.qwerty_row_1)
		addRow(row1, "QWERTYUIOP".map { it.toString() }, "1234567890".map { it.toString() })
		val row2 = qwertyLayout.findViewById<LinearLayout>(R.id.qwerty_row_2)
		addRow(row2, "ASDFGHJKL".map { it.toString() }, "@#£_&-+()".map { it.toString() })
		val row3 = qwertyLayout.findViewById<LinearLayout>(R.id.qwerty_row_3)
		addRow(row3, "ZXCVBNM".map { it.toString() }, "*\"':;!?".map { it.toString() })
		val row4 = qwertyLayout.findViewById<LinearLayout>(R.id.qwerty_row_4)

		val backspace = addKey("←", "", ::searchBack, ::searchClear)
		backspace.layoutParams.width = qwertyWidth * 2
		row3.addView(backspace)

		val spacebar = addKey(" ", " ")
		spacebar.layoutParams.width = qwertyWidth * 7
		row4.addView(spacebar)

		packContent.removeAllViewsInLayout()
		packContent.addView(qwertyLayout)
	}

	private fun addPackButton(tag: String): ImageButton {
		val packCard = layoutInflater.inflate(R.layout.sticker_card, this.packsList, false)
		val packButton = packCard.findViewById<ImageButton>(R.id.stickerButton)
		packButton.tag = tag
		packButton.setOnClickListener { switchPackLayout(it?.tag as String) }
		this.packsList.addView(packCard)
		return packButton
	}

	private fun createPackIcons() {
		this.packsList.removeAllViewsInLayout()
		if (this.backupSharedPreferences.getBoolean("showBackButton", true)) {
			val backButton = addPackButton("__back__")
			backButton.load(getDrawable(R.drawable.arrow_back_circle))
			backButton.setOnClickListener { closeKeyboard() }
		}

		if (this.backupSharedPreferences.getBoolean("showSearchButton", true)) {
			val searchButton = addPackButton("__search__")
			searchButton.load(getDrawable(R.drawable.search_circle))
			searchButton.setOnClickListener { searchView() }
		}

		val recentPackName = "__recentSticker__"
		val recentButton = addPackButton(recentPackName)
		recentButton.load(getDrawable(R.drawable.time))
		recentButton.setOnClickListener { switchPackLayout(recentPackName) }

		val sortedPackNames = getSortedPackNames()
		val tabSizePx = resources.getDimensionPixelSize(R.dimen.pack_dimens)

		for (packPath in sortedPackNames) {
			val pack = this.loadedPacks[packPath] ?: continue
			val packButton = addPackButton(packPath)
			val thumb = pack.thumbSticker
			if (thumb == null || Utils.isAudio(thumb)) {
				packButton.dispose()
				packButton.setImageBitmap(
					Utils.createFolderTabBitmap(pack.name, pack.category, tabSizePx),
				)
			} else {
				packButton.load(thumb)
			}
			packButton.setOnClickListener { switchPackLayout(packPath) }
		}

		val targetPack =
			if (activePack in sortedPackNames || activePack == recentPackName) {
				activePack
			} else {
				sortedPackNames.firstOrNull()
			}

		if (sortedPackNames.isNotEmpty()) {
			targetPack?.let { switchPackLayout(it) }
		}
	}

	private fun closeKeyboard() {
		stopPreviewAudio()
		if (SDK_INT >= 28) {
			this.switchToPreviousInputMethod()
		} else {
			(
				baseContext.getSystemService(INPUT_METHOD_SERVICE) as
					InputMethodManager
				).showInputMethodPicker()
		}
	}

	override fun onStickerClicked(sticker: File) {
		stopPreviewAudio()
		this.recentCache.add(sticker.path)
		this.stickerSender.sendSticker(sticker)
	}

	override fun onStickerLongClicked(sticker: File) {
		val fullStickerLayout =
			layoutInflater.inflate(R.layout.sticker_preview, this.keyboardRoot, false) as
				RelativeLayout
		fullStickerLayout.layoutParams.height =
			this.keyboardHeight +
				(
					resources.getDimension(R.dimen.pack_dimens) +
						resources.getDimension(R.dimen.sticker_padding) * 4
					).toInt()
		val fSticker = fullStickerLayout.findViewById<ImageButton>(R.id.stickerButton)
		fSticker.layoutParams.height = this.fullIconSize
		fSticker.layoutParams.width = this.fullIconSize

		if (Utils.isAudio(sticker)) {
			fSticker.dispose()
			fSticker.setImageBitmap(
				Utils.createAudioTileBitmap(sticker.nameWithoutExtension, this.fullIconSize),
			)
			playPreviewAudio(sticker)
		} else {
			fSticker.load(sticker)
		}

		val fText = fullStickerLayout.findViewById<TextView>(R.id.stickerInfo)
		val stickerName = trimString(sticker.name)
		val folderRel = sticker.parentFile?.let {
			try {
				MediaStorageManager.getRelativePath(this.internalDir, it)
			} catch (_: Exception) {
				it.name
			}
		} ?: ""
		fText.text = getString(R.string.sticker_pack_info, stickerName, trimString(folderRel))

		val dismiss = View.OnClickListener {
			stopPreviewAudio()
			this.keyboardRoot.removeView(fullStickerLayout)
		}
		fullStickerLayout.setOnClickListener(dismiss)
		fSticker.setOnClickListener(dismiss)
		this.keyboardRoot.addView(fullStickerLayout)
	}

	internal fun switchToPreviousPack() {
		val sortedPackNames = getSortedPackNames()
		if (sortedPackNames.isEmpty()) return
		val currentIndex = sortedPackNames.indexOf(activePack)
		val previousIndex = if (currentIndex > 0) currentIndex - 1 else sortedPackNames.size - 1
		switchPackLayout(sortedPackNames[previousIndex])
	}

	internal fun switchToNextPack() {
		val sortedPackNames = getSortedPackNames()
		if (sortedPackNames.isEmpty()) return
		val currentIndex = sortedPackNames.indexOf(activePack)
		val nextIndex = (currentIndex + 1) % sortedPackNames.size
		switchPackLayout(sortedPackNames[nextIndex])
	}

	private inner class GestureListener : GestureDetector.SimpleOnGestureListener() {
		override fun onDown(e: MotionEvent): Boolean = false

		override fun onScroll(
			e1: MotionEvent?,
			e2: MotionEvent,
			velocityX: Float,
			velocityY: Float,
		): Boolean {
			val diffX = e2.x - (e1?.x ?: 0f)
			val diffY = e2.y - (e1?.y ?: 0f)

			if (
				scroll &&
				abs(if (vertical) diffX else diffY) > SWIPE_THRESHOLD &&
				abs(if (vertical) velocityX else velocityY) > SWIPE_VELOCITY_THRESHOLD
			) {
				if (diffX > 0) {
					switchToPreviousPack()
				} else {
					switchToNextPack()
				}
				return true
			}
			return false
		}
	}
}

fun trimString(str: String?): String {
	if (str == null) {
		return "null"
	}
	if (str.length > 32) {
		return str.substring(0, 32) + "..."
	}
	return str
}
