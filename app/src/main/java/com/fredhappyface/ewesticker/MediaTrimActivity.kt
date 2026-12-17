package com.fredhappyface.ewesticker

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.fredhappyface.ewesticker.utilities.MediaStorageManager
import com.fredhappyface.ewesticker.utilities.MediaTrimmer
import com.fredhappyface.ewesticker.utilities.Utils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

class MediaTrimActivity : AppCompatActivity() {

	companion object {
		const val EXTRA_FILE_PATH = "extra_trim_file_path"

		/** Set on RESULT_OK: absolute path of the trimmed file that was saved. */
		const val EXTRA_RESULT_PATH = "extra_trim_result_path"

		/** [newTask] must be false when the caller wants a result (NEW_TASK cancels it at once). */
		fun createIntent(context: Context, file: File, newTask: Boolean = true): Intent {
			return Intent(context, MediaTrimActivity::class.java).apply {
				putExtra(EXTRA_FILE_PATH, file.absolutePath)
				if (newTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
			}
		}
	}

	private lateinit var sourceFile: File
	private var isVideo = false
	private var durationMs = 0L
	private var startMs = 0L
	private var endMs = 0L
	private var minClipMs = 300L

	private var mediaPlayer: MediaPlayer? = null
	private var videoSurface: Surface? = null
	private var playerPrepared = false
	private var isUpdatingBars = false

	private lateinit var topBar: LinearLayout
	private lateinit var previewContainer: FrameLayout
	private var textureView: TextureView? = null
	private lateinit var playPauseBtn: Button
	private lateinit var positionLabel: TextView
	private lateinit var startLabel: TextView
	private lateinit var endLabel: TextView
	private lateinit var selectedDurationLabel: TextView
	private lateinit var startSeekBar: SeekBar
	private lateinit var endSeekBar: SeekBar
	private lateinit var saveCopyBtn: Button
	private lateinit var replaceBtn: Button

	private val uiHandler = Handler(Looper.getMainLooper())
	private val tickRunnable = object : Runnable {
		override fun run() {
			val player = mediaPlayer
			if (player != null && playerPrepared && player.isPlaying) {
				val pos = player.currentPosition.toLong()
				if (pos >= endMs) {
					seekPreviewTo(startMs)
				}
				updatePositionLabel(pos.coerceIn(0L, durationMs))
				uiHandler.postDelayed(this, 80L)
			}
		}
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)

		val filePath = intent.getStringExtra(EXTRA_FILE_PATH)
		if (filePath.isNullOrBlank()) {
			finish()
			return
		}
		sourceFile = File(filePath)
		if (!sourceFile.exists() || !sourceFile.isFile) {
			Toast.makeText(this, "File not found", Toast.LENGTH_SHORT).show()
			finish()
			return
		}
		if (!MediaTrimmer.canTrim(sourceFile)) {
			Toast.makeText(
				this,
				"Trimming is not supported for .${sourceFile.extension} files",
				Toast.LENGTH_LONG,
			).show()
			finish()
			return
		}

		isVideo = Utils.isVideo(sourceFile)
		durationMs = readDurationMs(sourceFile)
		if (durationMs <= 500L) {
			Toast.makeText(this, "Clip is too short to trim", Toast.LENGTH_SHORT).show()
			finish()
			return
		}
		startMs = 0L
		endMs = durationMs
		minClipMs = minOf(300L, durationMs / 2L)

		buildLayout()
		if (!isVideo) {
			initPlayer(null)
		}
	}

	override fun onPause() {
		super.onPause()
		pausePlayback()
	}

	override fun onDestroy() {
		releasePlayer()
		super.onDestroy()
	}

	private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

	private fun isDarkTheme(): Boolean = ColorUtils.calculateLuminance(getColor(R.color.bg)) < 0.5

	private fun readDurationMs(file: File): Long {
		val retriever = MediaMetadataRetriever()
		return try {
			retriever.setDataSource(file.absolutePath)
			retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
		} catch (_: Exception) {
			0L
		} finally {
			try {
				retriever.release()
			} catch (_: Exception) {
			}
		}
	}

	private fun formatTime(ms: Long): String {
		val clamped = ms.coerceAtLeast(0L)
		val totalSeconds = clamped / 1000L
		val minutes = totalSeconds / 60L
		val seconds = totalSeconds % 60L
		val tenths = (clamped % 1000L) / 100L
		return String.format(Locale.US, "%d:%02d.%d", minutes, seconds, tenths)
	}

	private fun buildLayout() {
		val textPrimary = if (isDarkTheme()) Color.parseColor("#E6EAF0") else Color.parseColor("#1F242D")
		val textSecondary = if (isDarkTheme()) Color.parseColor("#AAB2C0") else Color.parseColor("#5F6368")

		val rootColumn = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setBackgroundColor(getColor(R.color.bg))
		}

