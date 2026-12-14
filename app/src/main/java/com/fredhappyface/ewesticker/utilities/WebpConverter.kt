package com.fredhappyface.ewesticker.utilities

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlin.math.min
import kotlin.math.roundToInt

object WebpConverter {

	private const val MAX_GIF_DIM = 384
	private const val MAX_MP4_DIM = 512
	private const val MAX_ANIM_FRAMES = 150
	private const val MP4_FPS = 30
	private const val MP4_FRAME_US = 33_333L

	enum class TargetFormat(val extension: String, val label: String) {
		KEEP_WEBP("webp", "Keep original WebP"),
		PNG("png", "PNG (Static)"),
		GIF("gif", "GIF (Animated)"),
		MP4("mp4", "MP4 (Video)"),
	}

	data class WebpInfo(
		val isWebp: Boolean,
		val isAnimated: Boolean,
		val frameCount: Int,
		val width: Int,
		val height: Int,
	)

	private data class AnmfChunk(
		val x: Int,
		val y: Int,
		val w: Int,
		val h: Int,
		val durationMs: Int,
		val disposeToBackground: Boolean,
		val doNotBlend: Boolean,
		val subChunksOffset: Int,
		val subChunksLength: Int,
	)

	private data class ParsedWebp(
		val info: WebpInfo,
		val frames: List<AnmfChunk>,
	)

	fun inspect(context: Context, uri: Uri): WebpInfo {
		val bytes = readUriBytes(context, uri) ?: return WebpInfo(false, false, 0, 0, 0)
		return parseWebp(bytes).info
	}

	fun convert(
		context: Context,
		sourceUri: Uri,
		outputFile: File,
		targetFormat: TargetFormat,
	): Result<File> {
		val bytes = readUriBytes(context, sourceUri)
			?: return Result.failure(IOException("Cannot read WebP file"))
		val parsed = parseWebp(bytes)
		if (!parsed.info.isWebp) {
			return Result.failure(IllegalArgumentException("Input is not a valid WebP file"))
		}

		return try {
			when (targetFormat) {
				TargetFormat.KEEP_WEBP -> {
					outputFile.writeBytes(bytes)
				}
				TargetFormat.PNG -> {
					convertToPng(bytes, parsed, outputFile)
				}
				TargetFormat.GIF -> {
					convertToGif(bytes, parsed, outputFile)
				}
				TargetFormat.MP4 -> {
					convertToMp4(bytes, parsed, outputFile)
				}
			}
			Result.success(outputFile)
		} catch (e: Exception) {
			outputFile.delete()
			Result.failure(e)
		}
	}

	private fun readUriBytes(context: Context, uri: Uri): ByteArray? {
		return try {
			context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
		} catch (_: Exception) {
			null
		}
	}

	private fun ascii(data: ByteArray, offset: Int, len: Int): String {
		if (offset < 0 || offset + len > data.size) return ""
		return String(data, offset, len, Charsets.US_ASCII)
	}

	private fun readUInt24LE(data: ByteArray, offset: Int): Int {
		return (data[offset].toInt() and 0xFF) or
			((data[offset + 1].toInt() and 0xFF) shl 8) or
			((data[offset + 2].toInt() and 0xFF) shl 16)
	}

	private fun readUInt32LE(data: ByteArray, offset: Int): Long {
		return (data[offset].toLong() and 0xFFL) or
			((data[offset + 1].toLong() and 0xFFL) shl 8) or
			((data[offset + 2].toLong() and 0xFFL) shl 16) or
			((data[offset + 3].toLong() and 0xFFL) shl 24)
	}

