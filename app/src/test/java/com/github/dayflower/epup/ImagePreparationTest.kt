package com.github.dayflower.epup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Properties

class ImagePreparationTest {
    private val profile = Profile.FOUR

    private fun visiblePixels(image: PreparedImage): List<Ink> {
        val bounds = image.profile.visibleArea
        return buildList {
            for (y in bounds.top until bounds.bottom) {
                addAll(image.pixels.subList(y * image.profile.width + bounds.left, y * image.profile.width + bounds.right))
            }
        }
    }

    private fun placeInVisibleArea(
        target: Profile,
        active: List<Ink>,
    ): List<Ink> {
        val bounds = target.visibleArea
        require(active.size == bounds.width * bounds.height)
        val output = MutableList(target.pixelCount) { Ink.WHITE }
        for (y in 0 until bounds.height) {
            output.setRange((y + bounds.top) * target.width + bounds.left, active, y * bounds.width, bounds.width)
        }
        return output
    }

    private fun MutableList<Ink>.setRange(
        destinationOffset: Int,
        source: List<Ink>,
        sourceOffset: Int,
        count: Int,
    ) {
        for (index in 0 until count) this[destinationOffset + index] = source[sourceOffset + index]
    }

    @Test fun resizesToFullNativeDimensionsAndKeepsFitPaddingWhite() {
        val row = listOf(Ink.BLACK, Ink.RED, Ink.YELLOW, Ink.BLACK)
        val source = (row + row).map(profile::argb).toIntArray()
        val output =
            Resize.entries.associateWith {
                ImagePreparation.prepare(source, 4, 2, profile, profile.fallback.keys, it, Reduction.NEAREST)
            }
        assertTrue(output.values.all { it.pixels.size == 40_000 })
        assertEquals(Ink.RED, output.getValue(Resize.CROP).pixels[0])
        assertEquals(Ink.YELLOW, output.getValue(Resize.CROP).pixels[150])
        assertEquals(Ink.BLACK, output.getValue(Resize.STRETCH).pixels[0])
        val fit = output.getValue(Resize.FIT).pixels
        assertTrue(fit.take(10_000).all { it == Ink.WHITE })
        assertEquals(Ink.BLACK, fit[10_000])
        assertTrue(fit.drop(30_000).all { it == Ink.WHITE })
    }

    @Test fun dithersAndRendersUsingTheTargetPanelsRed() {
        assertNotEquals(Profile.FOUR.argb(Ink.RED), Profile.SIX.argb(Ink.RED))
        for (target in Profile.entries) {
            val red = target.argb(Ink.RED)
            assertNotEquals(0xffff0000.toInt(), red)
            for (method in Reduction.entries) {
                val image =
                    ImagePreparation.prepare(
                        intArrayOf(red),
                        1,
                        1,
                        target,
                        target.fallback.keys,
                        Resize.STRETCH,
                        method,
                    )
                assertEquals(target.pixelCount, image.pixels.size)
                val visible = visiblePixels(image)
                assertEquals(target.visibleArea.width * target.visibleArea.height, visible.size)
                assertEquals(setOf(Ink.RED), visible.toSet())
                val rgb = image.rgbPixels()
                val bounds = target.visibleArea
                for (y in bounds.top until bounds.bottom) {
                    for (x in bounds.left until bounds.right) {
                        assertEquals(red, rgb[y * target.width + x])
                    }
                }
            }
        }
        val mutedRed =
            ImagePreparation.prepare(
                intArrayOf(0xff7f6660.toInt()),
                1,
                1,
                profile,
                profile.fallback.keys,
                Resize.STRETCH,
                Reduction.NEAREST,
            )
        assertEquals(setOf(Ink.RED), mutedRed.colors)
    }

