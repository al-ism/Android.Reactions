package com.fredhappyface.ewesticker.adapter

import android.os.Build
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import coil.request.repeatCount
import com.fredhappyface.ewesticker.R
import com.fredhappyface.ewesticker.utilities.StickerClickListener
import com.fredhappyface.ewesticker.utilities.Utils
import com.fredhappyface.ewesticker.view.StickerPackViewHolder
import java.io.File

class StickerPackAdapter(
	private val iconSize: Int,
	private val stickers: Array<File>,
	private val listener: StickerClickListener,
	private val gestureDetector: GestureDetector,
	private val vibrate: Boolean,
) : RecyclerView.Adapter<StickerPackViewHolder>() {

	override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): StickerPackViewHolder {
		val itemView = LayoutInflater.from(parent.context)
			.inflate(R.layout.sticker_card, parent, false)
		return StickerPackViewHolder(itemView)
	}

	override fun onBindViewHolder(holder: StickerPackViewHolder, position: Int) {
		val stickerFile = stickers[position]
		holder.stickerThumbnail.layoutParams.height = iconSize
		holder.stickerThumbnail.layoutParams.width = iconSize

		if (Utils.isAudio(stickerFile)) {
			holder.stickerThumbnail.dispose()
			holder.stickerThumbnail.setImageBitmap(
				Utils.createAudioTileBitmap(stickerFile.nameWithoutExtension, iconSize),
			)
		} else {
			// Grid tiles play an animation once, then rest (saves CPU/battery in a keyboard).
			holder.stickerThumbnail.load(stickerFile) { repeatCount(0) }
		}

		holder.stickerThumbnail.tag = stickerFile
		holder.stickerThumbnail.setOnClickListener {
			val file = it.tag as File
			if (vibrate && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
				it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_PRESS)
			}
			listener.onStickerClicked(file)
		}
		holder.stickerThumbnail.setOnLongClickListener {
			val file = it.tag as File
			listener.onStickerLongClicked(file)
			return@setOnLongClickListener true
		}
		holder.stickerThumbnail.setOnTouchListener { _, event ->
			return@setOnTouchListener gestureDetector.onTouchEvent(event)
		}
	}

	override fun getItemCount(): Int = stickers.size
}
