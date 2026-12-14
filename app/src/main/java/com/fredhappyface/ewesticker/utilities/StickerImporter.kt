private suspend fun importSticker(item: WalkedFile) {
		val sticker = item.doc
		val fileName = sticker.name ?: return
		if (Utils.isIgnoredFile(fileName)) {
			return
		}

		val targetFolder = item.relativeFolder.ifBlank {
			Utils.defaultCategoryForMime(sticker.type, fileName)
		}

		if (!Utils.isSupportedFile(fileName, sticker.type)) {
			XLog.w("'$targetFolder/$fileName' is not a supported format (${sticker.type})")
			toaster.setMessage(
				context.getString(
					R.string.imported_033,
					sticker.type ?: "unknown",
					targetFolder,
					fileName,
				),
			)
			return
		}

		val count = packSizes.computeIfAbsent(targetFolder) { AtomicInteger(0) }.incrementAndGet()
		if (count > MAX_PACK_SIZE) {
			XLog.w("Found more than $MAX_PACK_SIZE items in '$targetFolder'")
			toaster.setMessage(context.getString(R.string.imported_032, MAX_PACK_SIZE, targetFolder))
			return
		}