		// Top bar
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
			setPadding(dp(8), dp(4), dp(12), dp(4))
			setOnClickListener { finish() }
		}
		val titleView = TextView(this).apply {
			text = "Trim Media"
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
			setTextColor(getColor(R.color.onAccent))
			setTypeface(null, Typeface.BOLD)
		}
		topBar.addView(backBtn)
		topBar.addView(titleView)
		rootColumn.addView(topBar)

		val scroll = ScrollView(this).apply {
			layoutParams = LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.MATCH_PARENT,
				0,
				1f,
			)
		}
		val content = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(18), dp(14), dp(18), dp(24))
		}
		scroll.addView(content)
		rootColumn.addView(scroll)

		// File name
		val fileTitle = TextView(this).apply {
			text = sourceFile.name
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
			setTypeface(null, Typeface.BOLD)
			setTextColor(textPrimary)
			setPadding(0, 0, 0, dp(10))
		}
		content.addView(fileTitle)

		// Preview box
		val previewHeight = dp(if (isVideo) 220 else 150)
		previewContainer = FrameLayout(this).apply {
			layoutParams = LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.MATCH_PARENT,
				previewHeight,
			)
			background = GradientDrawable().apply {
				cornerRadius = dp(12).toFloat()
				setColor(Color.parseColor("#161A22"))
			}
		}

		if (isVideo) {
			val tv = TextureView(this).apply {
				layoutParams = FrameLayout.LayoutParams(
					FrameLayout.LayoutParams.MATCH_PARENT,
					FrameLayout.LayoutParams.MATCH_PARENT,
					Gravity.CENTER,
				)
				surfaceTextureListener = object : TextureView.SurfaceTextureListener {
					override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
						initPlayer(surface)
					}

					override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}

					override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
						releasePlayer()
						return true
					}

					override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
				}
				setOnClickListener { togglePlayback() }
			}
			textureView = tv
			previewContainer.addView(tv)
		} else {
			val audioImg = ImageView(this).apply {
				layoutParams = FrameLayout.LayoutParams(dp(124), dp(124), Gravity.CENTER)
				setImageBitmap(Utils.createAudioTileBitmap(sourceFile.nameWithoutExtension, dp(124)))
				setOnClickListener { togglePlayback() }
			}
			previewContainer.addView(audioImg)
		}
		content.addView(previewContainer)

		// Play controls row
		val playRow = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
			setPadding(0, dp(12), 0, dp(12))
		}
		playPauseBtn = Button(this).apply {
			text = "Play Selection"
			setOnClickListener { togglePlayback() }
		}
		positionLabel = TextView(this).apply {
			text = "${formatTime(0L)} / ${formatTime(durationMs)}"
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
			setTextColor(textSecondary)
			gravity = Gravity.END
			layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
		}
		playRow.addView(playPauseBtn)
		playRow.addView(positionLabel)
		content.addView(playRow)

		val maxInt = durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

		// Start trim control
		val startHeader = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
		}
		startLabel = TextView(this).apply {
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
			setTypeface(null, Typeface.BOLD)
			setTextColor(textPrimary)
			layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
		}
		startHeader.addView(startLabel)
		startHeader.addView(createNudgeButton("-0.5s") { adjustStart(-500L) })
		startHeader.addView(createNudgeButton("+0.5s") { adjustStart(500L) })
		content.addView(startHeader)

		startSeekBar = SeekBar(this).apply {
			max = maxInt
			progress = 0
			setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
				override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
					if (!fromUser || isUpdatingBars) return
					startMs = progress.toLong().coerceAtMost(endMs - minClipMs).coerceAtLeast(0L)
					syncTrimUi(seekToMs = startMs)
				}

				override fun onStartTrackingTouch(seekBar: SeekBar?) {}
				override fun onStopTrackingTouch(seekBar: SeekBar?) {}
			})
		}
		content.addView(startSeekBar)

		// End trim control
		val endHeader = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
			setPadding(0, dp(12), 0, 0)
		}
		endLabel = TextView(this).apply {
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
			setTypeface(null, Typeface.BOLD)
			setTextColor(textPrimary)
			layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
		}
		endHeader.addView(endLabel)
		endHeader.addView(createNudgeButton("-0.5s") { adjustEnd(-500L) })
		endHeader.addView(createNudgeButton("+0.5s") { adjustEnd(500L) })
		content.addView(endHeader)

		endSeekBar = SeekBar(this).apply {
			max = maxInt
			progress = maxInt
			setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
				override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
					if (!fromUser || isUpdatingBars) return
					endMs = progress.toLong().coerceAtLeast(startMs + minClipMs).coerceAtMost(durationMs)
					syncTrimUi(seekToMs = endMs)
				}

				override fun onStartTrackingTouch(seekBar: SeekBar?) {}
				override fun onStopTrackingTouch(seekBar: SeekBar?) {}
			})
		}
		content.addView(endSeekBar)

		// Summary & note
		selectedDurationLabel = TextView(this).apply {
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
			setTypeface(null, Typeface.BOLD)
			setTextColor(textPrimary)
			setPadding(0, dp(14), 0, dp(4))
		}
		content.addView(selectedDurationLabel)

		val note = TextView(this).apply {
			text = if (isVideo) {
				"Lossless trim. Start cut snaps to the nearest video keyframe."
			} else {
				"Lossless trim."
			}
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
			setTextColor(textSecondary)
			setPadding(0, 0, 0, dp(18))
		}
		content.addView(note)

		// Save buttons
		val actionsRow = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
		}
		saveCopyBtn = Button(this).apply {
			text = "Save Copy"
			layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
				marginEnd = dp(8)
			}
			setOnClickListener { runTrim(replaceOriginal = false) }
		}
		replaceBtn = Button(this).apply {
			text = "Replace"
			layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
			setOnClickListener { confirmReplace() }
		}
		actionsRow.addView(saveCopyBtn)
		actionsRow.addView(replaceBtn)
		content.addView(actionsRow)

		ViewCompat.setOnApplyWindowInsetsListener(rootColumn) { _, insets ->
			val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
			topBar.setPadding(dp(12), bars.top + dp(10), dp(12), dp(10))
			content.setPadding(dp(18), dp(14), dp(18), bars.bottom + dp(24))
			insets
		}

		syncTrimUi(seekToMs = null)
		setContentView(rootColumn)
	}

	private fun createNudgeButton(label: String, onClick: () -> Unit): Button {
		return Button(this).apply {
			text = label
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
			minWidth = 0
			minimumWidth = 0
			setPadding(dp(10), dp(4), dp(10), dp(4))
			layoutParams = LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.WRAP_CONTENT,
				LinearLayout.LayoutParams.WRAP_CONTENT,
			).apply {
				marginStart = dp(4)
			}
			setOnClickListener { onClick() }
		}
	}

	private fun adjustStart(deltaMs: Long) {
		startMs = (startMs + deltaMs).coerceIn(0L, endMs - minClipMs)
		syncTrimUi(seekToMs = startMs)
	}

	private fun adjustEnd(deltaMs: Long) {
		endMs = (endMs + deltaMs).coerceIn(startMs + minClipMs, durationMs)
		syncTrimUi(seekToMs = endMs)
	}

	private fun syncTrimUi(seekToMs: Long?) {
		isUpdatingBars = true
		startLabel.text = "Start: ${formatTime(startMs)}"
		endLabel.text = "End: ${formatTime(endMs)}"
		selectedDurationLabel.text = "Selected: ${formatTime(endMs - startMs)}"
		startSeekBar.progress = startMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
		endSeekBar.progress = endMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
		isUpdatingBars = false

		if (seekToMs != null) {
			seekPreviewTo(seekToMs)
			updatePositionLabel(seekToMs)
		}
	}

	private fun updatePositionLabel(posMs: Long) {
		positionLabel.text = "${formatTime(posMs)} / ${formatTime(durationMs)}"
	}

	private fun initPlayer(surfaceTexture: SurfaceTexture?) {
		releasePlayer()
		try {
			val mp = MediaPlayer()
			mp.setDataSource(sourceFile.absolutePath)
			if (surfaceTexture != null) {
				val surface = Surface(surfaceTexture)
				videoSurface = surface
				mp.setSurface(surface)
			}
			mp.setOnPreparedListener { prepared ->
				playerPrepared = true
				if (prepared.duration > 0) {
					val actualDuration = prepared.duration.toLong()
					if (durationMs <= 0L) {
						durationMs = actualDuration
						endMs = actualDuration
					}
				}
				if (isVideo) {
					fitVideoAspect(prepared.videoWidth, prepared.videoHeight)
				}
				seekPreviewTo(startMs)
			}
			mp.setOnCompletionListener {
				if (playerPrepared) {
					seekPreviewTo(startMs)
					playPauseBtn.text = "Play Selection"
					uiHandler.removeCallbacks(tickRunnable)
				}
			}
			mp.setOnErrorListener { _, _, _ ->
				playerPrepared = false
				true
			}
			mp.prepareAsync()
			mediaPlayer = mp
		} catch (_: Exception) {
			releasePlayer()
		}
	}

	private fun fitVideoAspect(videoW: Int, videoH: Int) {
		val tv = textureView ?: return
		if (videoW <= 0 || videoH <= 0) return
		previewContainer.post {
			val maxW = previewContainer.width.takeIf { it > 0 } ?: dp(280)
			val maxH = previewContainer.height.takeIf { it > 0 } ?: dp(220)
			val scale = minOf(maxW.toFloat() / videoW, maxH.toFloat() / videoH)
			tv.layoutParams = FrameLayout.LayoutParams(
				(videoW * scale).toInt().coerceAtLeast(1),
				(videoH * scale).toInt().coerceAtLeast(1),
				Gravity.CENTER,
			)
		}
	}

	private fun seekPreviewTo(targetMs: Long) {
		val player = mediaPlayer ?: return
		if (!playerPrepared) return
		try {
			player.seekTo(targetMs, MediaPlayer.SEEK_CLOSEST)
		} catch (_: Exception) {
		}
	}

	private fun togglePlayback() {
		val player = mediaPlayer ?: return
		if (!playerPrepared) return
		if (player.isPlaying) {
			pausePlayback()
		} else {
			val cur = player.currentPosition.toLong()
			if (cur < startMs || cur >= endMs - 100L) {
				seekPreviewTo(startMs)
			}
			player.start()
			playPauseBtn.text = "Pause"
			uiHandler.removeCallbacks(tickRunnable)
			uiHandler.post(tickRunnable)
		}
	}

	private fun pausePlayback() {
		uiHandler.removeCallbacks(tickRunnable)
		try {
			if (mediaPlayer?.isPlaying == true) {
				mediaPlayer?.pause()
			}
		} catch (_: Exception) {
		}
		if (this::playPauseBtn.isInitialized) {
			playPauseBtn.text = "Play Selection"
		}
	}

	private fun releasePlayer() {
		uiHandler.removeCallbacks(tickRunnable)
		playerPrepared = false
		try {
			mediaPlayer?.let {
				if (it.isPlaying) it.stop()
				it.release()
			}
		} catch (_: Exception) {
		}
		mediaPlayer = null
		try {
			videoSurface?.release()
		} catch (_: Exception) {
		}
		videoSurface = null
	}

	private fun confirmReplace() {
		AlertDialog.Builder(this)
			.setTitle("Replace original file?")
			.setMessage("This overwrites \"${sourceFile.name}\" with the trimmed clip.")
			.setPositiveButton("Replace") { _, _ -> runTrim(replaceOriginal = true) }
			.setNegativeButton("Cancel", null)
			.show()
	}

	private fun runTrim(replaceOriginal: Boolean) {
		if (startMs == 0L && endMs >= durationMs - 50L) {
			Toast.makeText(this, "Adjust start or end time first", Toast.LENGTH_SHORT).show()
			return
		}

		pausePlayback()
		saveCopyBtn.isEnabled = false
		replaceBtn.isEnabled = false
		saveCopyBtn.text = "Trimming…"

		val ext = sourceFile.extension.ifEmpty { if (isVideo) "mp4" else "m4a" }
		val tempOut = File(cacheDir, "trim_${System.currentTimeMillis()}.$ext")

		lifecycleScope.launch(Dispatchers.IO) {
			val trimResult = MediaTrimmer.trim(sourceFile, tempOut, startMs, endMs)
			val finalResult = trimResult.fold(
				onSuccess = { trimmed ->
					val saved = MediaStorageManager.saveEditedFile(
						applicationContext,
						sourceFile,
						trimmed,
						replaceOriginal,
					)
					trimmed.delete()
					saved
				},
				onFailure = { err ->
					tempOut.delete()
					Result.failure(err)
				},
			)

			// Report what was really written, not what we hoped for.
			val savedDurationMs = finalResult.getOrNull()?.let { readDurationMs(it.file) } ?: 0L

			withContext(Dispatchers.Main) {
				finalResult.onSuccess { saved ->
					val length = if (savedDurationMs > 0L) " (${formatTime(savedDurationMs)})" else ""
					val warning = if (saved.mirroredToVisibleFolder) {
						""
					} else {
						"\nSaved inside the app only: your Reaktions folder could not be updated."
					}
					Toast.makeText(
						this@MediaTrimActivity,
						"Saved ${saved.file.name}$length$warning",
						if (saved.mirroredToVisibleFolder) Toast.LENGTH_SHORT else Toast.LENGTH_LONG,
					).show()
					setResult(
						RESULT_OK,
						Intent().putExtra(EXTRA_RESULT_PATH, saved.file.absolutePath),
					)
					finish()
				}.onFailure { err ->
					saveCopyBtn.isEnabled = true
					replaceBtn.isEnabled = true
					saveCopyBtn.text = "Save Copy"
					Toast.makeText(
						this@MediaTrimActivity,
						err.message ?: "Trim failed",
						Toast.LENGTH_LONG,
					).show()
				}
			}
		}
	}
}
