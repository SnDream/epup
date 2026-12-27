package com.github.dayflower.epup

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal enum class Resize(
    val label: String,
) {
    CROP("Crop"),
    FIT("Fit"),
    STRETCH("Stretch"),
    ADJUST("Adjust"),
}

// Coordinates describe the visible rectangle in source-image pixels. The rectangle keeps
// the target display's aspect ratio, so moving or zooming never distorts the photo.
@ConsistentCopyVisibility
internal data class CropRegion private constructor(
    val left: Double,
    val top: Double,
    // Geometric-mean extent, used as the single zoom dimension for every aspect ratio.
    val side: Double,
    val aspect: Double,
) {
    val width get() = side * sqrt(aspect)

    val height get() = side / sqrt(aspect)

    fun move(
        dx: Double,
        dy: Double,
        width: Int,
        height: Int,
    ) = bounded(left + dx, top + dy, side, aspect, width, height)

    fun mirroredHorizontally(sourceWidth: Int): CropRegion = copy(left = sourceWidth - left - width)

    fun zoom(
        factor: Double,
        focusX: Double,
        focusY: Double,
        width: Int,
        height: Int,
    ): CropRegion {
        val newSide = (side / factor).coerceIn(minSide(width, height), maxSide(width, height))
        val newWidth = newSide * sqrt(aspect)
        val newHeight = newSide / sqrt(aspect)
        return bounded(
            left + (this.width - newWidth) * focusX,
            top + (this.height - newHeight) * focusY,
            newSide,
            aspect,
            width,
            height,
        )
    }

    companion object {
        fun minSide(
            width: Int,
            height: Int,
        ) = max(1.0, min(width, height) / 8.0)

        fun maxSide(
            width: Int,
            height: Int,
        ) = max(width, height) * 4.0

        fun centered(
            width: Int,
            height: Int,
            aspect: Double = 1.0,
        ): CropRegion {
            require(width > 0 && height > 0 && aspect > 0.0 && aspect.isFinite())
            val fittedWidth = min(width.toDouble(), height * aspect)
            return fromBounds((width - fittedWidth) / 2, (height - fittedWidth / aspect) / 2, fittedWidth, aspect)
        }

        fun fit(
            width: Int,
            height: Int,
            aspect: Double = 1.0,
        ): CropRegion {
            require(width > 0 && height > 0 && aspect > 0.0 && aspect.isFinite())
            val fittedWidth = max(width.toDouble(), height * aspect)
            return fromBounds((width - fittedWidth) / 2, (height - fittedWidth / aspect) / 2, fittedWidth, aspect)
        }

        private fun fromBounds(
            left: Double,
            top: Double,
            width: Double,
            aspect: Double,
        ): CropRegion {
            val height = width / aspect
            return CropRegion(left, top, sqrt(width * height), aspect)
        }

        private fun bounded(
            left: Double,
            top: Double,
            side: Double,
            aspect: Double,
            width: Int,
            height: Int,
        ): CropRegion {
            val regionWidth = side * sqrt(aspect)
            val regionHeight = side / sqrt(aspect)
            return CropRegion(
                boundOffset(left, regionWidth, width),
                boundOffset(top, regionHeight, height),
                side,
                aspect,
            )
        }

        // Keep at least half of the visible extent on each axis when panning toward an edge.
        private fun boundOffset(
            offset: Double,
            extent: Double,
            axis: Int,
        ): Double {
            val overlap = min(extent, axis.toDouble()) / 2
            return offset.coerceIn(overlap - extent, axis - overlap)
        }
    }
}

internal enum class Reduction(
    val label: String,
) {
    NEAREST("Nearest color"),
    FLOYD_STEINBERG("Floyd–Steinberg"),
    BAYER("Bayer ordered"),
    JARVIS_JUDICE_NINKE("Jarvis–Judice–Ninke"),
    STUCKI("Stucki"),
    ATKINSON("Atkinson"),
}