	private fun parseWebp(data: ByteArray): ParsedWebp {
		if (data.size < 16 || ascii(data, 0, 4) != "RIFF" || ascii(data, 8, 4) != "WEBP") {
			return ParsedWebp(WebpInfo(false, false, 0, 0, 0), emptyList())
		}

		var hasAnimFlag = false
		var canvasW = 0
		var canvasH = 0
		val frames = mutableListOf<AnmfChunk>()

		var pos = 12
		while (pos + 8 <= data.size) {
			val fourCc = ascii(data, pos, 4)
			val chunkSize = readUInt32LE(data, pos + 4)
			if (chunkSize < 0L || chunkSize > data.size.toLong()) break
			val payloadStart = pos + 8
			val payloadEnd = minOf(payloadStart + chunkSize.toInt(), data.size)
			val payloadLen = (payloadEnd - payloadStart).coerceAtLeast(0)

			when (fourCc) {
				"VP8X" -> {
					if (payloadLen >= 10) {
						val flags = data[payloadStart].toInt() and 0xFF
						hasAnimFlag = (flags and 0x02) != 0
						canvasW = readUInt24LE(data, payloadStart + 4) + 1
						canvasH = readUInt24LE(data, payloadStart + 7) + 1
					}
				}
				"ANMF" -> {
					if (payloadLen > 16) {
						val fx = readUInt24LE(data, payloadStart) * 2
						val fy = readUInt24LE(data, payloadStart + 3) * 2
						val fw = readUInt24LE(data, payloadStart + 6) + 1
						val fh = readUInt24LE(data, payloadStart + 9) + 1
						val rawDuration = readUInt24LE(data, payloadStart + 12)
						val duration = if (rawDuration <= 0) 80 else rawDuration.coerceIn(20, 5000)
						val flags = data[payloadStart + 15].toInt() and 0xFF
						val disposeToBg = (flags and 0x01) != 0
						val doNotBlend = (flags and 0x02) != 0
						frames.add(
							AnmfChunk(
								x = fx,
								y = fy,
								w = fw,
								h = fh,
								durationMs = duration,
								disposeToBackground = disposeToBg,
								doNotBlend = doNotBlend,
								subChunksOffset = payloadStart + 16,
								subChunksLength = payloadLen - 16,
							),
						)
					}
				}
			}

			val step = chunkSize.toInt() + (chunkSize.toInt() and 1)
			if (step < 0) break
			pos = payloadStart + step
		}

		val isAnimated = hasAnimFlag || frames.size > 1
		val frameCount = if (frames.isNotEmpty()) frames.size else 1
		return ParsedWebp(
			info = WebpInfo(
				isWebp = true,
				isAnimated = isAnimated,
				frameCount = frameCount,
				width = canvasW,
				height = canvasH,
			),
			frames = frames,
		)
	}

	private fun wrapFrameAsWebp(data: ByteArray, frame: AnmfChunk): ByteArray {
		val subLen = frame.subChunksLength
		val needsPad = (subLen and 1) == 1
		val paddedSubLen = subLen + if (needsPad) 1 else 0
		val hasAlphaChunk = subLen >= 4 && ascii(data, frame.subChunksOffset, 4) == "ALPH"

		val out = ByteArrayOutputStream(paddedSubLen + 32)
		val riffPayloadSize = 4 + (if (hasAlphaChunk) 18 else 0) + paddedSubLen

		out.write("RIFF".toByteArray(Charsets.US_ASCII))
		writeInt32LE(out, riffPayloadSize)
		out.write("WEBP".toByteArray(Charsets.US_ASCII))

		if (hasAlphaChunk) {
			out.write("VP8X".toByteArray(Charsets.US_ASCII))
			writeInt32LE(out, 10)
			out.write(0x10) // Alpha flag
			out.write(0)
			out.write(0)
			out.write(0)
			writeInt24LE(out, (frame.w - 1).coerceAtLeast(0))
			writeInt24LE(out, (frame.h - 1).coerceAtLeast(0))
		}

		out.write(data, frame.subChunksOffset, subLen)
		if (needsPad) {
			out.write(0)
		}
		return out.toByteArray()
	}

	private fun writeInt16LE(out: OutputStream, value: Int) {
		out.write(value and 0xFF)
		out.write((value ushr 8) and 0xFF)
	}

	private fun writeInt24LE(out: OutputStream, value: Int) {
		out.write(value and 0xFF)
		out.write((value ushr 8) and 0xFF)
		out.write((value ushr 16) and 0xFF)
	}

	private fun writeInt32LE(out: OutputStream, value: Int) {
		out.write(value and 0xFF)
		out.write((value ushr 8) and 0xFF)
		out.write((value ushr 16) and 0xFF)
		out.write((value ushr 24) and 0xFF)
	}

