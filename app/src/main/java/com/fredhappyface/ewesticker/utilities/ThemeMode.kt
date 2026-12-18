package com.fredhappyface.ewesticker.utilities

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

/** The app's Light / Dark choice. [SYSTEM] follows the phone's setting. */
enum class ThemeMode(val key: String, private val nightMode: Int) {
	SYSTEM("system", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM),
	LIGHT("light", AppCompatDelegate.MODE_NIGHT_NO),
	DARK("dark", AppCompatDelegate.MODE_NIGHT_YES),
	;

	fun apply() = AppCompatDelegate.setDefaultNightMode(nightMode)

	companion object {
		const val PREF_KEY = "themeMode"

		fun fromKey(key: String?): ThemeMode = entries.firstOrNull { it.key == key } ?: SYSTEM

		/** Reads the SharedPreferences mirror, so this is safe to call on the cold-start path. */
		fun saved(context: Context): ThemeMode = fromKey(backupPrefs(context).getString(PREF_KEY, null))

		fun set(context: Context, mode: ThemeMode) {
			backupPrefs(context).edit().putString(PREF_KEY, mode.key).apply()
			SettingsStore.requestSave(context)
			mode.apply() // recreates visible activities in the new theme
		}
	}
}