internal enum class BayerSize(
    val side: Int,
) {
    TWO(2),
    FOUR(4),
    EIGHT(8),
    ;

    val label get() = "$side × $side"
    private val offsets =
        bayerRanks(side).let { ranks ->
            val maxRank = ranks.lastIndex
            FloatArray(ranks.size) { (2 * ranks[it] - maxRank) * 45f / maxRank }
        }

    fun offsetAt(
        x: Int,
        y: Int,
    ) = offsets[Math.floorMod(y, side) * side + Math.floorMod(x, side)]
}

internal enum class ScanDirection(
    val label: String,
) {
    LEFT_TO_RIGHT("Left to right"),
    RIGHT_TO_LEFT("Right to left"),
    SERPENTINE("Alternating (serpentine)"),
    ;

    fun step(row: Int) =
        when (this) {
            LEFT_TO_RIGHT -> 1
            RIGHT_TO_LEFT -> -1
            SERPENTINE -> if (row % 2 == 0) 1 else -1
        }
}

internal data class ReductionOptions(
    val bayerSize: BayerSize = BayerSize.FOUR,
    val scanDirection: ScanDirection = ScanDirection.LEFT_TO_RIGHT,
    val diffusionStrength: Int = 100,
) {
    init {
        require(diffusionStrength in 0..100)
    }
}

// Write-time centering offset. Positive values move the written picture right/down.
// It is stored separately from image data and never changes edits or gallery previews.
internal data class ImageOffset(
    val x: Int = 0,
    val y: Int = 0,
) {
    init {
        require(x in -MAX_OFFSET..MAX_OFFSET && y in -MAX_OFFSET..MAX_OFFSET)
    }

    companion object {
        const val MAX_OFFSET = 10
    }
}

// Converted pixels include a border of MAX_OFFSET pixels around the native frame.
// Writing selects a native-size window shifted by the saved calibration offset, so
// edge content remains available on the side exposed by the shift. Gallery previews
// and editing always use the unshifted native frame.
internal data class OverscanImage(
    val profile: Profile,
    val pixels: List<Ink>,
) {
    val bleed get() = ImageOffset.MAX_OFFSET

    val width get() = profile.width + bleed * 2

    val height get() = profile.height + bleed * 2

    init {
        require(pixels.size == width * height)
        require(pixels.all { it in profile.fallback })
    }

    fun frame(offset: ImageOffset = ImageOffset()): PreparedImage {
        val output = MutableList(profile.pixelCount) { Ink.WHITE }
        for (y in 0 until profile.height) {
            for (x in 0 until profile.width) {
                val sourceX = bleed + x - offset.x
                val sourceY = bleed + y - offset.y
                output[y * profile.width + x] = pixels[sourceY * width + sourceX]
            }
        }
        return PreparedImage(profile, output)
    }

    fun rgbPixels() = IntArray(pixels.size) { profile.argb(pixels[it]) }

    companion object {
        // Bleed is deliberately white. Do not extend or mirror edge colours: the white
        // margin is the reference used to judge centering on the physical panel.
        fun fromPrepared(image: PreparedImage): OverscanImage {
            val bleed = ImageOffset.MAX_OFFSET
            val width = image.profile.width + bleed * 2
            val height = image.profile.height + bleed * 2
            val pixels = MutableList(width * height) { Ink.WHITE }
            for (y in 0 until image.profile.height) {
                val sourceOffset = y * image.profile.width
                val destinationOffset = (y + bleed) * width + bleed
                for (x in 0 until image.profile.width) pixels[destinationOffset + x] = image.pixels[sourceOffset + x]
            }
            return OverscanImage(image.profile, pixels)
        }
    }
}