    @Test fun cropPositionAndZoomDetermineThePixelsInBothDisplayProfiles() {
        val width = 12
        val height = 6
        val centered = CropRegion.centered(width, height)
        val moved = centered.move(3.0, 0.0, width, height)
        val zoomed = moved.zoom(3.0, 1.0, 0.5, width, height)
        assertEquals(6.0, moved.left, 0.0)
        assertEquals(0.0, moved.top, 0.0)
        assertEquals(10.0, zoomed.left, 0.0)
        assertEquals(2.0, zoomed.top, 0.0)
        assertEquals(2.0, zoomed.side, 0.0)
        assertEquals(1.0, zoomed.zoom(100.0, 0.5, 0.5, width, height).side, 0.0)
        assertEquals(48.0, zoomed.zoom(0.01, 0.5, 0.5, width, height).side, 0.0)

        for (target in Profile.entries) {
            val source =
                IntArray(width * height) {
                    target.argb(if (it % width >= 9) Ink.BLACK else Ink.WHITE)
                }

            fun prepare(
                resize: Resize,
                crop: CropRegion? = null,
            ) = ImagePreparation.prepare(
                source,
                width,
                height,
                target,
                setOf(Ink.BLACK, Ink.WHITE),
                resize,
                Reduction.NEAREST,
                crop = crop,
            )
            assertEquals(setOf(Ink.WHITE), visiblePixels(prepare(Resize.CROP)).toSet())
            assertEquals(setOf(Ink.BLACK, Ink.WHITE), visiblePixels(prepare(Resize.ADJUST, moved)).toSet())
            assertEquals(setOf(Ink.BLACK), visiblePixels(prepare(Resize.ADJUST, zoomed)).toSet())
            assertEquals(prepare(Resize.FIT).pixels, prepare(Resize.ADJUST, CropRegion.fit(width, height, target.aspect)).pixels)
            for (mode in listOf(Resize.CROP, Resize.FIT, Resize.STRETCH)) {
                assertEquals(prepare(mode).pixels, prepare(mode, zoomed).pixels)
            }
        }
    }

    @Test fun zoomingOutAndPanningAddsWhitePaddingWithoutDitheringIt() {
        val width = 12
        val height = 6
        val centered = CropRegion.centered(width, height)
        val squareCrop = centered.zoom(0.25, 0.5, 0.5, width, height).move(3.0, 3.0, width, height)
        assertEquals(24.0, squareCrop.side, 0.0)
        for (target in Profile.entries) {
            val crop =
                CropRegion
                    .centered(width, height, target.aspect)
                    .zoom(0.25, 0.5, 0.5, width, height)
                    .move(3.0, 3.0, width, height)
            val source = IntArray(width * height) { target.argb(Ink.BLACK) }
            val palette = setOf(Ink.BLACK, Ink.WHITE)
            val bounds = target.visibleArea
            val expected =
                placeInVisibleArea(
                    target,
                    List(bounds.width * bounds.height) { index ->
                        val x = index % bounds.width
                        val y = index / bounds.width
                        val sx = crop.left + (x + 0.5) * crop.width / bounds.width
                        val sy = crop.top + (y + 0.5) * crop.height / bounds.height
                        val inside = sx >= 0.0 && sx < width && sy >= 0.0 && sy < height
                        if (inside) Ink.BLACK else Ink.WHITE
                    },
                )
            for (method in Reduction.entries) {
                val image =
                    ImagePreparation.prepare(
                        source,
                        width,
                        height,
                        target,
                        palette,
                        Resize.ADJUST,
                        method,
                        crop = crop,
                    )
                assertEquals("${target.name}, ${method.label}", expected, image.pixels)
            }
        }
    }

    @Test fun compositesTransparencyBeforeReductionAndUsesOnlyPaletteColors() {
        val palette = setOf(Ink.BLACK, Ink.WHITE)
        for (method in Reduction.entries) {
            val transparent =
                ImagePreparation.prepare(
                    intArrayOf(0x00ff0000),
                    1,
                    1,
                    profile,
                    palette,
                    Resize.STRETCH,
                    method,
                )
            assertEquals(setOf(Ink.WHITE), transparent.colors)
            val gray =
                ImagePreparation.prepare(
                    intArrayOf(0xff777777.toInt(), 0xff777777.toInt()),
                    2,
                    1,
                    profile,
                    palette,
                    Resize.FIT,
                    method,
                )
            assertTrue(gray.pixels.take(10_000).all { it == Ink.WHITE })
            assertTrue(gray.pixels.drop(30_000).all { it == Ink.WHITE })
            val content = gray.pixels.subList(10_000, 30_000).toSet()
            assertEquals(if (method == Reduction.NEAREST) setOf(Ink.BLACK) else palette, content)
        }
    }

