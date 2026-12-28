package com.github.dayflower.epup

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Properties
import java.util.UUID

internal fun PreparedImage.bitmap(): Bitmap = Bitmap.createBitmap(rgbPixels(), profile.width, profile.height, Bitmap.Config.ARGB_8888)

internal data class GalleryEntry(
    val directory: File,
    val savedAt: Long,
) {
    val png get() = File(directory, "image.png")
}

internal class Gallery(
    private val root: File,
) {
    fun list(profile: Profile): List<GalleryEntry> =
        directory(profile)
            .listFiles()
            .orEmpty()
            .filter {
                it.isDirectory &&
                    !it.name.startsWith(".") &&
                    File(it, "image.png").isFile &&
                    File(it, "image.properties").isFile
            }.map { GalleryEntry(it, it.lastModified()) }
            .sortedByDescending { it.savedAt }

    fun save(
        image: OverscanImage,
        reduction: Reduction,
        options: ReductionOptions,
        adjustments: ImageAdjustments,
        original: IntArray,
    ): GalleryEntry = saveEntry(UUID.randomUUID().toString(), directory(image.profile), image, reduction, options, adjustments, original)

    fun update(
        entry: GalleryEntry,
        image: OverscanImage,
        reduction: Reduction,
        options: ReductionOptions,
        adjustments: ImageAdjustments,
        original: IntArray,
    ): GalleryEntry {
        val parent = requireNotNull(entry.directory.parentFile)
        val backup = File(parent, ".backup-${UUID.randomUUID()}")
        check(entry.directory.renameTo(backup)) { "Could not stage the existing gallery entry." }
        return try {
            val updated = saveEntry(entry.directory.name, parent, image, reduction, options, adjustments, original)
            backup.deleteRecursively()
            updated
        } catch (e: Throwable) {
            if (!entry.directory.exists()) backup.renameTo(entry.directory)
            throw e
        }
    }

    private fun saveEntry(
        id: String,
        parent: File,
        image: OverscanImage,
        reduction: Reduction,
        options: ReductionOptions,
        adjustments: ImageAdjustments,
        original: IntArray,
    ): GalleryEntry {
        val profile = image.profile
        require(original.size == profile.pixelCount)
        val staging = File(parent, ".$id")
        val target = File(parent, id)
        check(staging.mkdirs()) { "Could not create the gallery entry." }
        try {
            fun writePng(
                name: String,
                bitmap: Bitmap,
            ) {
                File(staging, name).outputStream().use { output ->
                    try {
                        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) { "Could not save the PNG." }
                    } finally {
                        bitmap.recycle()
                    }
                    output.fd.sync()
                }
            }
            writePng("image.png", image.frame().bitmap())
            val writeBitmap = Bitmap.createBitmap(image.rgbPixels(), image.width, image.height, Bitmap.Config.ARGB_8888)
            writePng("write-${reduction.name}.png", writeBitmap)
            writePng("original.png", Bitmap.createBitmap(original, profile.width, profile.height, Bitmap.Config.ARGB_8888))
            val properties = metadata(profile, image.pixels.toSet(), reduction, options, adjustments)
            File(staging, "image.properties").outputStream().use {
                properties.store(it, null)
                it.fd.sync()
            }
            check(staging.renameTo(target)) { "Could not publish the gallery entry." }
            return GalleryEntry(target, target.lastModified())
        } finally {
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    // Seed the built-in picture through the same structure as an edited save:
    // Original and every reduction variant are the supplied sample itself.
    fun installStarterSample(
        profile: Profile,
        openPng: () -> InputStream,
    ) {
        synchronized(sampleLock) {
            val parent = directory(profile)
            val target = File(parent, SAMPLE_ID)
            if (deletedDirectory(target).exists()) return
            // The built-in entry is generated data, not user content. Rebuild it so an
            // older incomplete seed cannot leave the default picture on a fallback path.
            if (target.exists()) target.deleteRecursively()
            val bitmap = requireNotNull(openPng().use { BitmapFactory.decodeStream(it) }) { "Could not decode the starter sample." }
            try {
                require(bitmap.width == profile.width && bitmap.height == profile.height)
                val pixels = IntArray(profile.pixelCount)
                bitmap.getPixels(pixels, 0, profile.width, 0, 0, profile.width, profile.height)
                val colors = profile.fallback.keys.associateBy { profile.argb(it) }
                val image = PreparedImage.fromRgb(profile, pixels, colors)
                val sample = OverscanImage.fromPrepared(image)
                saveEntry(
                    SAMPLE_ID,
                    parent,
                    sample,
                    Reduction.NEAREST,
                    ReductionOptions(),
                    ImageAdjustments(),
                    image.rgbPixels(),
                )
            } finally {
                bitmap.recycle()
            }
        }
    }

    fun installSample(
        profile: Profile,
        openPng: () -> InputStream,
    ) {
        synchronized(sampleLock) {
            val parent = directory(profile)
            val target = File(parent, SAMPLE_ID)
            if (target.exists() || deletedDirectory(target).exists()) return

            publish(parent, SAMPLE_ID, metadata(profile, profile.fallback.keys)) { output ->
                openPng().use { it.copyTo(output) }
            }
        }
    }

    private fun publish(
        parent: File,
        id: String,
        properties: Properties,
        writePng: (FileOutputStream) -> Unit,
    ): GalleryEntry {
        val staging = File(parent, ".${UUID.randomUUID()}")
        val target = File(parent, id)
        check(staging.mkdirs()) { "Could not create the gallery entry." }
        try {
            File(staging, "image.png").outputStream().use {
                writePng(it)
                it.fd.sync()
            }
            File(staging, "image.properties").outputStream().use {
                properties.store(it, null)
                it.fd.sync()
            }
            check(staging.renameTo(target)) { "Could not publish the gallery entry." }
            return GalleryEntry(target, target.lastModified())
        } finally {
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    private fun directory(profile: Profile) = File(root, profile.name)

    private fun deletedDirectory(entry: File) = File(entry.parentFile, ".deleted-${entry.name}")

    fun delete(entry: GalleryEntry): Boolean {
        val deleted = deletedDirectory(entry.directory)
        if (!entry.directory.renameTo(deleted)) return !entry.directory.exists()
        if (entry.directory.name == SAMPLE_ID) {
            // Keep the renamed directory so that startup remembers the user's deletion.
            deleted.listFiles().orEmpty().forEach { it.deleteRecursively() }
        } else {
            deleted.deleteRecursively()
        }
        return true
    }

    private fun properties(entry: GalleryEntry) =
        Properties().apply {
            File(entry.directory, "image.properties").inputStream().use(::load)
        }

    fun reductions(entry: GalleryEntry): List<Reduction> {
        val names =
            properties(entry)
                .getProperty("variants")
                .orEmpty()
                .split(',')
                .toSet()
        return Reduction.entries.filter { it.name in names }
    }

    fun defaultReduction(entry: GalleryEntry): Reduction? =
        properties(entry)
            .getProperty("defaultReduction")
            ?.let { name -> Reduction.entries.find { it.name == name } }

    fun loadOriginal(
        entry: GalleryEntry,
        profile: Profile,
    ): Bitmap? {
        val file = File(entry.directory, "original.png")
        if (!file.isFile) return null
        val bitmap = requireNotNull(BitmapFactory.decodeFile(file.path))
        require(bitmap.width == profile.width && bitmap.height == profile.height)
        return bitmap
    }

    fun loadOverscan(
        entry: GalleryEntry,
        profile: Profile,
        reduction: Reduction?,
    ): OverscanImage? {
        val properties = properties(entry)
        val colors = storedColors(properties, profile)
        val default = properties.getProperty("defaultReduction")?.let { name -> Reduction.entries.find { it.name == name } }
        val actual = reduction ?: default ?: Reduction.NEAREST
        val file = File(entry.directory, "write-${actual.name}.png")
        if (!file.isFile) return null
        val bitmap = requireNotNull(BitmapFactory.decodeFile(file.path))
        val bleed = ImageOffset.MAX_OFFSET
        val width = profile.width + bleed * 2
        val height = profile.height + bleed * 2
        try {
            require(bitmap.width == width && bitmap.height == height)
            val argb = IntArray(width * height)
            bitmap.getPixels(argb, 0, width, 0, 0, width, height)
            return OverscanImage(profile, argb.map { requireNotNull(colors[it]) { "The write image contains an unmapped colour." } })
        } finally {
            bitmap.recycle()
        }
    }

    fun load(
        entry: GalleryEntry,
        profile: Profile,
        reduction: Reduction? = null,
    ): PreparedImage {
        val properties = properties(entry)
        val colors = storedColors(properties, profile)
        val default = properties.getProperty("defaultReduction")?.let { name -> Reduction.entries.find { it.name == name } }
        val actual = reduction ?: default
        require(actual == null || actual.name in properties.getProperty("variants").orEmpty().split(','))
        val file =
            if (actual == null || actual == default) {
                entry.png
            } else {
                File(entry.directory, "image-${actual.name}.png")
            }
        require(file.isFile) { "The saved reduction variant is missing." }
        val bitmap = requireNotNull(BitmapFactory.decodeFile(file.path))
        try {
            require(bitmap.width == profile.width && bitmap.height == profile.height)
            val pixels = IntArray(profile.pixelCount)
            bitmap.getPixels(pixels, 0, profile.width, 0, 0, profile.width, profile.height)
            return PreparedImage.fromRgb(profile, pixels, colors)
        } finally {
            bitmap.recycle()
        }
    }

    fun reductionOptions(entry: GalleryEntry): ReductionOptions {
        val properties = properties(entry)
        val bayer = BayerSize.entries.find { it.name == properties.getProperty("options.bayerSize") } ?: BayerSize.FOUR
        val scan = ScanDirection.entries.find { it.name == properties.getProperty("options.scanDirection") } ?: ScanDirection.LEFT_TO_RIGHT
        val strength = properties.getProperty("options.diffusionStrength")?.toIntOrNull()?.coerceIn(0, 100) ?: 100
        return ReductionOptions(bayer, scan, strength)
    }

    fun adjustments(entry: GalleryEntry): ImageAdjustments {
        val properties = properties(entry)

        fun value(name: String) = properties.getProperty(name)?.toIntOrNull()?.coerceIn(-100, 100) ?: 0
        return ImageAdjustments(value("adjustments.levels"), value("adjustments.brightness"), value("adjustments.saturation"))
    }

    companion object {
        private const val SAMPLE_ID = "starter-sample"
        private val sampleLock = Any()

        fun metadata(image: PreparedImage) = metadata(image.profile, image.colors)

        private fun metadata(
            profile: Profile,
            colors: Set<Ink>,
            reduction: Reduction? = null,
            options: ReductionOptions = ReductionOptions(),
            adjustments: ImageAdjustments = ImageAdjustments(),
        ) = Properties().apply {
            setProperty("version", "1")
            setProperty("profile", profile.name)
            colors.forEach { setProperty("rgb.%06x".format(profile.argb(it) and 0xffffff), it.name) }
            if (reduction != null) {
                setProperty("defaultReduction", reduction.name)
                setProperty("variants", reduction.name)
                setProperty("options.bayerSize", options.bayerSize.name)
                setProperty("options.scanDirection", options.scanDirection.name)
                setProperty("options.diffusionStrength", options.diffusionStrength.toString())
                setProperty("adjustments.levels", adjustments.levels.toString())
                setProperty("adjustments.brightness", adjustments.brightness.toString())
                setProperty("adjustments.saturation", adjustments.saturation.toString())
            }
        }

        fun storedColors(
            properties: Properties,
            profile: Profile,
        ): Map<Int, Ink> {
            require(properties.getProperty("version") == "1")
            require(properties.getProperty("profile") == profile.name)
            return properties.stringPropertyNames().filter { it.startsWith("rgb.") }.associate { key ->
                val rgb = key.removePrefix("rgb.").toInt(16)
                require(rgb in 0..0xffffff)
                val ink = Ink.valueOf(properties.getProperty(key))
                require(ink in profile.fallback)
                (rgb or 0xff000000.toInt()) to ink
            }
        }
    }
}