// Per-image colour controls applied to sampled RGB before mapping to panel inks.
// Only three parameters are supported: tonal levels (midtone gamma), brightness,
// and saturation. Zero is neutral for every parameter.
internal data class ImageAdjustments(
    val levels: Int = 0,
    val brightness: Int = 0,
    val saturation: Int = 0,
) {
    init {
        require(levels in -100..100)
        require(brightness in -100..100)
        require(saturation in -100..100)
    }

    val isNeutral get() = this == ImageAdjustments()

    fun apply(argb: Int): Int {
        if (isNeutral) return argb

        // Levels is a midtone gamma curve. Positive values lift midtones and
        // negative values deepen them; pure black and white remain fixed.
        val exponent = 2.0.pow(-levels / 100.0)
        val brightnessOffset = brightness * 255.0 / 100.0
        val saturationScale = (100.0 + saturation) / 100.0
        val source = IntArray(3) { channel -> (argb ushr (16 - channel * 8)) and 0xff }
        val worked =
            DoubleArray(3) { channel ->
                val normalized = source[channel] / 255.0
                val leveled = 255.0 * normalized.pow(exponent)
                (leveled + brightnessOffset).coerceIn(0.0, 255.0)
            }
        val luma = 0.2126 * worked[0] + 0.7152 * worked[1] + 0.0722 * worked[2]
        val output =
            IntArray(3) { channel ->
                (luma + (worked[channel] - luma) * saturationScale).roundToInt().coerceIn(0, 255)
            }
        return (0xff shl 24) or (output[0] shl 16) or (output[1] shl 8) or output[2]
    }
}

private fun bayerRanks(side: Int): IntArray {
    if (side == 1) return intArrayOf(0)
    val half = side / 2
    val smaller = bayerRanks(half)
    val quadrantOffsets = intArrayOf(0, 2, 3, 1)
    return IntArray(side * side) { index ->
        val x = index % side
        val y = index / side
        4 * smaller[(y % half) * half + x % half] + quadrantOffsets[(y / half) * 2 + x / half]
    }
}

internal class PreparedImage(
    val profile: Profile,
    val pixels: List<Ink>,
) {
    init {
        require(pixels.size == profile.pixelCount)
        require(pixels.all { it in profile.fallback })
    }

    val colors get() = pixels.toSet()

    fun rgbPixels() = IntArray(pixels.size) { profile.argb(pixels[it]) }

    companion object {
        fun fromRgb(
            profile: Profile,
            pixels: IntArray,
            colors: Map<Int, Ink>,
        ) = PreparedImage(
            profile,
            pixels.map {
                requireNotNull(colors[it]) { "The saved PNG contains an unmapped color." }
            },
        )
    }
}

internal object ImagePreparation {
    private data class DiffusionTap(
        val dx: Int,
        val dy: Int,
        val weight: Float,
    )

    private const val DIFFUSION_MARGIN = 16

    private val diffusionKernels =
        mapOf(
            Reduction.FLOYD_STEINBERG to
                diffusionKernel(
                    16,
                    intArrayOf(0, 0, 7),
                    intArrayOf(3, 5, 1),
                ),
            Reduction.JARVIS_JUDICE_NINKE to
                diffusionKernel(
                    48,
                    intArrayOf(0, 0, 0, 7, 5),
                    intArrayOf(3, 5, 7, 5, 3),
                    intArrayOf(1, 3, 5, 3, 1),
                ),
            Reduction.STUCKI to
                diffusionKernel(
                    42,
                    intArrayOf(0, 0, 0, 8, 4),
                    intArrayOf(2, 4, 8, 4, 2),
                    intArrayOf(1, 2, 4, 2, 1),
                ),
            Reduction.ATKINSON to
                diffusionKernel(
                    8,
                    intArrayOf(0, 0, 0, 1, 1),
                    intArrayOf(0, 1, 1, 1, 0),
                    intArrayOf(0, 0, 1, 0, 0),
                ),
        )

    fun usesErrorDiffusion(reduction: Reduction) = reduction in diffusionKernels

    // The center column of the first row marks the current pixel.
    private fun diffusionKernel(
        divisor: Int,
        vararg rows: IntArray,
    ): List<DiffusionTap> =
        buildList {
            for ((dy, row) in rows.withIndex()) {
                for ((column, numerator) in row.withIndex()) {
                    if (numerator != 0) add(DiffusionTap(column - row.size / 2, dy, numerator.toFloat() / divisor))
                }
            }
        }