	private fun decodeFirstBitmap(bytes: ByteArray, parsed: ParsedWebp): Bitmap {
		if (parsed.frames.isNotEmpty()) {
			val first = parsed.frames.first()
			val wrapped = wrapFrameAsWebp(bytes, first)
			val frameBmp = BitmapFactory.decodeByteArray(wrapped, 0, wrapped.size)
			if (frameBmp != null) {
				val cw = parsed.info.width.takeIf { it > 0 } ?: (first.x + first.w)
				val ch = parsed.info.height.takeIf { it > 0 } ?: (first.y + first.h)
				if (first.x == 0 && first.y == 0 && frameBmp.width == cw && frameBmp.height == ch) {
					return frameBmp
				}
				val canvasBmp = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
				val canvas = Canvas(canvasBmp)
				canvas.drawBitmap(frameBmp, first.x.toFloat(), first.y.toFloat(), null)
				frameBmp.recycle()
				return canvasBmp
			}
		}
		return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
			?: throw IOException("Could not decode WebP image")
	}

	private fun streamCompositedFrames(
		bytes: ByteArray,
		parsed: ParsedWebp,
		maxDim: Int,
		onFrame: (bitmap: Bitmap, durationMs: Int, outW: Int, outH: Int) -> Unit,
	) {
		if (parsed.frames.isEmpty()) {
			val single = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
				?: throw IOException("Could not decode WebP image")
			val (tw, th) = fitDimensions(single.width, single.height, maxDim)
			val scaled = if (tw == single.width && th == single.height) {
				single
			} else {
				Bitmap.createScaledBitmap(single, tw, th, true).also { single.recycle() }
			}
			try {
				onFrame(scaled, 100, tw, th)
			} finally {
				scaled.recycle()
			}
			return
		}

		val canvasW = parsed.info.width.takeIf { it > 0 }
			?: parsed.frames.maxOf { it.x + it.w }.coerceAtLeast(1)
		val canvasH = parsed.info.height.takeIf { it > 0 }
			?: parsed.frames.maxOf { it.y + it.h }.coerceAtLeast(1)

		val (outW, outH) = fitDimensions(canvasW, canvasH, maxDim)
		val canvasBmp = Bitmap.createBitmap(canvasW, canvasH, Bitmap.Config.ARGB_8888)
		val canvas = Canvas(canvasBmp)

		val srcOverPaint = Paint(Paint.FILTER_BITMAP_FLAG)
		val srcPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
			xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
		}
		val clearPaint = Paint().apply {
			xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
		}

		val step = ((parsed.frames.size + MAX_ANIM_FRAMES - 1) / MAX_ANIM_FRAMES).coerceAtLeast(1)
		var pendingDuration = 0
		var emittedAny = false

		try {
			for ((idx, frame) in parsed.frames.withIndex()) {
				val wrapped = wrapFrameAsWebp(bytes, frame)
				val decoded = BitmapFactory.decodeByteArray(wrapped, 0, wrapped.size)
				if (decoded != null) {
					val paint = if (frame.doNotBlend) srcPaint else srcOverPaint
					canvas.drawBitmap(decoded, frame.x.toFloat(), frame.y.toFloat(), paint)
					decoded.recycle()
				}

				pendingDuration += frame.durationMs
				val shouldEmit = (idx % step == 0) || (idx == parsed.frames.lastIndex)
				if (shouldEmit) {
					if (outW == canvasW && outH == canvasH) {
						onFrame(canvasBmp, pendingDuration, outW, outH)
					} else {
						val scaled = Bitmap.createScaledBitmap(canvasBmp, outW, outH, true)
						try {
							onFrame(scaled, pendingDuration, outW, outH)
						} finally {
							scaled.recycle()
						}
					}
					pendingDuration = 0
					emittedAny = true
				}

				if (frame.disposeToBackground) {
					canvas.drawRect(
						frame.x.toFloat(),
						frame.y.toFloat(),
						(frame.x + frame.w).toFloat(),
						(frame.y + frame.h).toFloat(),
						clearPaint,
					)
				}
			}
		} finally {
			canvasBmp.recycle()
		}

