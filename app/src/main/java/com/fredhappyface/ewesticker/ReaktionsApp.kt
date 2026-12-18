package com.fredhappyface.ewesticker

import android.app.Application
import android.os.Build.VERSION.SDK_INT
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.decode.SvgDecoder
import coil.decode.VideoFrameDecoder
import coil.memory.MemoryCache
import com.elvishew.xlog.LogConfiguration
import com.elvishew.xlog.LogLevel
import com.elvishew.xlog.XLog
import com.elvishew.xlog.printer.AndroidPrinter
import com.elvishew.xlog.printer.file.FilePrinter
import com.elvishew.xlog.printer.file.naming.DateFileNameGenerator
import com.fredhappyface.ewesticker.utilities.SettingsStore
import com.fredhappyface.ewesticker.utilities.ThemeMode
import java.io.File

/**
 * Process-wide setup. Runs before any activity or the keyboard service, so logging and image
 * decoding are always initialised (including when the process starts from a share intent).
 */
class ReaktionsApp : Application(), ImageLoaderFactory {

	override fun onCreate() {
		super.onCreate()
		// First, before any activity exists: the saved theme comes from the SharedPreferences mirror,
		// so the very first frame is already drawn in the right mode.
		ThemeMode.saved(this).apply()
		val config = LogConfiguration.Builder().logLevel(LogLevel.ALL).tag("Reaktions").build()
		val filePrinter = FilePrinter.Builder(File(filesDir, "logs").path)
			.fileNameGenerator(DateFileNameGenerator())
			.build()
		XLog.init(config, AndroidPrinter(true), filePrinter)

		SettingsStore.init(this)
		cleanLeftovers()
	}

	// The keyboard shares RAM with whatever app is on screen, so keep the bitmap cache modest.
	/** Removes temporary files that older versions left in the cache folder. */
	private fun cleanLeftovers() {
		Thread {
			cacheDir.listFiles { f -> f.name.startsWith("trim_") }?.forEach { it.delete() }
		}.apply { isDaemon = true }.start()
	}

	override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
		.memoryCache { MemoryCache.Builder(this).maxSizePercent(0.10).build() }
		.crossfade(false)
		.components {
			if (SDK_INT >= 28) add(ImageDecoderDecoder.Factory()) else add(GifDecoder.Factory())
			add(VideoFrameDecoder.Factory())
			add(SvgDecoder.Factory())
		}
		.build()
}