    @Test fun bayerMatrixSizeChangesThePatternWithoutChangingTheCorrectionRange() {
        val expectedRows =
            mapOf(
                BayerSize.TWO to ".#.#.#.#",
                BayerSize.FOUR to "##.###.#",
                BayerSize.EIGHT to "######.#",
            )
        val size = profile.width
        val source = intArrayOf(0xff676767.toInt())
        val palette = setOf(Ink.BLACK, Ink.WHITE)
        for ((matrix, row) in expectedRows) {
            val offsets = List(matrix.side * matrix.side) { matrix.offsetAt(it % matrix.side, it / matrix.side) }
            assertEquals(offsets.size, offsets.toSet().size)
            assertEquals(-45f, offsets.min(), 0f)
            assertEquals(45f, offsets.max(), 0f)

            val image =
                ImagePreparation.prepare(
                    source,
                    1,
                    1,
                    profile,
                    palette,
                    Resize.STRETCH,
                    Reduction.BAYER,
                    ReductionOptions(bayerSize = matrix),
                )
            val expectedInks = row.map { if (it == '#') Ink.BLACK else Ink.WHITE }
            assertEquals(matrix.label, expectedInks, image.pixels.subList(size, size + row.length))
        }
    }

    @Test fun diffusionFollowsTheSelectedScanDirection() {
        val source = intArrayOf(0xff808080.toInt())
        val palette = setOf(Ink.BLACK, Ink.WHITE)
        val patterns =
            ScanDirection.entries.associateWith { direction ->
                ImagePreparation
                    .prepare(
                        source,
                        1,
                        1,
                        profile,
                        palette,
                        Resize.STRETCH,
                        Reduction.FLOYD_STEINBERG,
                        ReductionOptions(scanDirection = direction),
                    ).pixels
                    .chunked(profile.width)
            }
        val leftToRight = patterns.getValue(ScanDirection.LEFT_TO_RIGHT)
        val rightToLeft = patterns.getValue(ScanDirection.RIGHT_TO_LEFT)
        val serpentine = patterns.getValue(ScanDirection.SERPENTINE)
        assertEquals(leftToRight.map { it.reversed() }, rightToLeft)
        assertNotEquals(leftToRight, rightToLeft)
        assertNotEquals(leftToRight, serpentine)
        assertNotEquals(rightToLeft, serpentine)
    }

    @Test fun diffusionStrengthChangesTheAmountOfErrorPassedOn() {
        val source = intArrayOf(0xff808080.toInt())
        val palette = setOf(Ink.BLACK, Ink.WHITE)
        val nearest = ImagePreparation.prepare(source, 1, 1, profile, palette, Resize.STRETCH, Reduction.NEAREST)
        val outputs =
            listOf(0, 50, 100).map { strength ->
                ImagePreparation
                    .prepare(
                        source,
                        1,
                        1,
                        profile,
                        palette,
                        Resize.STRETCH,
                        Reduction.FLOYD_STEINBERG,
                        ReductionOptions(diffusionStrength = strength),
                    ).pixels
            }
        assertEquals(nearest.pixels, outputs[0])
        val whiteCounts = outputs.map { pixels -> pixels.count { it == Ink.WHITE } }
        assertTrue(whiteCounts[0] < whiteCounts[1] && whiteCounts[1] < whiteCounts[2])
    }

    @Test fun diffusionMethodsProduceTheirExpectedDotPatterns() {
        val expected =
            mapOf(
                Reduction.FLOYD_STEINBERG to listOf(".#.#.##.#.#.", "##.##.#.##.#", ".##.#.##.##.", ".#.##.#.#.#."),
                Reduction.JARVIS_JUDICE_NINKE to listOf(".##.###.##.#", ".##.##.##.#.", ".#.#..##.##.", "#.###.#.##.#"),
                Reduction.STUCKI to listOf(".##.#.#.##.#", "##.###.#.##.", ".##.#.##.#.#", "#.#.##.##.##"),
                Reduction.ATKINSON to listOf("#.####..##.#", "#.##.###.##.", "##.#..##.###", "##.###.##..#"),
            )
        val width = profile.width
        val height = 4
        val top = (profile.height - height) / 2
        val source = IntArray(width * height) { 0xff717171.toInt() }
        val palette = setOf(Ink.BLACK, Ink.WHITE)
        for ((method, rows) in expected) {
            val image = ImagePreparation.prepare(source, width, height, profile, palette, Resize.FIT, method)
            rows.forEachIndexed { y, row ->
                val start = (top + y) * width
                val expectedInks = row.map { if (it == '#') Ink.BLACK else Ink.WHITE }
                assertEquals("${method.label}, row $y", expectedInks, image.pixels.subList(start, start + row.length))
            }
        }
    }

