package com.fredhappyface.ewesticker.utilities

import android.content.Context
import android.content.SharedPreferences

/** Same file that `PreferenceManager.getDefaultSharedPreferences()` used, without the dependency. */
fun defaultPrefs(context: Context): SharedPreferences =
	context.getSharedPreferences("${context.packageName}_preferences", Context.MODE_PRIVATE)

/** Preferences mirrored to `reaktions_settings.json` in the root folder. */
fun backupPrefs(context: Context): SharedPreferences =
	context.getSharedPreferences("backup_prefs", Context.MODE_PRIVATE)
