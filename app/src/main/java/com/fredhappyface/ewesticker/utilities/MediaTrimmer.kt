package com.fredhappyface.ewesticker.utilities

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.os.Build
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

object MediaTrimmer {

	private val mp4Extensions = setOf("mp4", "m4v", "3gp", "3gpp", "mov", "m4a", "aac")
	private val webmExtensions = setOf("webm", "weba")
	private val oggExtensions = setOf("ogg", "oga", "opus")

	fun canTrim(file: File): Boolean {
		val ext = file.extension.lowercase()
		return ext in mp4Extensions ||
			ext in webmExtensions ||
			ext == "mp3" ||
			ext == "wav" ||
			(ext in oggExtensions && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
	}

	fun trim(inputFile: File, outputFile: File, startMs: Long, endMs: Long): Result<File> {
		if (!inputFile.exists() || !inputFile.isFile) {
			return Result.failure(IOException("Source file not found"))
		}
		if (startMs < 0L || endMs <= startMs) {
			return Result.failure(IllegalArgumentException("Invalid trim range"))
		}

		val ext = inputFile.extension.lowercase()
		return try {
			when {
				ext == "mp3" -> trimMp3(inputFile, outputFile, startMs * 1000L, endMs * 1000L)
				ext == "wav" -> trimWav(inputFile, outputFile, startMs, endMs)
				ext in mp4Extensions -> trimWithMuxer(
					inputFile,
					outputFile,
					startMs * 1000L,
					endMs * 1000L,
					MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
				)
				ext in webmExtensions -> trimWithMuxer(
					inputFile,
					outputFile,
					startMs * 1000L,
					endMs * 1000L,
					MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM,
				)
				ext in oggExtensions -> {
					if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
						trimWithMuxer(
							inputFile,
							outputFile,
							startMs * 1000L,
							endMs * 1000L,
							MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG,
						)
					} else {
						return Result.failure(
							UnsupportedOperationException("OGG/Opus trimming requires Android 10 or newer"),
						)
					}
				}
				else -> {
					return Result.failure(
						UnsupportedOperationException(
							"Trimming supports MP4, WebM, 3GP, MOV, MP3, M4A, AAC, WAV, and OGG/Opus",
						),
					)
				}
			}
			verifyOutput(outputFile, ext)
			Result.success(outputFile)
		} catch (e: Exception) {
			outputFile.delete()
			Result.failure(e)
		}
	}

	/** A trim only counts as saved if the result exists and can actually be opened. */
	private fun verifyOutput(file: File, ext: String) {
		if (!file.exists() || file.length() == 0L) {
			throw IOException("Trimmed file is empty")
		}
		if (ext == "mp3" || ext == "wav") return
		val retriever = MediaMetadataRetriever()
		try {
			retriever.setDataSource(file.absolutePath)
			val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
			if (duration == null || duration <= 0L) {
				throw IOException("Trimmed file is not playable")
			}
		} catch (e: RuntimeException) {
			throw IOException("Trimmed file is not playable", e)
		} finally {
			try {
				retriever.release()
			} catch (_: Exception) {
			}
		}
	}

	private fun readRotationDegrees(file: File): Int {
		val retriever = MediaMetadataRetriever()
		return try {
			retriever.setDataSource(file.absolutePath)
			val value = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
				?.toIntOrNull()
				?: 0
			if (value in listOf(0, 90, 180, 270)) value else 0
		} catch (_: Exception) {
			0
		} finally {
			try {
				retriever.release()
			} catch (_: Exception) {
			}
		}
	}