		if (!emittedAny) {
			throw IOException("No frames could be decoded from animated WebP")
		}
	}

	private fun fitDimensions(w: Int, h: Int, maxDim: Int): Pair<Int, Int> {
		val safeW = w.coerceAtLeast(1)
		val safeH = h.coerceAtLeast(1)
		if (safeW <= maxDim && safeH <= maxDim) return safeW to safeH
		val scale = min(maxDim.toFloat() / safeW, maxDim.toFloat() / safeH)
		return (safeW * scale).roundToInt().coerceAtLeast(1) to
			(safeH * scale).roundToInt().coerceAtLeast(1)
	}

	private fun convertToPng(bytes: ByteArray, parsed: ParsedWebp, outputFile: File) {
		val bmp = decodeFirstBitmap(bytes, parsed)
		try {
			FileOutputStream(outputFile).buffered().use { out ->
				if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, out)) {
					throw IOException("PNG encoding failed")
				}
			}
		} finally {
			bmp.recycle()
		}
	}

	private fun convertToGif(bytes: ByteArray, parsed: ParsedWebp, outputFile: File) {
		BufferedOutputStream(FileOutputStream(outputFile), 64 * 1024).use { out ->
			var encoder: SimpleGifEncoder? = null
			streamCompositedFrames(bytes, parsed, MAX_GIF_DIM) { frameBmp, durationMs, outW, outH ->
				if (encoder == null) {
					encoder = SimpleGifEncoder(out, outW, outH).also { it.writeHeader() }
				}
				encoder?.writeFrame(frameBmp, durationMs)
			}
			val finished = encoder ?: throw IOException("No frames written to GIF")
			finished.finish()
		}
	}

	private fun convertToMp4(bytes: ByteArray, parsed: ParsedWebp, outputFile: File) {
		val srcW = parsed.info.width.takeIf { it > 0 } ?: 512
		val srcH = parsed.info.height.takeIf { it > 0 } ?: 512
		val (scaledW, scaledH) = fitDimensions(srcW, srcH, MAX_MP4_DIM)
		// Align to multiples of 16 for broad hardware H.264 encoder compatibility
		val encW = (((scaledW + 8) / 16) * 16).coerceIn(64, MAX_MP4_DIM)
		val encH = (((scaledH + 8) / 16) * 16).coerceIn(64, MAX_MP4_DIM)

		val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, encW, encH).apply {
			setInteger(
				MediaFormat.KEY_COLOR_FORMAT,
				MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface,
			)
			setInteger(MediaFormat.KEY_BIT_RATE, 1_500_000)
			setInteger(MediaFormat.KEY_FRAME_RATE, MP4_FPS)
			setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
		}

		val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
		var muxer: MediaMuxer? = null
		var surface: android.view.Surface? = null
		var muxerStarted = false
		var videoTrackIndex = -1
		var nextOutputPtsUs = 0L
		val bufferInfo = MediaCodec.BufferInfo()
		val drawPaint = Paint(Paint.FILTER_BITMAP_FLAG)

		fun drainEncoder(endOfStream: Boolean) {
			if (endOfStream) {
				codec.signalEndOfInputStream()
			}
			var tryAgainCount = 0
			while (true) {
				val outputIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
				when {
					outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
						if (!endOfStream) break
						tryAgainCount++
						if (tryAgainCount > 400) break
					}
					outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
						if (!muxerStarted) {
							val m = muxer ?: throw IOException("Muxer not initialized")
							videoTrackIndex = m.addTrack(codec.outputFormat)
							m.start()
							muxerStarted = true
						}
					}
					outputIndex >= 0 -> {
						tryAgainCount = 0
						val encodedData = codec.getOutputBuffer(outputIndex)
						if (encodedData != null) {
							if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
								bufferInfo.size = 0
							}
							if (bufferInfo.size > 0 && muxerStarted) {
								bufferInfo.presentationTimeUs = nextOutputPtsUs
								nextOutputPtsUs += MP4_FRAME_US
								encodedData.position(bufferInfo.offset)
								encodedData.limit(bufferInfo.offset + bufferInfo.size)
								muxer?.writeSampleData(videoTrackIndex, encodedData, bufferInfo)
							}
						}
						codec.releaseOutputBuffer(outputIndex, false)
						if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
							break
						}
					}
				}
			}
		}

		try {
			codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
			surface = codec.createInputSurface()
			codec.start()
			muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

			var totalFramesPosted = 0
			val activeSurface = surface ?: throw IOException("Could not create encoder surface")

			streamCompositedFrames(bytes, parsed, MAX_MP4_DIM) { frameBmp, durationMs, _, _ ->
				val repeatCount = if (!parsed.info.isAnimated) {
					15 // 0.5s clip if user saves a static WebP into video/ as MP4
				} else {
					(durationMs / 33.33).roundToInt().coerceIn(1, 90)
				}

				val scale = min(encW.toFloat() / frameBmp.width, encH.toFloat() / frameBmp.height)
				val dw = (frameBmp.width * scale).roundToInt()
				val dh = (frameBmp.height * scale).roundToInt()
				val left = (encW - dw) / 2
				val top = (encH - dh) / 2
				val destRect = Rect(left, top, left + dw, top + dh)

				repeat(repeatCount) {
					val canvas = activeSurface.lockCanvas(null)
					try {
						canvas.drawColor(Color.BLACK)
						canvas.drawBitmap(frameBmp, null, destRect, drawPaint)
					} finally {
						activeSurface.unlockCanvasAndPost(canvas)
					}
					totalFramesPosted++
					drainEncoder(endOfStream = false)
				}
			}

			if (totalFramesPosted == 0) {
				throw IOException("No frames were encoded into MP4")
			}

			drainEncoder(endOfStream = true)
		} finally {
			try {
				codec.stop()
			} catch (_: Exception) {
			}
			try {
				codec.release()
			} catch (_: Exception) {
			}
			try {
				surface?.release()
			} catch (_: Exception) {
			}
			try {
				if (muxerStarted) {
					muxer?.stop()
				}
			} catch (_: Exception) {
			}
			try {
				muxer?.release()
			} catch (_: Exception) {
			}
		}
	}

	/**
	 * Lightweight GIF89a encoder with per-frame 5-5-5 median-cut quantization
	 * (255 colors + reserved transparent index 255) and streaming LZW compression.
	 */
	private class SimpleGifEncoder(
		private val out: OutputStream,
		private val width: Int,
		private val height: Int,
	) {
		private val transparentIndex = 255
		private val histCounts = IntArray(32768)
		private val colorMap = IntArray(32768)
		private val palette = ByteArray(256 * 3)

		// LZW hash table (generation-stamped for O(1) clear)
		private val hashSize = 8197
		private val hashKeys = IntArray(hashSize)
		private val hashValues = IntArray(hashSize)
		private val hashStamps = IntArray(hashSize)
		private var hashGeneration = 1

		private val subBlock = ByteArray(255)
		private var subBlockPos = 0
		private var bitBuffer = 0
		private var bitCount = 0

		fun writeHeader() {
			out.write("GIF89a".toByteArray(Charsets.US_ASCII))
			writeInt16LE(out, width)
			writeInt16LE(out, height)
			out.write(0x70) // No global color table, 8-bit color resolution
			out.write(0x00) // Background color index
			out.write(0x00) // Pixel aspect ratio

			// Netscape 2.0 Application Extension for infinite looping
			out.write(0x21)
			out.write(0xFF)
			out.write(0x0B)
			out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
			out.write(0x03)
			out.write(0x01)
			writeInt16LE(out, 0) // Loop forever
			out.write(0x00)
		}

		fun writeFrame(bitmap: Bitmap, durationMs: Int) {
			val w = bitmap.width
			val h = bitmap.height
			val pixels = IntArray(w * h)
			bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

			quantizeFrame(pixels)

			val indexed = ByteArray(pixels.size)
			for (i in pixels.indices) {
				val argb = pixels[i]
				val a = (argb ushr 24) and 0xFF
				if (a < 128) {
					indexed[i] = transparentIndex.toByte()
				} else {
					val r = (argb ushr 16) and 0xFF
					val g = (argb ushr 8) and 0xFF
					val b = argb and 0xFF
					val key = ((r and 0xF8) shl 7) or ((g and 0xF8) shl 2) or (b ushr 3)
					indexed[i] = colorMap[key].toByte()
				}
			}

			// Graphic Control Extension: disposal = 2 (restore background), transparent flag = 1
			val delayCs = (durationMs / 10).coerceIn(2, 65535)
			out.write(0x21)
			out.write(0xF9)
			out.write(0x04)
			out.write(0x09)
			writeInt16LE(out, delayCs)
			out.write(transparentIndex)
			out.write(0x00)

			// Image Descriptor with 256-color Local Color Table
			out.write(0x2C)
			writeInt16LE(out, 0)
			writeInt16LE(out, 0)
			writeInt16LE(out, w)
			writeInt16LE(out, h)
			out.write(0x87)

			// Local Color Table
			out.write(palette)

			// Image Data (LZW minimum code size = 8)
			out.write(0x08)
			encodeLzw(indexed)
			out.write(0x00) // Block terminator
		}

		fun finish() {
			out.write(0x3B) // GIF Trailer
			out.flush()
		}

		private class ColorBox(val keys: IntArray, val start: Int, val end: Int) {
			var rMin = 31
			var rMax = 0
			var gMin = 31
			var gMax = 0
			var bMin = 31
			var bMax = 0

			init {
				for (i in start until end) {
					val k = keys[i]
					val r = (k ushr 10) and 0x1F
					val g = (k ushr 5) and 0x1F
					val b = k and 0x1F
					if (r < rMin) rMin = r
					if (r > rMax) rMax = r
					if (g < gMin) gMin = g
					if (g > gMax) gMax = g
					if (b < bMin) bMin = b
					if (b > bMax) bMax = b
				}
			}

			val count: Int get() = end - start
			val maxRange: Int get() = maxOf(rMax - rMin, gMax - gMin, bMax - bMin)
		}

		private fun quantizeFrame(pixels: IntArray) {
			histCounts.fill(0)
			var uniqueCount = 0
			for (argb in pixels) {
				if (((argb ushr 24) and 0xFF) < 128) continue
				val r = (argb ushr 16) and 0xFF
				val g = (argb ushr 8) and 0xFF
				val b = argb and 0xFF
				val key = ((r and 0xF8) shl 7) or ((g and 0xF8) shl 2) or (b ushr 3)
				if (histCounts[key] == 0) uniqueCount++
				histCounts[key]++
			}

			palette.fill(0)
			if (uniqueCount == 0) return

			val uniqueKeys = IntArray(uniqueCount)
			var idx = 0
			for (k in 0 until 32768) {
				if (histCounts[k] > 0) {
					uniqueKeys[idx++] = k
				}
			}

			val boxes = mutableListOf(ColorBox(uniqueKeys, 0, uniqueCount))
			while (boxes.size < 255) {
				var bestIdx = -1
				var bestScore = -1
				for (i in boxes.indices) {
					val b = boxes[i]
					if (b.count > 1) {
						val score = b.maxRange
						if (score > bestScore) {
							bestScore = score
							bestIdx = i
						}
					}
				}
				if (bestIdx < 0 || bestScore <= 0) break

				val box = boxes.removeAt(bestIdx)
				val rRange = box.rMax - box.rMin
				val gRange = box.gMax - box.gMin
				val bRange = box.bMax - box.bMin

				val slice = box.keys.copyOfRange(box.start, box.end)
				when {
					rRange >= gRange && rRange >= bRange -> slice.sortBy { (it ushr 10) and 0x1F }
					gRange >= bRange -> slice.sortBy { (it ushr 5) and 0x1F }
					else -> slice.sortBy { it and 0x1F }
				}
				System.arraycopy(slice, 0, box.keys, box.start, slice.size)

				var totalWeight = 0L
				for (i in box.start until box.end) {
					totalWeight += histCounts[box.keys[i]]
				}
				val half = totalWeight / 2L
				var running = 0L
				var mid = box.start + 1
				for (i in box.start until (box.end - 1)) {
					running += histCounts[box.keys[i]]
					mid = i + 1
					if (running >= half) break
				}

				boxes.add(ColorBox(box.keys, box.start, mid))
				boxes.add(ColorBox(box.keys, mid, box.end))
			}

			for ((paletteIdx, box) in boxes.withIndex()) {
				var rSum = 0L
				var gSum = 0L
				var bSum = 0L
				var weightSum = 0L
				for (i in box.start until box.end) {
					val k = box.keys[i]
					val w = histCounts[k].toLong()
					val r5 = (k ushr 10) and 0x1F
					val g5 = (k ushr 5) and 0x1F
					val b5 = k and 0x1F
					rSum += ((r5 shl 3) or (r5 ushr 2)) * w
					gSum += ((g5 shl 3) or (g5 ushr 2)) * w
					bSum += ((b5 shl 3) or (b5 ushr 2)) * w
					weightSum += w
					colorMap[k] = paletteIdx
				}
				val base = paletteIdx * 3
				if (weightSum > 0L) {
					palette[base] = (rSum / weightSum).toInt().coerceIn(0, 255).toByte()
					palette[base + 1] = (gSum / weightSum).toInt().coerceIn(0, 255).toByte()
					palette[base + 2] = (bSum / weightSum).toInt().coerceIn(0, 255).toByte()
				}
			}
		}

		private fun clearLzwTable() {
			hashGeneration++
			if (hashGeneration == Int.MAX_VALUE) {
				hashStamps.fill(0)
				hashGeneration = 1
			}
		}

		private fun emitBits(code: Int, codeSize: Int) {
			bitBuffer = bitBuffer or (code shl bitCount)
			bitCount += codeSize
			while (bitCount >= 8) {
				subBlock[subBlockPos++] = (bitBuffer and 0xFF).toByte()
				bitBuffer = bitBuffer ushr 8
				bitCount -= 8
				if (subBlockPos == 255) {
					out.write(255)
					out.write(subBlock, 0, 255)
					subBlockPos = 0
				}
			}
		}

		private fun flushBits() {
			if (bitCount > 0) {
				subBlock[subBlockPos++] = (bitBuffer and 0xFF).toByte()
				bitBuffer = 0
				bitCount = 0
			}
			if (subBlockPos > 0) {
				out.write(subBlockPos)
				out.write(subBlock, 0, subBlockPos)
				subBlockPos = 0
			}
		}

		private fun encodeLzw(indexed: ByteArray) {
			val clearCode = 256
			val eoiCode = 257
			var nextCode = 258
			var codeSize = 9

			subBlockPos = 0
			bitBuffer = 0
			bitCount = 0
			clearLzwTable()
			emitBits(clearCode, codeSize)

			if (indexed.isEmpty()) {
				emitBits(eoiCode, codeSize)
				flushBits()
				return
			}

			var prefix = indexed[0].toInt() and 0xFF

			for (i in 1 until indexed.size) {
				val k = indexed[i].toInt() and 0xFF
				val combined = (prefix shl 8) or k
				var slot = ((combined * 2654435761L).toInt() and 0x7FFFFFFF) % hashSize
				var found = -1

				while (hashStamps[slot] == hashGeneration) {
					if (hashKeys[slot] == combined) {
						found = hashValues[slot]
						break
					}
					slot++
					if (slot == hashSize) slot = 0
				}

				if (found >= 0) {
					prefix = found
				} else {
					emitBits(prefix, codeSize)
					if (nextCode < 4096) {
						if (nextCode == (1 shl codeSize) && codeSize < 12) {
							codeSize++
						}
						hashStamps[slot] = hashGeneration
						hashKeys[slot] = combined
						hashValues[slot] = nextCode++
					} else {
						emitBits(clearCode, codeSize)
						clearLzwTable()
						nextCode = 258
						codeSize = 9
					}
					prefix = k
				}
			}

			emitBits(prefix, codeSize)
			if (nextCode == (1 shl codeSize) && codeSize < 12) {
				codeSize++
			}
			emitBits(eoiCode, codeSize)
			flushBits()
		}
	}
}
