package com.fredhappyface.ewesticker

import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.media.MediaPlayer
import android.os.Build
import android.os.Build.VERSION.SDK_INT
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.imageLoader
import coil.load
import com.elvishew.xlog.XLog
import com.fredhappyface.ewesticker.adapter.MessageAdapter
import com.fredhappyface.ewesticker.adapter.StickerPackAdapter
import com.fredhappyface.ewesticker.model.StickerPack
import com.fredhappyface.ewesticker.utilities.Cache
import com.fredhappyface.ewesticker.utilities.MediaLibraryScanner
import com.fredhappyface.ewesticker.utilities.MediaStorageManager
import com.fredhappyface.ewesticker.utilities.MessageSchema
import com.fredhappyface.ewesticker.utilities.MessageStore
import com.fredhappyface.ewesticker.utilities.PendingSend
import com.fredhappyface.ewesticker.utilities.StickerClickListener
import com.fredhappyface.ewesticker.utilities.StickerSender
import com.fredhappyface.ewesticker.utilities.Toaster
import com.fredhappyface.ewesticker.utilities.Utils
import com.fredhappyface.ewesticker.utilities.backupPrefs
import com.fredhappyface.ewesticker.utilities.defaultPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.min

private const val SWIPE_THRESHOLD = 1
private const val SWIPE_VELOCITY_THRESHOLD = 1
private const val ALL_PREFIX = "__all__:"
private const val OTHER_CATEGORY = "other"

class ImageKeyboard : InputMethodService(), StickerClickListener {
	private lateinit var sharedPreferences: SharedPreferences
	private lateinit var backupSharedPreferences: SharedPreferences
	private var restoreOnClose = false

	// Leaving the chat for our own picker must not trigger "switch back on close".
	private var skipRestoreOnce = false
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

	private var loadedPacks: Map<String, StickerPack> = emptyMap()
	private var allStickers: List<File> = listOf()
	private var allByCategory: Map<String, List<File>> = emptyMap()
	private var messagePacks: List<String> = emptyList()

	// The library scan runs off the main thread; the UI shows "loading" until it lands.
	private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
	private var scanJob: Job? = null
	private var scanningVersion = -1L
	private var libraryLoaded = false
	private var activeCategory = "stickers"
	private var activePack = ""
	private var loadedLibraryVersion = -1L

	private var compatCache = Cache()
	private var recentCache = Cache()

	private lateinit var stickerSender: StickerSender

	private lateinit var keyboardRoot: ViewGroup
	private lateinit var pinnedBackButton: ImageButton
	private lateinit var packsList: LinearLayout
	private lateinit var subfoldersScrollView: HorizontalScrollView
	private lateinit var subfoldersList: LinearLayout
	private lateinit var packContent: ViewGroup
	private var keyboardHeight = 0
	private var fullIconSize = 0
	private var qwertyWidth = 0

	private val utilityButtons = mutableMapOf<String, ImageButton>()
	private val categoryPills = mutableMapOf<String, TextView>()
	private val subfolderPills = mutableMapOf<String, TextView>()

	private lateinit var gestureDetector: GestureDetector
	private var previewPlayer: MediaPlayer? = null
	private var previewSurface: Surface? = null

	override fun onCreate() {
		super.onCreate()
		XLog.i("=".repeat(80))
		XLog.i("Loaded $packageName:${javaClass.name}")

		val scale = baseContext.resources.displayMetrics.density
		this.sharedPreferences = defaultPrefs(baseContext)
		this.backupSharedPreferences =
			backupPrefs(this)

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

		reloadLibrary()
		this.activeCategory = this.sharedPreferences.getString("activeCategory", "stickers") ?: "stickers"
		this.activePack = this.sharedPreferences.getString("activePack", "").toString()
		this.sharedPreferences.getString("recentCache", "")?.let {
			this.recentCache.fromSharedPref(it)
		}
		this.sharedPreferences.getString("compatCache", "")?.let {
			this.compatCache.fromSharedPref(it)
		}
		window.window?.navigationBarColor = getColor(R.color.bg)
	}