    fun prepareOverscan(
        source: IntArray,
        width: Int,
        height: Int,
        profile: Profile,
        palette: Set<Ink>,
        resize: Resize,
        reduction: Reduction,
        options: ReductionOptions = ReductionOptions(),
        crop: CropRegion? = null,
        adjustments: ImageAdjustments = ImageAdjustments(),
    ): OverscanImage {
        require(width > 0 && height > 0 && source.size == width * height)
        require(Ink.WHITE in palette && profile.fallback.keys.containsAll(palette))
        // Geometry is defined on the nominal native frame. Conversion samples a larger
        // canvas: ten real source pixels of bleed on every side of that frame.
        val targetWidth = profile.width
        val targetHeight = profile.height
        val targetAspect = targetWidth.toDouble() / targetHeight
        val bleed = ImageOffset.MAX_OFFSET
        val canvasWidth = targetWidth + bleed * 2
        val canvasHeight = targetHeight + bleed * 2
        val region =
            when (resize) {
                Resize.CROP -> CropRegion.centered(width, height, targetAspect)
                Resize.ADJUST -> crop ?: CropRegion.centered(width, height, targetAspect)
                Resize.FIT, Resize.STRETCH -> null
            }
        // Fit preserves the source aspect ratio inside the rectangular target. Stretch
        // fills both target axes independently. CROP and ADJUST fill the target from
        // a region already shaped to the target's aspect ratio.
        val fitScale = minOf(targetWidth.toDouble() / width, targetHeight.toDouble() / height)
        val scaledWidth = if (resize == Resize.FIT) (width * fitScale).roundToInt().coerceAtLeast(1) else targetWidth
        val scaledHeight = if (resize == Resize.FIT) (height * fitScale).roundToInt().coerceAtLeast(1) else targetHeight
        val left = Math.floorDiv(targetWidth - scaledWidth, 2)
        val top = Math.floorDiv(targetHeight - scaledHeight, 2)

        // Keep the nominal frame's padding unchanged. Bleed is sampled from real source
        // data only on sides where image content actually reaches the nominal edge.
        fun extended(
            nominal: IntRange,
            target: Int,
        ): IntRange {
            val start = if (nominal.first == 0) 0 else nominal.first + bleed
            val end = if (nominal.last + 1 == target) target + bleed * 2 else nominal.last + 1 + bleed
            return start until end
        }
        val nominalColumns =
            if (region == null) {
                left until left + scaledWidth
            } else {
                cropContent(region.left, region.width, width, targetWidth)
            }
        val nominalRows =
            if (region == null) {
                top until top + scaledHeight
            } else {
                cropContent(region.top, region.height, height, targetHeight)
            }
        // Only EINKY_3S uses the bleed ring. Keep the verified square profiles' original
        // sampling, error-diffusion phase, and output exactly as before.
        val extendsBleed = profile == Profile.EINKY_3S
        val imageColumns =
            if (extendsBleed) {
                extended(nominalColumns, targetWidth)
            } else {
                (nominalColumns.first + bleed) until (nominalColumns.last + 1 + bleed)
            }
        val imageRows =
            if (extendsBleed) {
                extended(nominalRows, targetHeight)
            } else {
                (nominalRows.first + bleed) until (nominalRows.last + 1 + bleed)
            }
        val contentLeft = imageColumns.first
        val contentTop = imageRows.first
        val contentRight = imageColumns.last + 1
        val contentBottom = imageRows.last + 1
        val intermediate = IntArray(canvasWidth * canvasHeight)
        for (y in contentTop until contentBottom) {
            val nominalY = y - bleed
            for (x in contentLeft until contentRight) {
                val nominalX = x - bleed
                val sx =
                    if (region == null) {
                        (nominalX - left + 0.5) * width / scaledWidth
                    } else {
                        region.left + (nominalX + 0.5) * region.width / targetWidth
                    }
                val sy =
                    if (region == null) {
                        (nominalY - top + 0.5) * height / scaledHeight
                    } else {
                        region.top + (nominalY + 0.5) * region.height / targetHeight
                    }
                val sampled =
                    sample(
                        source,
                        width,
                        height,
                        (sx - 0.5).coerceIn(0.0, width - 1.0),
                        (sy - 0.5).coerceIn(0.0, height - 1.0),
                    )
                intermediate[y * canvasWidth + x] = adjustments.apply(sampled)
            }
        }

        val active = MutableList(canvasWidth * canvasHeight) { Ink.WHITE }
        val bayer = options.bayerSize.takeIf { reduction == Reduction.BAYER }
        val kernel =
            diffusionKernels[reduction].orEmpty().map { tap ->
                tap.copy(weight = tap.weight * (options.diffusionStrength / 100f))
            }
        // Extend edge pixels so diffusion can settle before it reaches the visible image.
        val margin = if (kernel.isNotEmpty() && options.diffusionStrength != 0) DIFFUSION_MARGIN else 0
        val scanLeft = contentLeft - margin
        val scanTop = contentTop - margin
        val scanRight = contentRight + margin
        val scanWidth = scanRight - scanLeft
        val errors = if (margin > 0) FloatArray(scanWidth * (contentBottom - scanTop) * 3) else null
        val channels = floatArrayOf(0f, 0f, 0f)
        val candidates = Ink.entries.filter { it in palette }.map { it to profile.argb(it) }

        for (y in scanTop until contentBottom) {
            val sourceY = y.coerceAtLeast(contentTop)
            val errorRow = (y - scanTop) * scanWidth
            val step = if (errors == null) 1 else options.scanDirection.step(y - contentTop)
            val columns = if (step > 0) scanLeft until scanRight else scanRight - 1 downTo scanLeft
            for (x in columns) {
                val sourceX = x.coerceIn(contentLeft, contentRight - 1)
                val index = sourceY * canvasWidth + sourceX
                val errorIndex = (errorRow + x - scanLeft) * 3
                val threshold = bayer?.offsetAt(x - bleed, y - bleed) ?: 0f
                for (channel in 0..2) {
                    channels[channel] =
                        (
                            component(intermediate[index], channel) + threshold +
                                (errors?.get(errorIndex + channel) ?: 0f)
                        ).coerceIn(0f, 255f)
                }
                val (ink, argb) =
                    candidates.minBy { (_, candidateArgb) ->
                        var distance = 0f
                        for (channel in 0..2) {
                            val delta = channels[channel] - component(candidateArgb, channel)
                            distance += delta * delta
                        }
                        distance
                    }
                if (x == sourceX && y == sourceY) active[index] = ink
                if (errors != null) {
                    for ((dx, dy, weight) in kernel) {
                        val nextX = x + dx * step
                        val nextY = y + dy
                        if (nextX !in scanLeft until scanRight || nextY >= contentBottom) continue
                        val next = (errorRow + dy * scanWidth + nextX - scanLeft) * 3
                        for (channel in 0..2) {
                            errors[next + channel] += (channels[channel] - component(argb, channel)) * weight
                        }
                    }
                }
            }
        }
        return OverscanImage(profile, active)
    }

