package com.fredhappyface.ewesticker.adapter

import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.fredhappyface.ewesticker.R
import com.fredhappyface.ewesticker.utilities.Message

/** One tappable card per predefined message. Tapping sends its text. */
class MessageAdapter(
	private val messages: List<Message>,
	private val vibrate: Boolean,
	private val onSend: (Message) -> Unit,
) : RecyclerView.Adapter<MessageAdapter.Holder>() {

	class Holder(val card: LinearLayout, val title: TextView, val body: TextView) : RecyclerView.ViewHolder(card)

	override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
		val context = parent.context
		val density = context.resources.displayMetrics.density
		fun dp(value: Int) = (value * density).toInt()

		val title = TextView(context).apply {
			setTextColor(context.getColor(R.color.accent))
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
			setTypeface(typeface, android.graphics.Typeface.BOLD)
			maxLines = 1
			ellipsize = android.text.TextUtils.TruncateAt.END
		}
		val body = TextView(context).apply {
			setTextColor(context.getColor(R.color.fg))
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
			maxLines = 3
			ellipsize = android.text.TextUtils.TruncateAt.END
		}
		val ripple = TypedValue()
		context.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)

		val card = LinearLayout(context).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(16), dp(12), dp(16), dp(12))
			minimumHeight = dp(56)
			background = GradientDrawable().apply {
				cornerRadius = dp(16).toFloat()
				setColor(context.getColor(R.color.bg2))
			}
			if (ripple.resourceId != 0) foreground = context.getDrawable(ripple.resourceId)
			isClickable = true
			isFocusable = true
			layoutParams = RecyclerView.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.WRAP_CONTENT,
			).apply { setMargins(dp(8), dp(4), dp(8), dp(4)) }
			addView(title)
			addView(body)
		}
		return Holder(card, title, body)
	}

	override fun onBindViewHolder(holder: Holder, position: Int) {
		val message = messages[position]
		holder.title.visibility = if (message.label.isBlank()) View.GONE else View.VISIBLE
		holder.title.text = message.label
		holder.body.text = message.text
		holder.card.setOnClickListener {
			if (vibrate) it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_PRESS)
			onSend(message)
		}
	}

	override fun getItemCount(): Int = messages.size
}