    @Test fun diffusionAvoidsRedLinesAtGrayImageEdges() {
        val methods = listOf(Reduction.FLOYD_STEINBERG, Reduction.JARVIS_JUDICE_NINKE, Reduction.STUCKI, Reduction.ATKINSON)
        val width = profile.width
        val height = profile.height
        for (method in methods) {
            val image =
                ImagePreparation.prepare(
                    intArrayOf(0xff808080.toInt()),
                    1,
                    1,
                    profile,
                    profile.fallback.keys,
                    Resize.STRETCH,
                    method,
                )
            val redAcrossTop = image.pixels.take(width).count { it == Ink.RED }
            val redDownLeft = (0 until height).count { image.pixels[it * width] == Ink.RED }
            assertTrue("${method.label}: $redAcrossTop red pixels across the top", redAcrossTop < width / 3)
            assertTrue("${method.label}: $redDownLeft red pixels down the left", redDownLeft < height / 3)
        }
    }

    @Test fun logicalColorsRoundTripThroughSavedRgbAndMetadata() {
        val profiles = listOf(Profile.SIX, Profile.EINKY_3S)
        for (target in profiles) {
            val pixels = List(target.pixelCount) { Ink.entries[it % Ink.entries.size] }
            val image = PreparedImage(target, pixels)
            val output = ByteArrayOutputStream()
            Gallery.metadata(image).store(output, null)
            val metadata = Properties().apply { load(ByteArrayInputStream(output.toByteArray())) }
            val restored = PreparedImage.fromRgb(image.profile, image.rgbPixels(), Gallery.storedColors(metadata, image.profile))
            assertEquals(pixels, restored.pixels)
            assertThrows(IllegalArgumentException::class.java) { Gallery.storedColors(metadata, Profile.FOUR) }
        }
    }

    @Test fun centeringOffsetMovesReducedPixelsWithinTheVisibleAreaAndClipsAtEdges() {
        val target = Profile.EINKY_3S
        val bounds = target.visibleArea
        val red = target.argb(Ink.RED)
        val offset = ImageOffset(x = 5, y = -3)
        val image =
            ImagePreparation.prepare(
                intArrayOf(red),
                1,
                1,
                target,
                setOf(Ink.RED, Ink.WHITE),
                Resize.STRETCH,
                Reduction.NEAREST,
                offset = offset,
            )
        val expected =
            List(target.pixelCount) { index ->
                val x = index % target.width - bounds.left
                val y = index / target.width - bounds.top
                val sourceX = x - offset.x
                val sourceY = y - offset.y
                val destinationInside = x in 0 until bounds.width && y in 0 until bounds.height
                val sourceInside = sourceX in 0 until bounds.width && sourceY in 0 until bounds.height
                if (destinationInside && sourceInside) Ink.RED else Ink.WHITE
            }
        assertEquals(expected, image.pixels)
        assertEquals(Ink.RED, image.pixels[bounds.top * target.width + bounds.left + 5])
        assertEquals(Ink.WHITE, image.pixels[bounds.top * target.width + bounds.left + 4])
        assertEquals(Ink.WHITE, image.pixels[(bounds.top + 381) * target.width + bounds.left + 5])
        assertEquals(ImageOffset(), ImageOffset(0, 0))
        assertThrows(IllegalArgumentException::class.java) { ImageOffset(ImageOffset.MAX_OFFSET + 1, 0) }
    }

