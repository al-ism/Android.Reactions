package com.fredhappyface.ewesticker

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.CompoundButton
import android.widget.SeekBar
import android.widget.SeekBar.OnSeekBarChangeListener
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.elvishew.xlog.XLog
import com.fredhappyface.ewesticker.utilities.MediaStorageManager
import com.fredhappyface.ewesticker.utilities.StickerImporter
import com.fredhappyface.ewesticker.utilities.Toaster
import com.fredhappyface.ewesticker.utilities.startLogger
import com.google.android.material.progressindicator.LinearProgressIndicator
import io.noties.markwon.Markwon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {
	private lateinit var sharedPreferences: SharedPreferences
	private lateinit var backupSharedPreferences: SharedPreferences
	private lateinit var contextView: View
	private lateinit var toaster: Toaster
	private var isUpdatingUi = false

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(R.layout.activity_main)

		startLogger(filesDir)

		XLog.i("=".repeat(80))
		XLog.i("Loaded $packageName:$localClassName")

		val markwon: Markwon = Markwon.create(this)
		val featuresText = findViewById<TextView>(R.id.features_text)
		markwon.setMarkdown(featuresText, getString(R.string.features_text))

		val linksText = findViewById<TextView>(R.id.links_text)
		markwon.setMarkdown(linksText, getString(R.string.links_text))

		this.sharedPreferences = PreferenceManager.getDefaultSharedPreferences(this)
		this.backupSharedPreferences =
			this.getSharedPreferences("backup_prefs", Context.MODE_PRIVATE)

		this.contextView = findViewById(R.id.activityMainRoot)
		this.toaster = Toaster(baseContext)
		refreshStickerDirPath()

		bindPreferenceControls()

		val versionText: TextView = findViewById(R.id.versionText)
		var version = getString(R.string.version_text)
		try {
			val packageInfo = packageManager.getPackageInfo(packageName, 0)
			version = packageInfo.versionName ?: version
		} catch (_: PackageManager.NameNotFoundException) {
		}
		versionText.text = version
		XLog.i("Version: $version")
	}

	override fun onResume() {
		super.onResume()
		refreshStickerDirPath()
	}

	private fun bindPreferenceControls() {
		seekBar(findViewById(R.id.iconsPerXSb), findViewById(R.id.iconsPerXLbl), "iconsPerX", 3)
		seekBar(findViewById(R.id.iconSizeSb), findViewById(R.id.iconSizeLbl), "iconSize", 80, 20)
		toggle(findViewById(R.id.showBackButton), "showBackButton", true) {}
		toggle(findViewById(R.id.showSearchButton), "showSearchButton", true) {}
		toggle(findViewById(R.id.vibrate), "vibrate", true) {}
		toggle(findViewById(R.id.vertical), "vertical") { isChecked: Boolean ->
			findViewById<SeekBar>(R.id.iconSizeSb).isEnabled = !isChecked
		}
		toggle(findViewById(R.id.restoreOnClose), "restoreOnClose", false) {}
		toggle(findViewById(R.id.scroll), "scroll", false) {}
		toggle(findViewById(R.id.insensitive_sort), "insensitiveSort", false) {}
		toggle(findViewById(R.id.pngFallback), "isPngFallback", true) {}
	}

	private fun syncControlsFromPreferences() {
		isUpdatingUi = true
		try {
			findViewById<CheckBox>(R.id.showBackButton).isChecked =
				backupSharedPreferences.getBoolean("showBackButton", true)
			findViewById<CheckBox>(R.id.showSearchButton).isChecked =
				backupSharedPreferences.getBoolean("showSearchButton", true)
			findViewById<CheckBox>(R.id.vibrate).isChecked =
				backupSharedPreferences.getBoolean("vibrate", true)
			val isVertical = backupSharedPreferences.getBoolean("vertical", false)
			findViewById<CheckBox>(R.id.vertical).isChecked = isVertical
			findViewById<SeekBar>(R.id.iconSizeSb).isEnabled = !isVertical
			findViewById<CheckBox>(R.id.restoreOnClose).isChecked =
				backupSharedPreferences.getBoolean("restoreOnClose", false)
			findViewById<CheckBox>(R.id.scroll).isChecked =
				backupSharedPreferences.getBoolean("scroll", false)
			findViewById<CheckBox>(R.id.insensitive_sort).isChecked =
				backupSharedPreferences.getBoolean("insensitiveSort", false)
			findViewById<CheckBox>(R.id.pngFallback).isChecked =
				backupSharedPreferences.getBoolean("isPngFallback", true)

			val iconsPerX = backupSharedPreferences.getInt("iconsPerX", 3)
			findViewById<SeekBar>(R.id.iconsPerXSb).progress = iconsPerX
			findViewById<TextView>(R.id.iconsPerXLbl).text = iconsPerX.toString()

			val iconSize = backupSharedPreferences.getInt("iconSize", 80)
			findViewById<SeekBar>(R.id.iconSizeSb).progress = iconSize / 20
			findViewById<TextView>(R.id.iconSizeLbl).text = iconSize.toString()
		} finally {
			isUpdatingUi = false
		}
	}

	private fun backupSettingsToFolder() {
		lifecycleScope.launch(Dispatchers.IO) {
			MediaStorageManager.saveSettingsBackup(applicationContext)
		}
	}

	private val chooseDirResultLauncher =
		registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
			if (result.resultCode == Activity.RESULT_OK) {
				val editor = sharedPreferences.edit()
				val uri = result.data?.data
				val stickerDirPath = uri.toString()
				val contentResolver = applicationContext.contentResolver

				val takeFlags: Int = Intent.FLAG_GRANT_READ_URI_PERMISSION or
					Intent.FLAG_GRANT_WRITE_URI_PERMISSION
				if (uri != null) {
					contentResolver.takePersistableUriPermission(uri, takeFlags)
				}

				editor.putString("stickerDirPath", stickerDirPath)
				editor.putString("lastUpdateDate", Calendar.getInstance().time.toString())
				editor.putString("recentCache", "")
				editor.putString("compatCache", "")
				editor.apply()
				refreshStickerDirPath()

				lifecycleScope.launch(Dispatchers.IO) {
					val restored = MediaStorageManager.restoreSettingsBackup(applicationContext, uri)
					if (restored) {
						withContext(Dispatchers.Main) {
							syncControlsFromPreferences()
							toaster.toast(getString(R.string.settings_restored))
						}
					} else {
						MediaStorageManager.saveSettingsBackup(applicationContext, uri)
					}
					withContext(Dispatchers.Main) {
						importStickers(stickerDirPath)
					}
				}
			}
		}

	private val saveFileLauncher =
		registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
			if (result.resultCode == RESULT_OK) {
				result.data?.data?.also { uri ->
					val dateFormatter = SimpleDateFormat("yyyy-MM-dd", Locale.US)
					val currentDate = Date()
					val logFileName = dateFormatter.format(currentDate)
					val file = File(filesDir, "logs/$logFileName")
					if (file.exists()) {
						contentResolver.openOutputStream(uri)?.use { outputStream ->
							file.inputStream().use { inputStream ->
								inputStream.copyTo(outputStream)
							}
						}
					}
				}
			}
		}

	fun enableKeyboard(ignoredView: View) {
		val intent = Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)
		startActivity(intent)
	}

	fun switchKeyboard(ignoredView: View) {
		val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
		imm.showInputMethodPicker()
	}

	fun restoreSettings(ignoredView: View) {
		lifecycleScope.launch(Dispatchers.IO) {
			val restored = MediaStorageManager.restoreSettingsBackup(applicationContext)
			withContext(Dispatchers.Main) {
				if (restored) {
					syncControlsFromPreferences()
					toaster.toast(getString(R.string.settings_restored))
				} else {
					toaster.toast(getString(R.string.settings_backup_missing))
				}
			}
		}
	}

	fun chooseDir(ignoredView: View) {
		val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
		intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
		intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
		intent.addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
		chooseDirResultLauncher.launch(intent)
	}

	fun saveLogs(ignoredView: View) {
		val saveIntent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
			addCategory(Intent.CATEGORY_OPENABLE)
			type = "text/plain"
			putExtra(Intent.EXTRA_TITLE, "reaktions.log")
		}
		saveFileLauncher.launch(saveIntent)
	}

	fun reloadStickers(ignoredView: View) {
		val stickerDirPath = this.sharedPreferences.getString(
			"stickerDirPath",
			null,
		)
		if (stickerDirPath != null) {
			importStickers(stickerDirPath)
		} else {
			this.toaster.toast(getString(R.string.imported_034))
		}
	}

	private fun importStickers(stickerDirPath: String) {
		toaster.toast(getString(R.string.imported_010))
		val button = findViewById<Button>(R.id.updateStickerPackInfoBtn)
		val button2 = findViewById<Button>(R.id.reloadStickerPackInfoBtn)
		val progressBar = findViewById<LinearProgressIndicator>(R.id.linearProgressIndicator)
		button.isEnabled = false
		button2.isEnabled = false

		lifecycleScope.launch(Dispatchers.IO) {
			val totalStickers =
				StickerImporter(baseContext, toaster, progressBar).importStickers(stickerDirPath)
			MediaStorageManager.bumpLibraryVersion(applicationContext)

			withContext(Dispatchers.Main) {
				if (toaster.messages.size > 0) {
					toaster.toastOnMessages()
				} else {
					toaster.toast(getString(R.string.imported_020, totalStickers))
				}

				val editor = sharedPreferences.edit()
				editor.putInt("numStickersImported", totalStickers)
				editor.putString("lastUpdateDate", Calendar.getInstance().time.toString())
				editor.apply()
				refreshStickerDirPath()
				button.isEnabled = true
				button2.isEnabled = true
			}
		}
	}

	private fun toggle(
		compoundButton: CompoundButton,
		sharedPrefKey: String,
		sharedPrefDefault: Boolean = false,
		callback: (Boolean) -> Unit,
	) {
		isUpdatingUi = true
		compoundButton.isChecked =
			this.backupSharedPreferences.getBoolean(sharedPrefKey, sharedPrefDefault)
		callback(compoundButton.isChecked)
		isUpdatingUi = false

		compoundButton.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
			if (isUpdatingUi) return@setOnCheckedChangeListener
			showChangedPrefText()
			callback(isChecked)
			val editor = this.backupSharedPreferences.edit()
			editor.putBoolean(sharedPrefKey, isChecked)
			editor.apply()
			backupSettingsToFolder()
		}
	}

	private fun seekBar(
		seekBar: SeekBar,
		seekBarLabel: TextView,
		sharedPrefKey: String,
		sharedPrefDefault: Int,
		multiplier: Int = 1,
	) {
		val savedVal = this.backupSharedPreferences.getInt(sharedPrefKey, sharedPrefDefault)
		seekBarLabel.text = savedVal.toString()
		seekBar.progress = savedVal / multiplier
		seekBar.setOnSeekBarChangeListener(
			object : OnSeekBarChangeListener {
				var progressMultiplier = savedVal
				override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
					progressMultiplier = progress * multiplier
					seekBarLabel.text = progressMultiplier.toString()
				}

				override fun onStartTrackingTouch(seekBar: SeekBar) {}
				override fun onStopTrackingTouch(seekBar: SeekBar) {
					if (isUpdatingUi) return
					val editor = backupSharedPreferences.edit()
					editor.putInt(sharedPrefKey, progressMultiplier)
					editor.apply()
					backupSettingsToFolder()
					showChangedPrefText()
				}
			},
		)
	}

	private fun refreshStickerDirPath() {
		findViewById<TextView>(R.id.stickerPackInfoPath).text =
			this.sharedPreferences.getString(
				"stickerDirPath",
				resources.getString(R.string.update_sticker_pack_info_path),
			)
		findViewById<TextView>(R.id.stickerPackInfoDate).text =
			this.sharedPreferences.getString(
				"lastUpdateDate",
				resources.getString(R.string.update_sticker_pack_info_date),
			)
		findViewById<TextView>(R.id.stickerPackInfoTotal).text =
			this.sharedPreferences.getInt("numStickersImported", 0).toString()
	}

	private fun showChangedPrefText() {
		this.toaster.toast(getString(R.string.pref_000))
	}
}