	private fun trimWithMuxer(
		inputFile: File,
		outputFile: File,
		startUs: Long,
		endUs: Long,
		outputFormat: Int,
	) {
		val extractor = MediaExtractor()
		var muxer: MediaMuxer? = null
		var muxerStarted = false

		try {
			extractor.setDataSource(inputFile.absolutePath)
			val trackCount = extractor.trackCount
			if (trackCount <= 0) {
				throw IOException("No media tracks found")
			}

			muxer = MediaMuxer(outputFile.absolutePath, outputFormat)
			val trackMap = HashMap<Int, Int>()
			var videoSourceTrack = -1
			var maxBufferSize = 2 * 1024 * 1024

			for (i in 0 until trackCount) {
				val format = extractor.getTrackFormat(i)
				val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
				if (!mime.startsWith("video/") && !mime.startsWith("audio/")) continue

				try {
					val muxerTrack = muxer.addTrack(format)
					trackMap[i] = muxerTrack
					if (mime.startsWith("video/") && videoSourceTrack < 0) {
						videoSourceTrack = i
					}
					if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
						val trackMax = format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
						if (trackMax > maxBufferSize) {
							maxBufferSize = trackMax
						}
					}
				} catch (_: IllegalArgumentException) {
					// Skip unsupported track codecs
				}
			}

			if (trackMap.isEmpty()) {
				throw IOException("No compatible audio or video tracks found for trimming")
			}

			if (videoSourceTrack >= 0) {
				val rotation = readRotationDegrees(inputFile)
				if (rotation != 0) {
					muxer.setOrientationHint(rotation)
				}
			}

			// Find actual keyframe start for video so playback starts cleanly without black frames
			var baseUs = startUs
			if (videoSourceTrack >= 0) {
				extractor.selectTrack(videoSourceTrack)
				extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
				val syncedUs = extractor.sampleTime
				if (syncedUs >= 0L) {
					baseUs = minOf(syncedUs, startUs)
				}
				extractor.unselectTrack(videoSourceTrack)
			}

			for (srcIdx in trackMap.keys) {
				extractor.selectTrack(srcIdx)
			}
			extractor.seekTo(baseUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

			muxer.start()
			muxerStarted = true

			val buffer = ByteBuffer.allocate(maxBufferSize)
			val bufferInfo = MediaCodec.BufferInfo()
			val lastPtsByTrack = HashMap<Int, Long>()
			val keepOriginalOrder = outputFormat == MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
			val finishedTracks = HashSet<Int>()
			var wroteAnySample = false

			while (true) {
				val srcTrack = extractor.sampleTrackIndex
				if (srcTrack < 0) break

				val sampleTime = extractor.sampleTime
				if (sampleTime < 0L) break

				val dstTrack = trackMap[srcTrack]
				if (dstTrack == null) {
					extractor.advance()
					continue
				}

				if (sampleTime > endUs) {
					finishedTracks.add(srcTrack)
					if (finishedTracks.size >= trackMap.size || sampleTime > endUs + 5_000_000L) {
						break
					}
					extractor.advance()
					continue
				}

				if (sampleTime < baseUs) {
					extractor.advance()
					continue
				}

				val sampleSize = extractor.readSampleData(buffer, 0)
				if (sampleSize < 0) break

				var pts = (sampleTime - baseUs).coerceAtLeast(0L)
				// MP4 streams with B-frames deliver samples in decode order, so their presentation
				// times are legitimately non-monotonic. Rewriting them corrupts the clip. Only the
				// WebM/Ogg muxers need strictly increasing times.
				if (!keepOriginalOrder) {
					val prevPts = lastPtsByTrack[dstTrack]
					if (prevPts != null && pts <= prevPts) {
						pts = prevPts + 1L
					}
					lastPtsByTrack[dstTrack] = pts
				}

				var flags = 0
				if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
					flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
				}

				bufferInfo.offset = 0
				bufferInfo.size = sampleSize
				bufferInfo.presentationTimeUs = pts
				bufferInfo.flags = flags

				muxer.writeSampleData(dstTrack, buffer, bufferInfo)
				wroteAnySample = true
				extractor.advance()
			}

			if (!wroteAnySample) {
				throw IOException("No media frames found in the selected range")
			}

			// The MP4 index is only written here. If this fails the file is unusable, so the
			// error must reach the caller instead of being reported as a successful save.
			muxerStarted = false
			muxer.stop()
		} finally {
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
			try {
				extractor.release()
			} catch (_: Exception) {
			}
		}
	}

	private fun trimMp3(inputFile: File, outputFile: File, startUs: Long, endUs: Long) {
		val extractor = MediaExtractor()
		try {
			extractor.setDataSource(inputFile.absolutePath)
			var audioTrack = -1
			for (i in 0 until extractor.trackCount) {
				val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
				if (mime.startsWith("audio/")) {
					audioTrack = i
					break
				}
			}
			if (audioTrack < 0) {
				throw IOException("No audio track found in MP3")
			}

			extractor.selectTrack(audioTrack)
			extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

			val buffer = ByteBuffer.allocate(256 * 1024)
			val bytes = ByteArray(256 * 1024)
			var wroteBytes = 0L

			FileOutputStream(outputFile).buffered().use { out ->
				while (true) {
					val sampleTime = extractor.sampleTime
					if (sampleTime < 0L || sampleTime > endUs) break

					buffer.clear()
					val sampleSize = extractor.readSampleData(buffer, 0)
					if (sampleSize < 0) break

					if (sampleTime >= startUs) {
						val writeArray = if (sampleSize <= bytes.size) bytes else ByteArray(sampleSize)
						buffer.position(0)
						buffer.get(writeArray, 0, sampleSize)
						out.write(writeArray, 0, sampleSize)
						wroteBytes += sampleSize
					}
					extractor.advance()
				}
			}

			if (wroteBytes <= 0L) {
				throw IOException("No MP3 audio frames found in the selected range")
			}
		} finally {
			try {
				extractor.release()
			} catch (_: Exception) {
			}
		}
	}

	private fun trimWav(inputFile: File, outputFile: File, startMs: Long, endMs: Long) {
		val allBytes = inputFile.length()
		if (allBytes < 44L) {
			throw IOException("Invalid WAV file")
		}

		FileInputStream(inputFile).use { fis ->
			val channel = fis.channel
			val riffHeader = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
			if (channel.read(riffHeader) != 12) throw IOException("Invalid WAV header")
			riffHeader.flip()
			val riff = ByteArray(4).also { riffHeader.get(it) }.toString(Charsets.US_ASCII)
			riffHeader.int // file size
			val wave = ByteArray(4).also { riffHeader.get(it) }.toString(Charsets.US_ASCII)
			if (riff != "RIFF" || wave != "WAVE") {
				throw IOException("Unsupported WAV container")
			}

			var audioFormat = 0
			var numChannels = 0
			var sampleRate = 0
			var byteRate = 0
			var blockAlign = 0
			var bitsPerSample = 0
			var dataOffset = -1L
			var dataSize = 0L

			val chunkHeader = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
			var pos = 12L
			while (pos + 8 <= allBytes) {
				channel.position(pos)
				chunkHeader.clear()
				if (channel.read(chunkHeader) != 8) break
				chunkHeader.flip()
				val chunkId = ByteArray(4).also { chunkHeader.get(it) }.toString(Charsets.US_ASCII)
				val chunkSize = chunkHeader.int.toLong() and 0xFFFFFFFFL
				val payloadPos = pos + 8L

				if (chunkId == "fmt " && chunkSize >= 16L) {
					val fmtBuf = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
					channel.position(payloadPos)
					if (channel.read(fmtBuf) == 16) {
						fmtBuf.flip()
						audioFormat = fmtBuf.short.toInt() and 0xFFFF
						numChannels = fmtBuf.short.toInt() and 0xFFFF
						sampleRate = fmtBuf.int
						byteRate = fmtBuf.int
						blockAlign = fmtBuf.short.toInt() and 0xFFFF
						bitsPerSample = fmtBuf.short.toInt() and 0xFFFF
					}
				} else if (chunkId == "data") {
					dataOffset = payloadPos
					dataSize = minOf(chunkSize, allBytes - payloadPos)
					break
				}

				pos = payloadPos + chunkSize + (chunkSize and 1L)
			}

			if ((audioFormat != 1 && audioFormat != 3) || byteRate <= 0 || blockAlign <= 0 || dataOffset < 0L) {
				throw IOException("Unsupported WAV encoding")
			}

			val rawStart = ((startMs * byteRate.toLong()) / 1000L).coerceIn(0L, dataSize)
			val rawEnd = ((endMs * byteRate.toLong()) / 1000L).coerceIn(rawStart, dataSize)
			val alignedStart = (rawStart / blockAlign) * blockAlign
			val alignedEnd = (rawEnd / blockAlign) * blockAlign
			val sliceLen = (alignedEnd - alignedStart).coerceAtLeast(0L)
			if (sliceLen <= 0L) {
				throw IOException("Selected WAV range is empty")
			}

			val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
				put("RIFF".toByteArray(Charsets.US_ASCII))
				putInt((36L + sliceLen).toInt())
				put("WAVE".toByteArray(Charsets.US_ASCII))
				put("fmt ".toByteArray(Charsets.US_ASCII))
				putInt(16)
				putShort(audioFormat.toShort())
				putShort(numChannels.toShort())
				putInt(sampleRate)
				putInt(byteRate)
				putShort(blockAlign.toShort())
				putShort(bitsPerSample.toShort())
				put("data".toByteArray(Charsets.US_ASCII))
				putInt(sliceLen.toInt())
			}

			FileOutputStream(outputFile).buffered().use { out ->
				out.write(header.array())
				channel.position(dataOffset + alignedStart)
				val copyBuf = ByteBuffer.allocate(64 * 1024)
				val copyArr = ByteArray(64 * 1024)
				var remaining = sliceLen
				while (remaining > 0L) {
					copyBuf.clear()
					if (remaining < copyBuf.capacity()) {
						copyBuf.limit(remaining.toInt())
					}
					val read = channel.read(copyBuf)
					if (read <= 0) break
					copyBuf.flip()
					copyBuf.get(copyArr, 0, read)
					out.write(copyArr, 0, read)
					remaining -= read.toLong()
				}
			}
		}
	}
}
