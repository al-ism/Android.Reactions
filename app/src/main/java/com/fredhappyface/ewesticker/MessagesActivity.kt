package com.fredhappyface.ewesticker

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.fredhappyface.ewesticker.utilities.MediaStorageManager
import com.fredhappyface.ewesticker.utilities.Message
import com.fredhappyface.ewesticker.utilities.MessageSchema
import com.fredhappyface.ewesticker.utilities.MessageStore
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Manage predefined messages. Without an extra it lists the message lists (the `.json` files in the
 * `templates` folder); with [EXTRA_PACK] it shows and edits the messages of that one list.
 */
class MessagesActivity : AppCompatActivity() {

	companion object {
		private const val EXTRA_PACK = "pack"

		fun createIntent(context: Context, pack: String? = null): Intent =
			Intent(context, MessagesActivity::class.java).apply { pack?.let { putExtra(EXTRA_PACK, it) } }
	}

	private class Row(val key: String, val title: String, val subtitle: String)

	private val rowAdapter = RowAdapter()
	private var rows: List<Row> = emptyList()
	private var pack: String? = null
	private var messages: List<Message> = emptyList()
	private var brokenPacks = emptySet<String>()

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(R.layout.activity_messages)
		pack = intent.getStringExtra(EXTRA_PACK)

		val toolbar = findViewById<MaterialToolbar>(R.id.messagesToolbar)
		toolbar.title = pack?.let { MessageStore.displayName(it) } ?: getString(R.string.messages_title)
		toolbar.setNavigationOnClickListener { finish() }
		toolbar.inflateMenu(R.menu.menu_messages)
		toolbar.menu.findItem(R.id.action_add).icon?.mutate()?.setTint(getColor(R.color.onAccent))
		toolbar.setOnMenuItemClickListener {
			if (pack == null) askNewList() else editMessage(null)
			true
		}