    fun prepare(
        source: IntArray,
        width: Int,
        height: Int,
        profile: Profile,
        palette: Set<Ink>,
        resize: Resize,
        reduction: Reduction,
        options: ReductionOptions = ReductionOptions(),
        crop: CropRegion? = null,
        adjustments: ImageAdjustments = ImageAdjustments(),
    ): PreparedImage = prepareOverscan(source, width, height, profile, palette, resize, reduction, options, crop, adjustments).frame()

    // Continuous-tone preview of the source after the current geometry only: the
    // same crop/resize/fit selection as prepare(), but no colour adjustments and no
    // ink reduction. Returned ARGB pixels cover the visible area.
    fun previewRgb(
        source: IntArray,
        width: Int,
        height: Int,
        profile: Profile,
        resize: Resize,
        crop: CropRegion? = null,
    ): IntArray {
        require(width > 0 && height > 0 && source.size == width * height)
        val targetWidth = profile.width
        val targetHeight = profile.height
        val targetAspect = targetWidth.toDouble() / targetHeight
        val region =
            when (resize) {
                Resize.CROP -> CropRegion.centered(width, height, targetAspect)
                Resize.ADJUST -> crop ?: CropRegion.centered(width, height, targetAspect)
                Resize.FIT, Resize.STRETCH -> null
            }
        val fitScale = minOf(targetWidth.toDouble() / width, targetHeight.toDouble() / height)
        val scaledWidth = if (resize == Resize.FIT) (width * fitScale).roundToInt().coerceAtLeast(1) else targetWidth
        val scaledHeight = if (resize == Resize.FIT) (height * fitScale).roundToInt().coerceAtLeast(1) else targetHeight
        val left = Math.floorDiv(targetWidth - scaledWidth, 2)
        val top = Math.floorDiv(targetHeight - scaledHeight, 2)
        val columns = if (region == null) left until left + scaledWidth else cropContent(region.left, region.width, width, targetWidth)
        val rows = if (region == null) top until top + scaledHeight else cropContent(region.top, region.height, height, targetHeight)
        val active = IntArray(targetWidth * targetHeight) { 0xffffffff.toInt() }
        for (y in rows) {
            for (x in columns) {
                val sx =
                    if (region == null) {
                        (x - left + 0.5) * width / scaledWidth
                    } else {
                        region.left + (x + 0.5) * region.width / targetWidth
                    }
                val sy =
                    if (region == null) {
                        (y - top + 0.5) * height / scaledHeight
                    } else {
                        region.top + (y + 0.5) * region.height / targetHeight
                    }
                active[y * targetWidth + x] =
                    sample(
                        source,
                        width,
                        height,
                        (sx - 0.5).coerceIn(0.0, width - 1.0),
                        (sy - 0.5).coerceIn(0.0, height - 1.0),
                    )
            }
        }
        return active
    }

