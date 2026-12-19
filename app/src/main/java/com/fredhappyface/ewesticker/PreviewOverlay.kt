package com.fredhappyface.ewesticker

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils

/**
 * The large preview that opens when a file is long-pressed in the keyboard.
 *
 *     ┌──────────────────────────────┐
 *     │ filename (scrolls)         ✕ │   header
 *     ├──────────────────────────────┤
 *     │ Rename     Move      Delete  │   actions (Delete in the error colour only)
 *     │ ┌──────────────────────────┐ │
 *     │ │         media            │ │   tap sends (when enabled)
 *     │ └──────────────────────────┘ │
 *     └──────────────────────────────┘
 *
 * Tapping the dimmed area or ✕ closes it. It is built from plain views, because the keyboard does not
 * run inside the app theme, and takes every colour from the Material 3 palette in `values/colors.xml`.
 */
class PreviewOverlay(
	private val context: Context,
	title: String,
	showSendBadge: Boolean,
	private val onDismiss: () -> Unit,
	private val onSend: () -> Unit,
	onRename: () -> Unit,
	onMove: () -> Unit,
	onDelete: () -> Unit,
) {
	companion object {
		/** A quick double-tap on the grid must not send before the preview has even been seen. */
		private const val OPEN_GUARD_MS = 250L
	}

	val root = FrameLayout(context)

	/** The media (image, video or audio tile) is added here. */
	val mediaContainer = FrameLayout(context)

	private val openedAt = SystemClock.uptimeMillis()
	private val density = context.resources.displayMetrics.density

	private fun dp(value: Int) = (value * density).toInt()
	private fun color(id: Int) = context.getColor(id)

	private fun rounded(fill: Int, radiusDp: Int, strokeColor: Int? = null) = GradientDrawable().apply {
		cornerRadius = dp(radiusDp).toFloat()
		setColor(fill)
		if (strokeColor != null) setStroke(dp(1), strokeColor)
	}

	/** A subtle touch ripple over [content], clipped to a rounded rectangle. */
	private fun ripple(content: android.graphics.drawable.Drawable?, radiusDp: Int): RippleDrawable {
		val pressed = ColorUtils.setAlphaComponent(color(R.color.md_on_surface), 0x1F)
		val mask = GradientDrawable().apply {
			setColor(0xFF000000.toInt())
			cornerRadius = dp(radiusDp).toFloat()
		}
		return RippleDrawable(ColorStateList.valueOf(pressed), content, mask)
	}

	init {
		root.setBackgroundColor(color(R.color.scrim))
		root.isClickable = true
		root.setOnClickListener { onDismiss() }

		val card = LinearLayout(context).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(16), dp(8), dp(16), dp(16))
			background = rounded(color(R.color.md_surface_container_high), 24, color(R.color.md_outline_variant))
			isClickable = true // taps on the card itself must not reach the dimmed area behind it
			layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
				.apply { setMargins(dp(12), dp(8), dp(12), dp(8)) }
		}

		card.addView(buildHeader(title))
		card.addView(buildDivider())
		card.addView(buildActions(onRename, onMove, onDelete))
		card.addView(buildMedia(showSendBadge))
		root.addView(card)
	}

	private fun buildHeader(title: String): View {
		val name = TextView(context).apply {
			text = title
			setTextColor(color(R.color.md_on_surface))
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
			setTypeface(typeface, Typeface.BOLD)
			isSingleLine = true
			ellipsize = TextUtils.TruncateAt.MARQUEE
			marqueeRepeatLimit = -1
			isSelected = true // marquee only runs on a selected view
			layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
		}
		val close = ImageView(context).apply {
			setImageResource(R.drawable.ic_close)
			imageTintList = ColorStateList.valueOf(color(R.color.md_on_surface_variant))
			scaleType = ImageView.ScaleType.CENTER
			contentDescription = context.getString(R.string.close_sticker_preview)
			background = ripple(null, 24)
			layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
			setOnClickListener { onDismiss() }
		}
		return LinearLayout(context).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
			layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48))
			addView(name)
			addView(close)
		}
	}

	private fun buildDivider() = View(context).apply {
		setBackgroundColor(color(R.color.md_outline_variant))
		layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
			.apply { topMargin = dp(4) }
	}

	private fun buildActions(onRename: () -> Unit, onMove: () -> Unit, onDelete: () -> Unit): View {
		val neutral = color(R.color.md_on_surface_variant)
		return LinearLayout(context).apply {
			orientation = LinearLayout.HORIZONTAL
			layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56))
				.apply { topMargin = dp(8); bottomMargin = dp(8) }
			addView(action(R.drawable.ic_rename, "Rename", neutral, onRename))
			addView(action(R.drawable.ic_move, "Move", neutral, onMove))
			// The only coloured action: the destructive one.
			addView(action(R.drawable.ic_delete, "Delete", color(R.color.md_error), onDelete))
		}
	}

	private fun action(icon: Int, label: String, tint: Int, onClick: () -> Unit): View {
		val image = ImageView(context).apply {
			setImageResource(icon)
			imageTintList = ColorStateList.valueOf(tint)
			layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
		}
		val text = TextView(context).apply {
			this.text = label
			setTextColor(tint)
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
			gravity = Gravity.CENTER
		}
		return LinearLayout(context).apply {
			orientation = LinearLayout.VERTICAL
			gravity = Gravity.CENTER
			background = ripple(null, 12)
			layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
			isClickable = true
			setOnClickListener { onClick() }
			addView(image)
			addView(text)
		}
	}

	private fun buildMedia(showSendBadge: Boolean): View {
		mediaContainer.apply {
			background = rounded(color(R.color.md_surface_container_lowest), 16)
			clipToOutline = true // keeps the media inside the rounded corners
			foreground = ripple(null, 16)
			isClickable = true
			layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
			setOnClickListener {
				if (SystemClock.uptimeMillis() - openedAt >= OPEN_GUARD_MS) onSend()
			}
		}
		if (showSendBadge) {
			val badge = ImageView(context).apply {
				setImageResource(R.drawable.ic_send)
				imageTintList = ColorStateList.valueOf(color(R.color.md_on_surface_variant))
				scaleType = ImageView.ScaleType.CENTER
				background = GradientDrawable().apply {
					shape = GradientDrawable.OVAL
					setColor(ColorUtils.setAlphaComponent(color(R.color.md_surface_container_high), 0xD9))
				}
				importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
				isClickable = false
				layoutParams = FrameLayout.LayoutParams(dp(36), dp(36), Gravity.BOTTOM or Gravity.END)
					.apply { setMargins(0, 0, dp(8), dp(8)) }
			}
			mediaContainer.addView(badge)
		}
		return mediaContainer
	}
}