		findViewById<RecyclerView>(R.id.messagesList).apply {
			layoutManager = LinearLayoutManager(this@MessagesActivity)
			adapter = rowAdapter
		}
	}

	override fun onResume() {
		super.onResume()
		refresh()
	}

	// ---------- loading ----------

	private fun refresh() {
		lifecycleScope.launch {
			val emptyText = withContext(Dispatchers.IO) { if (pack == null) loadPacks() else loadMessages() }
			rowAdapter.notifyDataSetChanged()
			val empty = findViewById<TextView>(R.id.messagesEmpty)
			empty.text = emptyText
			empty.visibility = if (rows.isEmpty() && emptyText.isNotEmpty()) View.VISIBLE else View.GONE
		}
	}

	/** Returns the text to show when there is nothing to list. */
	private fun loadPacks(): String {
		val root = MediaStorageManager.getInternalRoot(applicationContext)
		val broken = HashSet<String>()
		rows = MessageStore.listPacks(root).map { packPath ->
			val subtitle = when (val parsed = MessageStore.load(applicationContext, packPath)) {
				is MessageSchema.Parsed.Ok ->
					resources.getQuantityString(R.plurals.messages_count, parsed.messages.size, parsed.messages.size)
				is MessageSchema.Parsed.Error -> {
					broken += packPath
					getString(R.string.messages_cant_read) + ": " + parsed.detail
				}
			}
			Row(packPath, MessageStore.displayName(packPath), subtitle)
		}
		brokenPacks = broken
		return getString(R.string.messages_no_lists)
	}

	private fun loadMessages(): String {
		val target = pack ?: return ""
		return when (val parsed = MessageStore.load(applicationContext, target)) {
			is MessageSchema.Parsed.Ok -> {
				messages = parsed.messages
				rows = messages.map { m ->
					if (m.label.isBlank()) Row(m.id, m.text, "") else Row(m.id, m.label, m.text)
				}
				getString(R.string.messages_list_empty)
			}
			is MessageSchema.Parsed.Error -> {
				messages = emptyList()
				rows = emptyList()
				getString(R.string.messages_cant_read) + "\n" + parsed.detail
			}
		}
	}

	// ---------- lists ----------

	private fun askNewList() {
		val input = EditText(this).apply {
			hint = getString(R.string.messages_name_hint)
			setSingleLine()
		}
		val frame = FrameLayout(this).apply {
			val pad = (24 * resources.displayMetrics.density).toInt()
			setPadding(pad, pad / 3, pad, 0)
			addView(input)
		}
		val dialog = MaterialAlertDialogBuilder(this)
			.setTitle(R.string.messages_new_list)
			.setView(frame)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.messages_create, null)
			.show()
		dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
			val name = MessageStore.cleanName(input.text.toString())
			if (name == null) {
				input.error = getString(R.string.messages_error_name)
				return@setOnClickListener
			}
			val newPack = "${MessageStore.ROOT}/$name"
			if (MessageStore.fileFor(applicationContext, newPack).exists()) {
				input.error = getString(R.string.messages_error_exists)
				return@setOnClickListener
			}
			dialog.dismiss()
			lifecycleScope.launch {
				val result = withContext(Dispatchers.IO) { MessageStore.save(applicationContext, newPack, emptyList()) }
				if (result.saved) startActivity(createIntent(this@MessagesActivity, newPack)) else showSaveFailed()
			}
		}
	}

	private fun confirmDeleteList(packPath: String) {
		MaterialAlertDialogBuilder(this)
			.setTitle(getString(R.string.messages_delete_list, MessageStore.displayName(packPath)))
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.messages_delete) { _, _ ->
				lifecycleScope.launch {
					withContext(Dispatchers.IO) { MessageStore.delete(applicationContext, packPath) }
					refresh()
				}
			}
			.show()
	}

	private fun showBroken(packPath: String) {
		val detail = rows.firstOrNull { it.key == packPath }?.subtitle.orEmpty()
		MaterialAlertDialogBuilder(this)
			.setTitle(MessageStore.displayName(packPath))
			.setMessage(detail)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.messages_delete) { _, _ -> confirmDeleteList(packPath) }
			.show()
	}

	// ---------- messages ----------

	private fun editMessage(existing: Message?) {
		val view = LayoutInflater.from(this).inflate(R.layout.dialog_message, null)
		val labelField = view.findViewById<TextInputEditText>(R.id.labelField)
		val textField = view.findViewById<TextInputEditText>(R.id.textField)
		val textLayout = view.findViewById<TextInputLayout>(R.id.textLayout)
		val labelLayout = view.findViewById<TextInputLayout>(R.id.labelLayout)
		labelField.setText(existing?.label.orEmpty())
		textField.setText(existing?.text.orEmpty())

		val builder = MaterialAlertDialogBuilder(this)
			.setTitle(R.string.messages_edit_title)
			.setView(view)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.messages_save, null)
		if (existing != null) builder.setNeutralButton(R.string.messages_remove) { _, _ -> removeMessage(existing) }
		val dialog = builder.show()

		dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
			val label = labelField.text.toString().trim()
			val text = textField.text.toString().trim()
			labelLayout.error = null
			textLayout.error = null
			when {
				text.isEmpty() -> textLayout.error = getString(R.string.messages_error_empty)
				text.length > MessageSchema.MAX_TEXT -> textLayout.error = getString(R.string.messages_error_long, MessageSchema.MAX_TEXT)
				label.length > MessageSchema.MAX_LABEL -> labelLayout.error = getString(R.string.messages_error_long, MessageSchema.MAX_LABEL)
				existing == null && messages.size >= MessageSchema.MAX_MESSAGES ->
					textLayout.error = getString(R.string.messages_error_limit, MessageSchema.MAX_MESSAGES)
				else -> {
					dialog.dismiss()
					val updated = if (existing == null) {
						messages + Message(MessageSchema.newId(messages.map { it.id }.toSet()), label, text)
					} else {
						messages.map { if (it.id == existing.id) Message(it.id, label, text) else it }
					}
					persist(updated)
				}
			}
		}
	}

	private fun removeMessage(message: Message) {
		val before = messages
		persist(messages.filter { it.id != message.id }) {
			Snackbar.make(findViewById(android.R.id.content), R.string.messages_removed, Snackbar.LENGTH_LONG)
				.setAction(R.string.messages_undo) { persist(before) }
				.show()
		}
	}

	/** Saves [updated] (all or nothing) and shows it. [onSaved] runs only after a successful save. */
	private fun persist(updated: List<Message>, onSaved: () -> Unit = {}) {
		val target = pack ?: return
		lifecycleScope.launch {
			val result = withContext(Dispatchers.IO) { MessageStore.save(applicationContext, target, updated) }
			if (!result.saved) {
				showSaveFailed()
				return@launch
			}
			if (!result.mirrored) Toast.makeText(this@MessagesActivity, R.string.messages_not_mirrored, Toast.LENGTH_LONG).show()
			refresh()
			onSaved()
		}
	}

	private fun showSaveFailed() = Toast.makeText(this, R.string.messages_save_failed, Toast.LENGTH_LONG).show()

	// ---------- list ----------

	private inner class RowAdapter : RecyclerView.Adapter<RowAdapter.Holder>() {
		inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
			val title: TextView = view.findViewById(R.id.rowTitle)
			val subtitle: TextView = view.findViewById(R.id.rowSubtitle)
		}

		override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
			Holder(LayoutInflater.from(parent.context).inflate(R.layout.row_message, parent, false))

		override fun onBindViewHolder(holder: Holder, position: Int) {
			val row = rows[position]
			holder.title.text = row.title
			holder.subtitle.text = row.subtitle
			holder.subtitle.visibility = if (row.subtitle.isEmpty()) View.GONE else View.VISIBLE
			holder.itemView.setOnClickListener { onRowClicked(row) }
			holder.itemView.setOnLongClickListener {
				if (pack == null) confirmDeleteList(row.key) else onRowClicked(row)
				true
			}
		}

		override fun getItemCount() = rows.size
	}

	private fun onRowClicked(row: Row) {
		if (pack == null) {
			if (row.key in brokenPacks) showBroken(row.key) else startActivity(createIntent(this, row.key))
		} else {
			messages.firstOrNull { it.id == row.key }?.let { editMessage(it) }
		}
	}
}