    @Test fun composesRectangularImagesIntoTheVisibleAperture() {
        val target = Profile.EINKY_3S
        val bounds = target.visibleArea
        assertEquals(PixelBounds(8, 8, 296, 392), bounds)
        assertEquals(288, bounds.width)
        assertEquals(384, bounds.height)
        assertEquals(0.75, target.aspect, 0.0)
        val red = target.argb(Ink.RED)
        val image =
            ImagePreparation.prepare(
                intArrayOf(red),
                1,
                1,
                target,
                setOf(Ink.RED, Ink.WHITE),
                Resize.STRETCH,
                Reduction.NEAREST,
            )
        val expected =
            List(target.pixelCount) { index ->
                val x = index % target.width
                val y = index / target.width
                if (x in bounds.left until bounds.right && y in bounds.top until bounds.bottom) Ink.RED else Ink.WHITE
            }
        assertEquals(expected, image.pixels)
    }

    @Test fun levelsBrightnessAndSaturationAdjustRgbBeforeReduction() {
        val gray = 0xff808080.toInt()
        val warm = 0xffc86432.toInt()
        assertEquals(gray, ImageAdjustments().apply(gray))
        assertEquals(0xffb3b3b3.toInt(), ImageAdjustments(brightness = 20).apply(gray))
        assertEquals(0xff4d4d4d.toInt(), ImageAdjustments(brightness = -20).apply(gray))
        assertEquals(0xff808080.toInt(), ImageAdjustments(levels = 100).apply(0xff404040.toInt()))
        assertEquals(0xff101010.toInt(), ImageAdjustments(levels = -100).apply(0xff404040.toInt()))
        assertEquals(0xff767676.toInt(), ImageAdjustments(saturation = -100).apply(warm))
        assertEquals(0xffff5200.toInt(), ImageAdjustments(saturation = 100).apply(warm))
        assertThrows(IllegalArgumentException::class.java) { ImageAdjustments(levels = 101) }
        assertThrows(IllegalArgumentException::class.java) { ImageAdjustments(brightness = -101) }
        assertThrows(IllegalArgumentException::class.java) { ImageAdjustments(saturation = 101) }
    }

    @Test fun appliesColourAdjustmentsBeforeNearestColorReduction() {
        val gray = intArrayOf(0xff808080.toInt())
        val palette = setOf(Ink.BLACK, Ink.WHITE)

        fun prepare(adjustments: ImageAdjustments) =
            ImagePreparation.prepare(
                gray,
                1,
                1,
                profile,
                palette,
                Resize.STRETCH,
                Reduction.NEAREST,
                adjustments = adjustments,
            )

        // Mid-gray maps to the darker ink; brightening it by 20% crosses to white first.
        assertEquals(Ink.BLACK, prepare(ImageAdjustments()).pixels.first())
        assertEquals(Ink.WHITE, prepare(ImageAdjustments(brightness = 20)).pixels.first())
    }

    @Test fun horizontalMirrorReflectsTheCropRegionWithinTheSource() {
        val region = CropRegion.centered(12, 6, 0.75)
        val mirrored = region.mirroredHorizontally(12)
        assertEquals(region.side, mirrored.side, 0.0)
        assertEquals(region.width, mirrored.width, 0.0)
        assertEquals(region.height, mirrored.height, 0.0)
        assertEquals(region.top, mirrored.top, 0.0)
        assertEquals(region.aspect, mirrored.aspect, 0.0)
        assertEquals(12.0 - region.left - region.width, mirrored.left, 0.0)
        assertEquals(region, mirrored.mirroredHorizontally(12))
    }

    @Test fun originalPreviewKeepsContinuousColoursAndFollowsTheCenteringOffset() {
        val target = Profile.EINKY_3S
        val bounds = target.visibleArea
        val orange = 0xffc86432.toInt()
        val preview = ImagePreparation.previewRgb(intArrayOf(orange), 1, 1, target, Resize.STRETCH)
        assertEquals(bounds.width * bounds.height, preview.size)
        assertTrue(preview.all { it == orange })

        val shifted = ImagePreparation.previewRgb(intArrayOf(orange), 1, 1, target, Resize.STRETCH, offset = ImageOffset(2, 3))
        assertEquals(0xffffffff.toInt(), shifted[0])
        assertEquals(0xffffffff.toInt(), shifted[3 * bounds.width + 1])
        assertEquals(orange, shifted[3 * bounds.width + 2])
        assertEquals(orange, shifted[bounds.height * bounds.width - 1])
    }
}
