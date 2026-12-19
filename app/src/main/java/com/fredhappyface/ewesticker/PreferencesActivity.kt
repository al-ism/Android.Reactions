package com.fredhappyface.ewesticker

import android.content.SharedPreferences
import android.os.Bundle
import android.view.View
import android.widget.CompoundButton
import android.widget.SeekBar
import android.widget.SeekBar.OnSeekBarChangeListener
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.elvishew.xlog.XLog
import com.fredhappyface.ewesticker.utilities.SettingsStore
import com.fredhappyface.ewesticker.utilities.ThemeMode
import com.fredhappyface.ewesticker.utilities.Toaster
import com.fredhappyface.ewesticker.utilities.backupPrefs
import com.google.android.material.appbar.MaterialToolbar
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Keyboard options, theme and log export. Every change is saved the moment it is made. */
class PreferencesActivity : AppCompatActivity() {
	private lateinit var prefs: SharedPreferences
	private lateinit var toaster: Toaster
	private var isApplyingSettings = false

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(R.layout.activity_preferences)
		XLog.i("Loaded $packageName:$localClassName")

		prefs = backupPrefs(this)
		toaster = Toaster(baseContext)

		findViewById<MaterialToolbar>(R.id.prefsToolbar).setNavigationOnClickListener { finish() }
		bindThemeRow()
		bindOptionControls()
	}

	private fun bindThemeRow() {
		val labels = intArrayOf(R.string.theme_system, R.string.theme_light, R.string.theme_dark)
		val value = findViewById<TextView>(R.id.themeValue)
		fun refreshLabel() {
			value.setText(labels[ThemeMode.saved(this).ordinal])
		}
		refreshLabel()
		findViewById<View>(R.id.themeRow).setOnClickListener {
			AlertDialog.Builder(this)
				.setTitle(R.string.theme_mode_title)
				.setSingleChoiceItems(
					labels.map { getString(it) }.toTypedArray(),
					ThemeMode.saved(this).ordinal,
				) { dialog, which ->
					dialog.dismiss()
					// Recreates this screen in the new theme, so there is no label to refresh.
					ThemeMode.set(applicationContext, ThemeMode.entries[which])
				}
				.show()
		}
	}

	private fun bindOptionControls() {
		isApplyingSettings = true
		seekBar(findViewById(R.id.iconsPerXSb), findViewById(R.id.iconsPerXLbl), "iconsPerX", 3)
		seekBar(findViewById(R.id.iconSizeSb), findViewById(R.id.iconSizeLbl), "iconSize", 80, 20)
		toggle(findViewById(R.id.showBackButton), "showBackButton", true) {}
		toggle(findViewById(R.id.showSearchButton), "showSearchButton", true) {}
		toggle(findViewById(R.id.vibrate), "vibrate", true) {}
		toggle(findViewById(R.id.vertical), "vertical") { isChecked: Boolean ->
			findViewById<SeekBar>(R.id.iconSizeSb).isEnabled = !isChecked
		}
		toggle(findViewById(R.id.previewTapSend), "previewTapSend", true) { isChecked: Boolean ->
			// Closing after a send only makes sense when tapping the preview sends.
			findViewById<CompoundButton>(R.id.closeAfterPreviewSend).isEnabled = isChecked
			findViewById<View>(R.id.closeAfterPreviewSendRow).alpha = if (isChecked) 1f else 0.38f
		}
		toggle(findViewById(R.id.closeAfterPreviewSend), "closeAfterPreviewSend", false) {}
		toggle(findViewById(R.id.restoreOnClose), "restoreOnClose", false) {}
		toggle(findViewById(R.id.scroll), "scroll", false) {}
		toggle(findViewById(R.id.insensitive_sort), "insensitiveSort", false) {}
		toggle(findViewById(R.id.pngFallback), "isPngFallback", true) {}
		isApplyingSettings = false
	}

	private fun toggle(
		compoundButton: CompoundButton,
		key: String,
		default: Boolean = false,
		callback: (Boolean) -> Unit,
	) {
		compoundButton.isChecked = prefs.getBoolean(key, default)
		callback(compoundButton.isChecked)
		// The whole row is the tap target, not just the switch.
		(compoundButton.parent as? View)?.setOnClickListener {
			if (compoundButton.isEnabled) compoundButton.toggle()
		}
		compoundButton.setOnCheckedChangeListener { _, isChecked ->
			if (isApplyingSettings) return@setOnCheckedChangeListener
			callback(isChecked)
			prefs.edit().putBoolean(key, isChecked).apply()
			SettingsStore.requestSave(applicationContext)
			showChangedPrefText()
		}
	}

	private fun seekBar(
		seekBar: SeekBar,
		label: TextView,
		key: String,
		default: Int,
		multiplier: Int = 1,
	) {
		val initial = prefs.getInt(key, default)
		label.text = initial.toString()
		seekBar.progress = initial / multiplier
		seekBar.setOnSeekBarChangeListener(
			object : OnSeekBarChangeListener {
				var value = initial
				override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
					value = progress * multiplier
					label.text = value.toString()
				}

				override fun onStartTrackingTouch(seekBar: SeekBar) {}
				override fun onStopTrackingTouch(seekBar: SeekBar) {
					if (isApplyingSettings) return
					prefs.edit().putInt(key, value).apply()
					SettingsStore.requestSave(applicationContext)
					showChangedPrefText()
				}
			},
		)
	}

	private val saveFileLauncher =
		registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
			val uri = result.data?.data ?: return@registerForActivityResult
			if (result.resultCode != RESULT_OK) return@registerForActivityResult
			val name = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
			val file = File(filesDir, "logs/$name")
			if (file.exists()) {
				contentResolver.openOutputStream(uri)?.use { out ->
					file.inputStream().use { it.copyTo(out) }
				}
			}
		}

	fun saveLogs(ignoredView: View) {
		val intent = android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).apply {
			addCategory(android.content.Intent.CATEGORY_OPENABLE)
			type = "text/plain"
			putExtra(android.content.Intent.EXTRA_TITLE, "reaktions.log")
		}
		saveFileLauncher.launch(intent)
	}

	private fun showChangedPrefText() {
		toaster.toast(getString(R.string.pref_000))
	}
}