    private fun cropContent(
        offset: Double,
        regionExtent: Double,
        sourceExtent: Int,
        outputExtent: Int,
    ): IntRange {
        val start = (-offset * outputExtent / regionExtent).coerceAtLeast(0.0)
        val end = ((sourceExtent - offset) * outputExtent / regionExtent).coerceAtMost(outputExtent.toDouble())
        val first = ceil(start - 0.5).toInt()
        val endExclusive = ceil(end - 0.5).toInt()
        if (first < endExclusive) return first until endExclusive

        // Retain one pixel when a very thin image falls between output pixel centers.
        val nearest = ((start + end) / 2).toInt().coerceIn(0, outputExtent - 1)
        return nearest..nearest
    }

    private fun component(
        argb: Int,
        channel: Int,
    ) = (argb ushr (16 - channel * 8)) and 0xff

    private fun sample(
        source: IntArray,
        width: Int,
        height: Int,
        x: Double,
        y: Double,
    ): Int {
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val x1 = min(x0 + 1, width - 1)
        val y1 = min(y0 + 1, height - 1)
        val topLeft = source[y0 * width + x0]
        val topRight = source[y0 * width + x1]
        val bottomLeft = source[y1 * width + x0]
        val bottomRight = source[y1 * width + x1]
        val dx = x - x0
        val dy = y - y0
        var result = 0xff000000.toInt()
        for (channel in 0..2) {
            fun overWhite(pixel: Int): Double {
                val alpha = (pixel ushr 24) / 255.0
                return 255 + (component(pixel, channel) - 255) * alpha
            }
            val top = overWhite(topLeft) * (1 - dx) + overWhite(topRight) * dx
            val bottom = overWhite(bottomLeft) * (1 - dx) + overWhite(bottomRight) * dx
            result = result or ((top * (1 - dy) + bottom * dy).roundToInt() shl (16 - channel * 8))
        }
        return result
    }
}
