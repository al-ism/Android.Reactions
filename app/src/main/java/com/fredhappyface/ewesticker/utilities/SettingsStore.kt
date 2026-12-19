package com.fredhappyface.ewesticker.utilities

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.system.Os
import com.elvishew.xlog.XLog
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Durable settings: one JSON file, written atomically, mirrored into SharedPreferences.
 *
 * - SharedPreferences ([backupPrefs] / [defaultPrefs]) is the mirror every screen reads at startup,
 *   so launching never waits for a file.
 * - `reaktions_settings.json` in the app's private storage is the durable copy. It is written to a
 *   `.tmp` file, synced to disk, then renamed over the old file. A rename is all-or-nothing, so a
 *   force-close at any moment leaves either the complete old file or the complete new one.
 * - Both carry a timestamp. At startup the newer one wins, so a write lost on either side heals.
 */
object SettingsStore {
	const val FILE_NAME = "reaktions_settings.json"
	private const val TMP_SUFFIX = ".tmp"
	private const val SCHEMA_VERSION = 2
	private const val KEY_UPDATED_AT = "settingsUpdatedAt"

	private const val KEY_ROOT_FOLDER = "stickerDirPath"
	const val KEY_LAST_SYNCED = "lastSyncedAt"

	private val BOOLEANS = listOf(
		"showBackButton" to true,
		"showSearchButton" to true,
		"vibrate" to true,
		"vertical" to false,
		"restoreOnClose" to false,
		"scroll" to false,
		"insensitiveSort" to false,
		"isPngFallback" to true,
		"previewTapSend" to true,
		"closeAfterPreviewSend" to false,
	)
	private val INTS = listOf(
		Triple("iconsPerX", 3, 2..6),
		Triple("iconSize", 80, 40..160),
	)

	private val io = Executors.newSingleThreadExecutor { Thread(it, "settings-io").apply { isDaemon = true } }
	private val writePending = AtomicBoolean(false)

	private fun file(context: Context) = File(context.filesDir, FILE_NAME)

	/** Call once from Application.onCreate. Returns immediately; reconciliation runs off-thread. */
	fun init(context: Context) {
		val app = context.applicationContext
		io.execute { reconcile(app) }
	}

	/** Stamp the mirror as changed and queue a durable write. Cheap; safe to call from any thread. */
	fun requestSave(context: Context) {
		val app = context.applicationContext
		backupPrefs(app).edit().putLong(KEY_UPDATED_AT, System.currentTimeMillis()).apply()
		if (writePending.compareAndSet(false, true)) {
			io.execute {
				writePending.set(false) // changes made after this point queue another write
				writeFile(app)
				MediaStorageManager.saveSettingsBackup(app) // best-effort copy in the visible root
			}
		}
	}

	fun recordSynced(context: Context, timeMillis: Long = System.currentTimeMillis()) {
		defaultPrefs(context).edit().putLong(KEY_LAST_SYNCED, timeMillis).apply()
		requestSave(context)
	}

	/** The JSON as it should be stored, built from the mirror. */
	fun buildJson(context: Context): JSONObject {
		val mirror = backupPrefs(context)
		val prefs = JSONObject()
		for ((key, default) in BOOLEANS) prefs.put(key, mirror.getBoolean(key, default))
		for ((key, default, _) in INTS) prefs.put(key, mirror.getInt(key, default))
		val general = defaultPrefs(context)
		return JSONObject().apply {
			put("schemaVersion", SCHEMA_VERSION)
			put("updatedAt", mirror.getLong(KEY_UPDATED_AT, 0L))
			put("themeMode", ThemeMode.fromKey(mirror.getString(ThemeMode.PREF_KEY, null)).key)
			put("rootFolder", general.getString(KEY_ROOT_FOLDER, null) ?: JSONObject.NULL)
			put("lastSynced", general.getLong(KEY_LAST_SYNCED, 0L))
			put("preferences", prefs)
		}
	}

	/**
	 * Copies the user-facing preferences from [json] into [editor]. Accepts the current format and
	 * the older flat one (keys at the top level) so existing backups keep restoring.
	 */
	fun applyPreferences(json: JSONObject, editor: SharedPreferences.Editor) {
		val prefs = json.optJSONObject("preferences") ?: json
		for ((key, _) in BOOLEANS) if (prefs.has(key)) editor.putBoolean(key, prefs.optBoolean(key))
		for ((key, _, range) in INTS) if (prefs.has(key)) editor.putInt(key, prefs.optInt(key).coerceIn(range))
		if (json.has("themeMode")) editor.putString(ThemeMode.PREF_KEY, ThemeMode.fromKey(json.optString("themeMode")).key)
	}

	fun parse(text: String): JSONObject? = try {
		JSONObject(text)
	} catch (_: Exception) {
		null
	}

	private fun readFile(file: File): JSONObject? =
		if (file.isFile) runCatching { parse(file.readText(Charsets.UTF_8)) }.getOrNull() else null

	private fun writeFile(context: Context) {
		val target = file(context)
		val tmp = File(target.parentFile, FILE_NAME + TMP_SUFFIX)
		try {
			val bytes = buildJson(context).toString(2).toByteArray(Charsets.UTF_8)
			FileOutputStream(tmp).use { out ->
				out.write(bytes)
				out.flush()
				out.fd.sync() // data is on disk before the rename makes it visible
			}
			Os.rename(tmp.path, target.path) // atomic replace
		} catch (e: Exception) {
			tmp.delete()
			XLog.e("Could not save $FILE_NAME", e)
		}
	}

	private fun reconcile(context: Context) {
		try {
			val target = file(context)
			File(target.parentFile, FILE_NAME + TMP_SUFFIX).delete() // left behind by a killed save
			val mirror = backupPrefs(context)
			val mirrorAt = mirror.getLong(KEY_UPDATED_AT, 0L)
			val stored = readFile(target)

			if (target.isFile && stored == null) {
				XLog.w("$FILE_NAME was unreadable; rebuilding it from the mirror")
				target.renameTo(File(target.parentFile, "$FILE_NAME.corrupt"))
			}
			val storedAt = stored?.optLong("updatedAt", 0L) ?: -1L

			when {
				storedAt > mirrorAt -> restoreMirror(context, stored!!)
				storedAt < mirrorAt || stored == null -> writeFile(context)
			}
		} catch (e: Exception) {
			XLog.e("Settings reconcile failed", e)
		}
	}

	private fun restoreMirror(context: Context, json: JSONObject) {
		val before = ThemeMode.saved(context)
		val editor = backupPrefs(context).edit()
		applyPreferences(json, editor)
		editor.putLong(KEY_UPDATED_AT, json.optLong("updatedAt", 0L)).commit()

		val general = defaultPrefs(context).edit()
		if (defaultPrefs(context).getString(KEY_ROOT_FOLDER, null) == null) {
			json.optString("rootFolder").takeIf { it.isNotEmpty() && it != "null" }?.let {
				general.putString(KEY_ROOT_FOLDER, it)
			}
		}
		if (defaultPrefs(context).getLong(KEY_LAST_SYNCED, 0L) == 0L) {
			general.putLong(KEY_LAST_SYNCED, json.optLong("lastSynced", 0L))
		}
		general.commit()

		val after = ThemeMode.saved(context)
		if (after != before) Handler(Looper.getMainLooper()).post { after.apply() }
	}
}