	private fun dpToPx(dp: Int): Int {
		return (dp * resources.displayMetrics.density).toInt()
	}

	/** Scans the library on a background thread, then swaps the snapshot in on the main thread. */
	private fun reloadLibrary() {
		val version = MediaStorageManager.getLibraryVersion(this)
		scanningVersion = version
		scanJob?.cancel()
		scanJob = serviceScope.launch {
			val snapshot = withContext(Dispatchers.IO) {
				MediaLibraryScanner.scan(applicationContext, internalDir, this@ImageKeyboard::categoryOfPack)
			}
			loadedPacks = snapshot.packs
			allStickers = snapshot.allFiles
			allByCategory = snapshot.allByCategory
			messagePacks = snapshot.messagePacks
			loadedLibraryVersion = version
			libraryLoaded = true
			XLog.i("Loaded all packs: [${loadedPacks.keys.joinToString(", ")}]")
			if (this@ImageKeyboard::packsList.isInitialized) {
				createTopCategoryBar()
			}
		}
	}

	private fun refreshIfLibraryChanged() {
		val currentVersion = MediaStorageManager.getLibraryVersion(this)
		if (currentVersion != loadedLibraryVersion && currentVersion != scanningVersion) {
			reloadLibrary()
		}
	}

	private fun categoryOfPack(packPath: String): String {
		val top = packPath.substringBefore('/').lowercase()
		return if (top in Utils.CATEGORIES) top else OTHER_CATEGORY
	}

	private fun getPacksForCategory(category: String): List<String> {
		if (category == Utils.TEMPLATES) return messagePacks
		val comparator = if (this.insensitiveSort) String.CASE_INSENSITIVE_ORDER else naturalOrder()
		return this.loadedPacks.keys
			.filter { categoryOfPack(it) == category }
			.sortedWith(
				compareBy<String> { !it.equals(category, ignoreCase = true) }
					.then(comparator),
			)
	}

	private fun getAvailableCategories(): List<String> {
		val list = Utils.CATEGORIES.toMutableList()
		list.add(Utils.TEMPLATES)
		if (getPacksForCategory(OTHER_CATEGORY).isNotEmpty()) {
			list.add(OTHER_CATEGORY)
		}
		return list
	}

	private fun subfolderDisplayName(packPath: String, category: String): String {
		if (packPath.startsWith(ALL_PREFIX)) {
			return "All"
		}
		if (packPath.equals(category, ignoreCase = true)) {
			return "Main"
		}
		val prefix = "$category/"
		val trimmed = if (packPath.startsWith(prefix, ignoreCase = true)) {
			packPath.substring(prefix.length)
		} else {
			packPath
		}
		return trimmed.replace("/", " / ")
	}

	override fun onCreateInputView(): View {
		val keyboardLayout = View.inflate(baseContext, R.layout.keyboard_layout, null)
		gestureDetector = GestureDetector(baseContext, GestureListener())

		this.keyboardRoot = keyboardLayout.findViewById(R.id.keyboardRoot)
		this.pinnedBackButton = keyboardLayout.findViewById(R.id.pinnedBackButton)
		this.packsList = keyboardLayout.findViewById(R.id.packsList)
		this.subfoldersScrollView = keyboardLayout.findViewById(R.id.subfoldersScrollView)
		this.subfoldersList = keyboardLayout.findViewById(R.id.subfoldersList)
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

		val defaultKeyIconColor = getColor(R.color.fg)
		this.pinnedBackButton.imageTintList = null
		this.pinnedBackButton.setColorFilter(defaultKeyIconColor)

		val showBack = this.backupSharedPreferences.getBoolean("showBackButton", true)
		this.pinnedBackButton.visibility = if (showBack) View.VISIBLE else View.GONE
		this.pinnedBackButton.setOnClickListener {
			if (this.vibrate && SDK_INT >= Build.VERSION_CODES.O_MR1) {
				it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_PRESS)
			}
			closeKeyboard()
		}

