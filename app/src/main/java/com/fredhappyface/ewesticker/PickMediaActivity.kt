package com.fredhappyface.ewesticker

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.elvishew.xlog.XLog
import com.fredhappyface.ewesticker.utilities.MediaStorageManager
import com.fredhappyface.ewesticker.utilities.MediaTrimmer
import com.fredhappyface.ewesticker.utilities.PendingSend
import com.fredhappyface.ewesticker.utilities.Utils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Opened from the keyboard's "+" button. Pick a sticker, audio or video file from the phone, it is
 * copied into the matching Reaktions subfolder, can be trimmed, and is then sent to the chat that
 * the keyboard came from.
 */
class PickMediaActivity : AppCompatActivity() {

	companion object {
		private const val STATE_IMPORTED = "imported_path"
		private val PICK_TYPES = arrayOf("image/*", "video/*", "audio/*")

		fun createIntent(context: Context): Intent =
			Intent(context, PickMediaActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
	}

	private var imported: File? = null
	private var progressDialog: Dialog? = null
	private var actionDialog: Dialog? = null

	private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
		if (uri == null) finish() else importPicked(uri)
	}

	private val trimLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
		val trimmedPath = if (result.resultCode == RESULT_OK) {
			result.data?.getStringExtra(MediaTrimActivity.EXTRA_RESULT_PATH)
		} else {
			null
		}
		if (trimmedPath != null) {
			sendAndFinish(File(trimmedPath))
		} else {
			imported?.let { showActions(it) } ?: finish()
		}
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)

		val restored = savedInstanceState?.getString(STATE_IMPORTED)?.let(::File)?.takeIf { it.isFile }
		if (restored != null) {
			imported = restored
			showActions(restored)
		} else if (savedInstanceState == null) {
			picker.launch(PICK_TYPES)
		} else {
			finish()
		}
	}

	override fun onSaveInstanceState(outState: Bundle) {
		super.onSaveInstanceState(outState)
		imported?.let { outState.putString(STATE_IMPORTED, it.absolutePath) }
	}

	override fun onDestroy() {
		progressDialog?.dismiss()
		actionDialog?.dismiss()
		super.onDestroy()
	}

	private fun importPicked(uri: Uri) {
		progressDialog = AlertDialog.Builder(this)
			.setMessage(R.string.pick_importing)
			.setCancelable(false)
			.show()

		lifecycleScope.launch {
			val result = withContext(Dispatchers.IO) {
				val context = applicationContext
				val mime = MediaStorageManager.sniffMimeType(context, uri) ?: contentResolver.getType(uri)
				val folder = Utils.defaultCategoryForMime(mime, displayName(uri))
				MediaStorageManager.importUriToFolder(context, uri, folder, fallbackMime = mime)
			}
			progressDialog?.dismiss()
			result.onSuccess { file ->
				imported = file
				showActions(file)
			}.onFailure { error ->
				XLog.e("Could not import the picked file", error)
				Toast.makeText(this@PickMediaActivity, R.string.pick_failed, Toast.LENGTH_LONG).show()
				finish()
			}
		}
	}

	private fun displayName(uri: Uri): String? = try {
		contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
			if (cursor.moveToFirst()) cursor.getString(0) else null
		}
	} catch (_: Exception) {
		null
	}

	private fun showActions(file: File) {
		val builder = AlertDialog.Builder(this)
			.setTitle(getString(R.string.pick_saved_title, file.parentFile?.name ?: ""))
			.setMessage(file.name)
			.setPositiveButton(R.string.pick_send) { _, _ -> sendAndFinish(file) }
			.setNegativeButton(R.string.pick_keep) { _, _ -> finish() }
			.setOnCancelListener { finish() }
		if (MediaTrimmer.canTrim(file)) {
			builder.setNeutralButton(R.string.pick_trim) { _, _ ->
				trimLauncher.launch(MediaTrimActivity.createIntent(this, file, newTask = false))
			}
		}
		actionDialog = builder.show()
	}

	/** The keyboard owns the input connection, so hand the file over and let it send. */
	private fun sendAndFinish(file: File) {
		PendingSend.set(file)
		finish()
	}
}
