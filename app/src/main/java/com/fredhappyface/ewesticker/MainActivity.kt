package com.fredhappyface.ewesticker

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.elvishew.xlog.XLog
import com.fredhappyface.ewesticker.utilities.LibraryWarnings
import com.fredhappyface.ewesticker.utilities.MediaStorageManager
import com.fredhappyface.ewesticker.utilities.MediaValidator
import com.fredhappyface.ewesticker.utilities.SettingsStore
import com.fredhappyface.ewesticker.utilities.StickerImporter
import com.fredhappyface.ewesticker.utilities.Toaster
import com.fredhappyface.ewesticker.utilities.Utils
import com.fredhappyface.ewesticker.utilities.defaultPrefs
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

class MainActivity : AppCompatActivity() {
	companion object {
		private const val MAX_WARNINGS_SHOWN = 100
	}

	private lateinit var sharedPreferences: SharedPreferences
	private lateinit var toaster: Toaster
	private var importing = false

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(R.layout.activity_main)

		XLog.i("=".repeat(80))
		XLog.i("Loaded $packageName:$localClassName")

		this.sharedPreferences = defaultPrefs(this)
		this.toaster = Toaster(baseContext)
		refreshLibraryInfo()
	}

	override fun onResume() {
		super.onResume()
		refreshLibraryInfo()
	}

	private val chooseDirResultLauncher =
		registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
			if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
			val uri = result.data?.data ?: return@registerForActivityResult
			val stickerDirPath = uri.toString()

			val takeFlags: Int = Intent.FLAG_GRANT_READ_URI_PERMISSION or
				Intent.FLAG_GRANT_WRITE_URI_PERMISSION
			applicationContext.contentResolver.takePersistableUriPermission(uri, takeFlags)

			sharedPreferences.edit()
				.putString("stickerDirPath", stickerDirPath)
				.putString("recentCache", "")
				.putString("compatCache", "")
				.apply()
			SettingsStore.requestSave(applicationContext)
			refreshLibraryInfo()

			lifecycleScope.launch(Dispatchers.IO) {
				val restored = MediaStorageManager.restoreSettingsBackupIfPresent(baseContext, uri)
				if (!restored) {
					MediaStorageManager.saveSettingsBackup(baseContext, uri)
				}
				withContext(Dispatchers.Main) {
					if (restored) {
						toaster.toast("Restored settings from ${MediaStorageManager.SETTINGS_FILE_NAME}")
					}
					importStickers(stickerDirPath)
				}
			}
		}

	fun enableKeyboard(ignoredView: View) {
		startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
	}

	fun switchKeyboard(ignoredView: View) {
		val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
		imm.showInputMethodPicker()
	}

	fun openMediaManager(ignoredView: View) {
		startActivity(Intent(this, MediaManagerActivity::class.java))
	}

	fun openMessages(ignoredView: View) {
		startActivity(MessagesActivity.createIntent(this))
	}

	fun openPreferences(ignoredView: View) {
		startActivity(Intent(this, PreferencesActivity::class.java))
	}

	fun chooseDir(ignoredView: View) {
		if (importing) return
		val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
		intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
		intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
		intent.addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
		chooseDirResultLauncher.launch(intent)
	}

	fun reloadStickers(ignoredView: View) {
		if (importing) return
		val stickerDirPath = this.sharedPreferences.getString("stickerDirPath", null)
		if (stickerDirPath != null) {
			importStickers(stickerDirPath)
		} else {
			this.toaster.toast(getString(R.string.imported_034))
		}
	}

	fun showAbout(ignoredView: View) {
		var version = getString(R.string.version_text)
		try {
			version = packageManager.getPackageInfo(packageName, 0).versionName ?: version
		} catch (_: PackageManager.NameNotFoundException) {
		}
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.app_name)
			.setMessage(
				listOf(
					getString(R.string.about_version, version),
					getString(R.string.license_text),
					getString(R.string.about_icons),
				).joinToString("\n\n"),
			)
			.setPositiveButton(android.R.string.ok, null)
			.show()
	}

	private fun importStickers(stickerDirPath: String) {
		if (importing) return
		importing = true
		toaster.toast(getString(R.string.imported_010))
		val chooseButton = findViewById<Button>(R.id.updateStickerPackInfoBtn)
		val reloadButton = findViewById<Button>(R.id.reloadStickerPackInfoBtn)
		val progressBar = findViewById<LinearProgressIndicator>(R.id.linearProgressIndicator)
		chooseButton.isEnabled = false
		reloadButton.isEnabled = false

		lifecycleScope.launch(Dispatchers.IO) {
			try {
				val total = StickerImporter(baseContext, toaster, progressBar).importStickers(stickerDirPath)
				SettingsStore.recordSynced(applicationContext)

				withContext(Dispatchers.Main) {
					if (toaster.messages.size > 0) {
						toaster.toastOnMessages()
					} else {
						toaster.toast(getString(R.string.imported_020, total))
					}
					sharedPreferences.edit()
						.putInt("numStickersImported", total)
						.putLong("libraryVersion", System.currentTimeMillis())
						.apply()
					refreshLibraryInfo()
				}
			} finally {
				withContext(Dispatchers.Main) {
					importing = false
					chooseButton.isEnabled = true
					reloadButton.isEnabled = true
				}
			}
		}
	}

	/** What is wrong with files in the Stickers folder, grouped by problem. */
	fun showWarnings(ignoredView: View) {
		val warnings = LibraryWarnings.load(this)
		if (warnings.isEmpty()) return
		val density = resources.displayMetrics.density
		fun dp(value: Int) = (value * density).toInt()

		val content = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(24), dp(4), dp(24), dp(8))
		}
		warnings.groupBy { it.status }.toSortedMap().forEach { (status, items) ->
			content.addView(
				TextView(this).apply {
					text = "${warningTitle(status)} (${items.size})"
					setTextColor(getColor(R.color.accent))
					setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
					setTypeface(typeface, Typeface.BOLD)
					setPadding(0, dp(12), 0, dp(4))
				},
			)
			items.take(MAX_WARNINGS_SHOWN).forEach { warning ->
				content.addView(
					TextView(this).apply {
						text = warning.path
						setTextColor(getColor(R.color.fg))
						setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
						setPadding(0, dp(3), 0, 0)
					},
				)
				if (status == MediaValidator.MISMATCH || status >= MediaValidator.BAD_JSON) {
					content.addView(
						TextView(this).apply {
							text = if (status == MediaValidator.MISMATCH) {
								getString(
									R.string.warn_detail_mismatch,
									warning.detail,
									warning.path.substringAfterLast('.', ""),
								)
							} else {
								warning.detail
							}
							setTextColor(getColor(R.color.fg_muted))
							setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
						},
					)
				}
			}
			if (items.size > MAX_WARNINGS_SHOWN) {
				content.addView(
					TextView(this).apply {
						text = getString(R.string.warn_more, items.size - MAX_WARNINGS_SHOWN)
						setTextColor(getColor(R.color.fg_muted))
						setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
						setPadding(0, dp(3), 0, 0)
					},
				)
			}
		}

		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.warning_panel_title)
			.setView(ScrollView(this).apply { addView(content) })
			.setPositiveButton(android.R.string.ok, null)
			.show()
	}

	private fun warningTitle(status: Int): String = getString(
		when (status) {
			MediaValidator.VIDEO -> R.string.warn_title_video
			MediaValidator.AUDIO -> R.string.warn_title_audio
			MediaValidator.NOT_IMAGE -> R.string.warn_title_not_image
			MediaValidator.MISMATCH -> R.string.warn_title_mismatch
			MediaValidator.EMPTY -> R.string.warn_title_empty
			MediaValidator.UNREADABLE -> R.string.warn_title_unreadable
			MediaValidator.BAD_JSON -> R.string.warn_title_bad_json
			MediaValidator.BAD_SCHEMA -> R.string.warn_title_bad_schema
			else -> R.string.warn_title_unsupported
		},
	)

	/** Folder, last-synced time (device local time) and item count, in plain language. */
	private fun refreshLibraryInfo() {
		val warnings = LibraryWarnings.load(this)
		findViewById<View>(R.id.warningRow).visibility = if (warnings.isEmpty()) View.GONE else View.VISIBLE
		findViewById<TextView>(R.id.warningText).text =
			resources.getQuantityString(R.plurals.library_warning_count, warnings.size, warnings.size)

		val path = sharedPreferences.getString("stickerDirPath", null)
		findViewById<TextView>(R.id.stickerPackInfoPath).text =
			if (path != null) Utils.friendlyTreePath(path) else getString(R.string.update_sticker_pack_info_path)

		val syncedAt = sharedPreferences.getLong(SettingsStore.KEY_LAST_SYNCED, 0L)
		findViewById<TextView>(R.id.stickerPackInfoDate).text = if (path != null && syncedAt > 0L) {
			val items = sharedPreferences.getInt("numStickersImported", 0)
			getString(
				R.string.library_status,
				getString(
					R.string.library_last_synced,
					DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(syncedAt)),
				),
				resources.getQuantityString(R.plurals.library_items, items, items),
			)
		} else {
			getString(R.string.library_never_synced)
		}
	}
}