		createTopCategoryBar()
		return keyboardLayout
	}

	override fun onEvaluateFullscreenMode(): Boolean = false

	override fun onStartInput(info: EditorInfo?, restarting: Boolean) {
		skipRestoreOnce = false
		this.stickerSender = StickerSender(
			this.baseContext,
			this.toaster,
			this.internalDir,
			this.currentInputConnection,
			this.currentInputEditorInfo,
			this.compatCache,
			this.imageLoader,
			this.isPngFallback,
			this.serviceScope,
		)

		// Back from "add from phone": make sure the keyboard comes up so the file can be sent.
		if (PendingSend.hasFresh()) {
			serviceScope.launch {
				delay(150)
				requestShowSelf(0)
			}
		}
	}

	override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
		super.onStartInputView(info, restarting)
		refreshIfLibraryChanged()
		sendPendingPickedFile()
	}

	/** Sends the file chosen in [PickMediaActivity] (picked and already saved). */
	private fun sendPendingPickedFile() {
		val file = PendingSend.take() ?: return
		if (!this::stickerSender.isInitialized) return
		recentCache.add(file.path)
		stickerSender.sendSticker(file)
	}

	override fun onWindowShown() {
		super.onWindowShown()
		refreshIfLibraryChanged()
	}

	override fun onFinishInput() {
		stopPreviewMedia()
		XLog.i("Updating sharedPreferences based on use, and closing...")
		val editor = this.sharedPreferences.edit()
		editor.putString("recentCache", this.recentCache.toSharedPref())
		editor.putString("compatCache", this.compatCache.toSharedPref())
		editor.putString("activeCategory", this.activeCategory)
		editor.putString("activePack", this.activePack)
		editor.apply()
		super.onFinishInput()
		if (restoreOnClose && !skipRestoreOnce) {
			closeKeyboard()
		}
	}

	override fun onDestroy() {
		serviceScope.cancel()
		stopPreviewMedia()
		super.onDestroy()
	}

	private fun stopPreviewMedia() {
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
				setOnCompletionListener { stopPreviewMedia() }
				setOnErrorListener { _, _, _ ->
					stopPreviewMedia()
					true
				}
				prepareAsync()
			}
		} catch (e: Exception) {
			XLog.e("Failed to play preview audio: ${file.name}", e)
			stopPreviewMedia()
		}
	}

	private fun playPreviewVideo(
		file: File,
		surfaceTexture: SurfaceTexture,
		textureView: TextureView,
		maxSizePx: Int,
		fallbackImage: View,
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
					fallbackImage.visibility = View.INVISIBLE
					mp.start()
				}
				setOnErrorListener { _, _, _ ->
					stopPreviewMedia()
					fallbackImage.visibility = View.VISIBLE
					true
				}
				prepareAsync()
			}
		} catch (e: Exception) {
			XLog.e("Failed to play preview video: ${file.name}", e)
			stopPreviewMedia()
			fallbackImage.visibility = View.VISIBLE
		}
	}

	private fun stylePill(pill: TextView, selected: Boolean, isCategory: Boolean) {
		val bg = GradientDrawable().apply {
			cornerRadius = dpToPx(if (isCategory) 16 else 14).toFloat()
			if (selected) {
				setColor(getColor(R.color.accent))
			} else {
				setColor(getColor(R.color.bg2))
				setStroke(dpToPx(1), ColorUtils.setAlphaComponent(getColor(R.color.fg), 0x33))
			}
		}
		pill.background = bg
		pill.setTextColor(if (selected) getColor(R.color.onAccent) else getColor(R.color.fg))
		pill.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
	}

	private fun createPillView(text: String, isCategory: Boolean): TextView {
		return TextView(this).apply {
			this.text = text
			setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCategory) 13f else 12f)
			gravity = Gravity.CENTER
			maxLines = 1
			minHeight = dpToPx(if (isCategory) 40 else 36)
			setPadding(
				dpToPx(if (isCategory) 16 else 14),
				dpToPx(if (isCategory) 8 else 6),
				dpToPx(if (isCategory) 16 else 14),
				dpToPx(if (isCategory) 8 else 6),
			)
			layoutParams = LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.WRAP_CONTENT,
				LinearLayout.LayoutParams.WRAP_CONTENT,
			).apply {
				marginEnd = dpToPx(8)
			}
		}
	}

	private fun addUtilityButton(tag: String, drawableRes: Int, onClick: () -> Unit) {
		val packCard = layoutInflater.inflate(R.layout.sticker_card, this.packsList, false)
		val btn = packCard.findViewById<ImageButton>(R.id.stickerButton)
		btn.tag = tag
		btn.load(getDrawable(drawableRes))
		btn.setOnClickListener { onClick() }
		this.packsList.addView(packCard)
		utilityButtons[tag] = btn
	}

	private fun updateTopBarHighlight(activeTag: String) {
		for ((tag, btn) in utilityButtons) {
			btn.setColorFilter(
				if (tag == activeTag) ColorUtils.setAlphaComponent(getColor(R.color.accent), 0x88) else getColor(R.color.transparent),
			)
		}
		for ((cat, pill) in categoryPills) {
			stylePill(pill, selected = (cat == activeTag), isCategory = true)
		}
	}

	private fun updateSubfolderHighlight(activePackTag: String) {
		for ((tag, pill) in subfolderPills) {
			stylePill(pill, selected = (tag == activePackTag), isCategory = false)
		}
	}

	private fun openPhonePicker() {
		stopPreviewMedia()
		skipRestoreOnce = true
		startActivity(PickMediaActivity.createIntent(this))
	}

	private fun createTopCategoryBar() {
		this.packsList.removeAllViewsInLayout()
		utilityButtons.clear()
		categoryPills.clear()

		addUtilityButton("__pick__", R.drawable.ic_add_media) {
			openPhonePicker()
		}

		if (this.backupSharedPreferences.getBoolean("showSearchButton", true)) {
			addUtilityButton("__search__", R.drawable.search_circle) {
				searchView()
			}
		}

		addUtilityButton("__recentSticker__", R.drawable.time) {
			selectRecentTab()
		}

		val categories = getAvailableCategories()
		for (category in categories) {
			val count = if (category == Utils.TEMPLATES) 0 else getPacksForCategory(category).sumOf { loadedPacks[it]?.stickerList?.size ?: 0 }
			val label = if (count > 0) "${Utils.categoryDisplayName(category)} ($count)" else Utils.categoryDisplayName(category)
			val pill = createPillView(label, isCategory = true)
			pill.tag = category
			pill.setOnClickListener {
				selectCategory(category, preferredPack = null)
			}
			this.packsList.addView(pill)
			categoryPills[category] = pill
		}

		if (activePack == "__recentSticker__") {
			selectRecentTab()
			return
		}

		if (!libraryLoaded) {
			// Keep the saved category/pack untouched until the scan finishes.
			showEmptyState(getString(R.string.library_loading))
			return
		}

		val initialCategory = when {
			activeCategory in categories && getPacksForCategory(activeCategory).isNotEmpty() -> activeCategory
			else -> categories.firstOrNull { getPacksForCategory(it).isNotEmpty() } ?: categories.first()
		}
		selectCategory(initialCategory, preferredPack = activePack)
	}

	private fun selectRecentTab() {
		this.activePack = "__recentSticker__"
		updateTopBarHighlight("__recentSticker__")
		this.subfoldersScrollView.visibility = View.GONE
		switchPackLayout("__recentSticker__")
	}

	private fun selectCategory(category: String, preferredPack: String?) {
		this.activeCategory = category
		updateTopBarHighlight(category)

		val categoryPacks = getPacksForCategory(category)
		this.subfoldersList.removeAllViewsInLayout()
		subfolderPills.clear()

		if (categoryPacks.isEmpty()) {
			this.subfoldersScrollView.visibility = View.GONE
			if (category == Utils.TEMPLATES) {
				showEmptyState(getString(R.string.messages_empty))
				return
			}
			showEmptyState("No files in $category/ yet.\nAdd media to your Reaktions/$category/ folder or share files to Reaktions.")
			return
		}

		this.subfoldersScrollView.visibility = View.VISIBLE

		val validTargets = mutableListOf<String>()

		if (categoryPacks.size > 1 && category != Utils.TEMPLATES) {
			val allTag = "$ALL_PREFIX$category"
			val totalCount = categoryPacks.sumOf { loadedPacks[it]?.stickerList?.size ?: 0 }
			val allPill = createPillView("All ($totalCount)", isCategory = false)
			allPill.tag = allTag
			allPill.setOnClickListener { switchPackLayout(allTag) }
			this.subfoldersList.addView(allPill)
			subfolderPills[allTag] = allPill
			validTargets.add(allTag)
		}

		for (packPath in categoryPacks) {
			val count = loadedPacks[packPath]?.stickerList?.size ?: 0
			val name = subfolderDisplayName(packPath, category)
			val pill = createPillView(if (category == Utils.TEMPLATES) name else "$name ($count)", isCategory = false)
			pill.tag = packPath
			pill.setOnClickListener { switchPackLayout(packPath) }
			this.subfoldersList.addView(pill)
			subfolderPills[packPath] = pill
			validTargets.add(packPath)
		}

		val targetPack = if (preferredPack != null && preferredPack in validTargets) {
			preferredPack
		} else {
			categoryPacks.first()
		}
		switchPackLayout(targetPack)
	}

	private fun showEmptyState(message: String) {
		val tv = TextView(this).apply {
			text = message
			setTextColor(getColor(R.color.fg_muted))
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
			gravity = Gravity.CENTER
			setPadding(dpToPx(24), dpToPx(24), dpToPx(24), dpToPx(24))
			layoutParams = RelativeLayout.LayoutParams(
				RelativeLayout.LayoutParams.MATCH_PARENT,
				RelativeLayout.LayoutParams.MATCH_PARENT,
			)
		}
		packContent.removeAllViewsInLayout()
		packContent.addView(tv)
	}

	private fun switchPackLayout(packName: String) {
		XLog.i("Switching pack to '$packName'")
		this.activePack = packName
		if (packName != "__recentSticker__") {
			updateSubfolderHighlight(packName)
		}
		if (MessageStore.isTemplatePath(packName)) {
			showMessages(packName)
			return
		}

		val stickers: Array<File> = when {
			packName == "__recentSticker__" -> {
				this.recentCache.toFiles().filter { it.exists() }.reversed().toTypedArray()
			}
			packName.startsWith(ALL_PREFIX) -> {
				allByCategory[packName.removePrefix(ALL_PREFIX)]?.toTypedArray() ?: emptyArray()
			}
			else -> {
				loadedPacks[packName]?.stickerList ?: emptyArray()
			}
		}

		if (stickers.isEmpty()) {
			val emptyMsg = if (packName == "__recentSticker__") {
				"No recent reactions yet."
			} else {
				"This folder is empty."
			}
			showEmptyState(emptyMsg)
			return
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

	/** Shows one message list. It is read now, only because the user opened it. */
	private fun showMessages(pack: String) {
		when (val parsed = MessageStore.load(this, pack)) {
			is MessageSchema.Parsed.Error -> showEmptyState(getString(R.string.messages_unreadable))
			is MessageSchema.Parsed.Ok -> {
				if (parsed.messages.isEmpty()) {
					showEmptyState(getString(R.string.messages_list_empty))
					return
				}
				val recyclerView = RecyclerView(this)
				recyclerView.layoutManager = LinearLayoutManager(this)
				recyclerView.adapter = MessageAdapter(parsed.messages, this.vibrate) { sendText(it.text) }
				packContent.removeAllViewsInLayout()
				packContent.addView(recyclerView)
			}
		}
	}

	private fun sendText(text: String) {
		currentInputConnection?.commitText(text, 1)
	}

	private fun searchView() {
		XLog.i("Switching to search")
		updateTopBarHighlight("__search__")
		this.subfoldersScrollView.visibility = View.GONE

		qwertyWidth = (resources.displayMetrics.widthPixels / 10.4).toInt()

		val qwertyLayout = layoutInflater.inflate(R.layout.qwerty_layout, packContent, false)
		val searchText = qwertyLayout.findViewById<TextView>(R.id.search_text)
		val searchResults = qwertyLayout.findViewById<LinearLayout>(R.id.search_results)

		val searchResultsHeight =
			(
				packContent.layoutParams.height -
					(
						resources.getDimension(R.dimen.qwerty_row_height) +
							resources.getDimension(R.dimen.qwerty_row_height) * 4
						)
				).coerceAtLeast(dpToPx(64).toFloat())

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

	private fun closeKeyboard() {
		stopPreviewMedia()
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
		stopPreviewMedia()
		this.recentCache.add(sticker.path)
		if (this::stickerSender.isInitialized) {
			this.stickerSender.sendSticker(sticker)
		}
	}

	private fun createContextActionButton(label: String, bgColor: Int, onClick: () -> Unit): TextView {
		return TextView(this).apply {
			text = label
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
			setTextColor(Color.WHITE)
			setTypeface(null, Typeface.BOLD)
			gravity = Gravity.CENTER
			minHeight = dpToPx(44)
			minWidth = dpToPx(64)
			setPadding(dpToPx(16), dpToPx(10), dpToPx(16), dpToPx(10))
			background = GradientDrawable().apply {
				cornerRadius = dpToPx(22).toFloat()
				setColor(bgColor)
			}
			layoutParams = LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.WRAP_CONTENT,
				LinearLayout.LayoutParams.WRAP_CONTENT,
			).apply {
				marginStart = dpToPx(4)
				marginEnd = dpToPx(4)
			}
			setOnClickListener { onClick() }
		}
	}

	override fun onStickerLongClicked(sticker: File) {
		stopPreviewMedia()
		var overlayDismissed = false

		val fullStickerLayout =
			layoutInflater.inflate(R.layout.sticker_preview, this.keyboardRoot, false) as
				RelativeLayout
		fullStickerLayout.layoutParams.height =
			if (this.keyboardRoot.height > 0) {
				this.keyboardRoot.height
			} else {
				this.keyboardHeight + dpToPx(88)
			}

		val previewSize = (this.fullIconSize * 0.72).toInt().coerceAtLeast(dpToPx(96))
		val fSticker = fullStickerLayout.findViewById<ImageButton>(R.id.stickerButton)
		fSticker.layoutParams.height = previewSize
		fSticker.layoutParams.width = previewSize
		fSticker.visibility = View.VISIBLE

		val dismissAction = {
			if (!overlayDismissed) {
				overlayDismissed = true
				stopPreviewMedia()
				this.keyboardRoot.removeView(fullStickerLayout)
			}
		}

		if (Utils.isAudio(sticker)) {
			fSticker.dispose()
			fSticker.setImageBitmap(
				Utils.createAudioTileBitmap(sticker.nameWithoutExtension, previewSize),
			)
			playPreviewAudio(sticker)
		} else if (Utils.isVideo(sticker)) {
			// Load first frame as instant placeholder, then start live video playback on demand
			fSticker.load(sticker)
			val videoHolder = FrameLayout(this).apply {
				layoutParams = RelativeLayout.LayoutParams(previewSize, previewSize).apply {
					addRule(RelativeLayout.ALIGN_LEFT, R.id.stickerButton)
					addRule(RelativeLayout.ALIGN_RIGHT, R.id.stickerButton)
					addRule(RelativeLayout.ALIGN_TOP, R.id.stickerButton)
					addRule(RelativeLayout.ALIGN_BOTTOM, R.id.stickerButton)
				}
				setOnClickListener { dismissAction() }
			}
			val textureView = TextureView(this).apply {
				layoutParams = FrameLayout.LayoutParams(previewSize, previewSize, Gravity.CENTER)
				surfaceTextureListener = object : TextureView.SurfaceTextureListener {
					override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
						playPreviewVideo(
							file = sticker,
							surfaceTexture = surface,
							textureView = this@apply,
							maxSizePx = previewSize,
							fallbackImage = fSticker,
							isDismissed = { overlayDismissed },
						)
					}

					override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}

					override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
						stopPreviewMedia()
						return true
					}

					override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
				}
				setOnClickListener { dismissAction() }
			}
			videoHolder.addView(textureView)
			fullStickerLayout.addView(videoHolder)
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

		val actionScroll = HorizontalScrollView(this).apply {
			isHorizontalScrollBarEnabled = false
			layoutParams = RelativeLayout.LayoutParams(
				RelativeLayout.LayoutParams.WRAP_CONTENT,
				RelativeLayout.LayoutParams.WRAP_CONTENT,
			).apply {
				addRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
				addRule(RelativeLayout.CENTER_HORIZONTAL)
				bottomMargin = dpToPx(10)
			}
		}

		val actionBar = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER
			setPadding(dpToPx(8), dpToPx(8), dpToPx(8), dpToPx(8))
			background = GradientDrawable().apply {
				cornerRadius = dpToPx(22).toFloat()
				setColor(Color.parseColor("#CC1B1F27"))
			}
		}

		actionBar.addView(
			createContextActionButton("Rename", Color.parseColor("#3949AB")) {
				dismissAction()
				startActivity(
					MediaActionActivity.createIntent(
						this,
						MediaActionActivity.ACTION_RENAME,
						sticker,
					),
				)
			},
		)
		actionBar.addView(
			createContextActionButton("Move", Color.parseColor("#00897B")) {
				dismissAction()
				startActivity(
					MediaActionActivity.createIntent(
						this,
						MediaActionActivity.ACTION_MOVE,
						sticker,
					),
				)
			},
		)
		actionBar.addView(
			createContextActionButton("Delete", Color.parseColor("#C62828")) {
				dismissAction()
				startActivity(
					MediaActionActivity.createIntent(
						this,
						MediaActionActivity.ACTION_DELETE,
						sticker,
					),
				)
			},
		)

		actionScroll.addView(actionBar)
		fullStickerLayout.addView(actionScroll)

		val dismiss = View.OnClickListener { dismissAction() }
		fullStickerLayout.setOnClickListener(dismiss)
		fSticker.setOnClickListener(dismiss)
		this.keyboardRoot.addView(fullStickerLayout)
	}

	private fun getCycleableSubfolders(): List<String> {
		val packs = getPacksForCategory(activeCategory)
		return if (packs.size > 1) {
			listOf("$ALL_PREFIX$activeCategory") + packs
		} else {
			packs
		}
	}

	internal fun switchToPreviousPack() {
		val items = getCycleableSubfolders()
		if (items.size <= 1) return
		val currentIndex = items.indexOf(activePack)
		val previousIndex = if (currentIndex > 0) currentIndex - 1 else items.size - 1
		switchPackLayout(items[previousIndex])
	}

	internal fun switchToNextPack() {
		val items = getCycleableSubfolders()
		if (items.size <= 1) return
		val currentIndex = items.indexOf(activePack)
		val nextIndex = if (currentIndex >= 0) (currentIndex + 1) % items.size else 0
		switchPackLayout(items[nextIndex])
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
				val primaryDelta = if (vertical) diffX else diffY
				if (primaryDelta > 0) {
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
