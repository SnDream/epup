package com.github.dayflower.epup

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

internal val ack = bytes(0x90, 0)
internal val samplePalette = bytes(0x46, 0xe0, 0, 0x80, 1, 0x81, 2, 0x83, 3, 0x82, 5, 0x86, 7, 0x85)

internal fun config(
    mode: Int = 0x60,
    capability: Int = 1,
    palette: ByteArray? = null,
    vendor: ByteArray = bytes(0x20, 0x1e, 0xa0, 1),
    suffix: ByteArray = byteArrayOf(),
    d1Tail: ByteArray = bytes(0x99),
    geometry: ByteArray? = null,
): ByteArray {
    val dimensions =
        geometry ?: when (mode) {
            0x60 -> bytes(0, 240, 0, 240)
            0x40 -> bytes(0, 200, 0, 200)
            else -> bytes(1, 0x90, 0, 200)
        }
    return bytes(0xc0, vendor.size) + vendor + bytes(0xa0, 7, 0xf0, 7, mode) + dimensions +
        bytes(0xd1, 2 + d1Tail.size, capability, if (mode == 0x60) 0x20 else 0x10) + d1Tail +
        (palette?.let { bytes(0xe0, it.size) + it } ?: byteArrayOf()) + suffix + ack
}

class ProtocolTest {
    @Test fun identifiesExactProfiles() {
        assertEquals(Profile.SIX, Identification.read(config()).profile)
        assertEquals(Profile.FOUR, Identification.read(config(mode = 0x40)).profile)
        assertNull(Identification.read(config(vendor = bytes(0x20, 0x1e, 0xa0, 1, 0))).profile)
        val a0Extended =
            config()
                .toMutableList()
                .apply {
                    this[7] = 8
                    add(15, 0)
                }.toByteArray()
        assertNull(Identification.read(a0Extended).profile)
        val wrongPrefix = config().apply { this[18] = 0x10 }
        assertNull(Identification.read(wrongPrefix).profile)
    }

    @Test fun identifiesEinky3sFromItsReportedTypeAConfiguration() {
        val device =
            Identification.read(
                config(
                    geometry = bytes(0x01, 0x90, 0x01, 0x30),
                    d1Tail = ByteArray(5),
                    palette = samplePalette,
                ),
            )
        assertEquals(Profile.EINKY_3S, device.profile)
        assertEquals(304, device.profile!!.width)
        assertEquals(400, device.profile!!.height)
        assertEquals(4, device.profile!!.bitsPerPixel)
        assertEquals(4, device.profile!!.destinationCount)
        assertEquals(Compression.SUPPORTED, device.compression)
        assertArrayEquals(bytes(0xf0, 7, 0x60, 1, 0x90, 1, 0x30), device.tlvs.getValue(0xa0))
        assertArrayEquals(bytes(1, 0x20, 0, 0, 0, 0, 0), device.tlvs.getValue(0xd1))
        assertArrayEquals(samplePalette, device.tlvs.getValue(0xe0))
        // Hardware confirmed the E0 low-nibble wire codes once orientation was correct:
        // wire 0=black, 1=white, 2=yellow, 3=red, 5=blue, 6=green.
        assertEquals(
            mapOf(
                Ink.BLACK to 0,
                Ink.WHITE to 1,
                Ink.RED to 3,
                Ink.YELLOW to 2,
                Ink.GREEN to 6,
                Ink.BLUE to 5,
            ),
            device.palette,
        )
        assertEquals(Profile.EINKY_3S.fallback, device.palette)
        assertNull(device.paletteError)
        assertNull(Transfer.blockedReason(device))

        // Nearby dimensions and other panel types must not inherit this profile.
        val nearbyDimensions =
            Identification.read(
                config(geometry = bytes(0x01, 0x90, 0x01, 0x31), d1Tail = ByteArray(5)),
            )
        assertNull(nearbyDimensions.profile)
        val wrongType =
            Identification.read(
                config(mode = 0x40, geometry = bytes(0x01, 0x90, 0x01, 0x30), d1Tail = ByteArray(5)),
            )
        assertNull(wrongType.profile)
        val malformedPalette =
            Identification.read(
                config(geometry = bytes(0x01, 0x90, 0x01, 0x30), d1Tail = ByteArray(5), palette = byteArrayOf()),
            )
        assertEquals(Profile.EINKY_3S, malformedPalette.profile)
        assertNull(malformedPalette.palette)
        assertNotNull(malformedPalette.paletteError)
        assertNotNull(Transfer.blockedReason(malformedPalette))
    }

    @Test fun automaticallySelectsFourColorForTheKnownTwoColorResponse() {
        val device = Identification.read(config(mode = 0x20))
        assertEquals(Profile.FOUR, device.profile)
        assertEquals(Profile.FOUR.fallback, device.palette)
        assertEquals(Compression.SUPPORTED, device.compression)
        assertArrayEquals(bytes(0xf0, 7, 0x20, 1, 0x90, 0, 0xc8), device.tlvs.getValue(0xa0))
        assertNotNull(Transfer.blockedReason(device))
        val verified = Identification.read(config(mode = 0x20, d1Tail = ByteArray(5)))
        assertNull(Transfer.blockedReason(verified))

        assertNull(Identification.read(config(mode = 0x20, palette = samplePalette)).palette)
        assertNull(Identification.read(config(mode = 0x20, vendor = bytes(0))).profile)
        assertNull(Identification.read(config(mode = 0x20, capability = 0)).profile)
        val wrongDimensions = config(mode = 0x20).apply { this[14] = 0xc9.toByte() }
        assertNull(Identification.read(wrongDimensions).profile)
    }

    @Test fun validatesStatusBeforeParsingAndRejectsMalformedTlvs() {
        val badStatus = config(suffix = bytes(0xff)).apply { this[lastIndex] = 1 }
        assertTrue(
            assertThrows(ProtocolError::class.java) { Identification.read(badStatus) }
                .message!!
                .contains("status"),
        )
        for (suffix in listOf(bytes(0xe0), bytes(0xe0, 3, 1), bytes(0xc0, 0))) {
            assertThrows(ProtocolError::class.java) { Identification.read(config(suffix = suffix)) }
        }
        assertEquals(Profile.SIX, Identification.read(config(suffix = bytes(0xb2, 1, 0))).profile)
    }

    @Test fun readsCapabilityIndependently() {
        assertEquals(Compression.SUPPORTED, Identification.read(config()).compression)
        assertEquals(Compression.UNSUPPORTED, Identification.read(config(capability = 0)).compression)
        assertEquals(Compression.UNKNOWN, Identification.read(config(capability = 2)).compression)
        assertEquals(Compression.UNKNOWN, Identification.read(ack).compression)
        assertEquals(Compression.UNKNOWN, Identification.read(bytes(0xd1, 0) + ack).compression)
        assertEquals(Compression.SUPPORTED, Identification.read(bytes(0xd1, 1, 1) + ack).compression)
    }

    @Test fun appliesFallbackAndValidatesE0() {
        assertEquals(Profile.SIX.fallback, Identification.read(config()).palette)
        assertEquals(Profile.FOUR.fallback, Identification.read(config(mode = 0x40)).palette)
        assertEquals(Profile.SIX.fallback, Identification.read(config(palette = samplePalette)).palette)
        assertNull(Identification.read(config(mode = 0x40, palette = samplePalette)).palette)
        val remapped = samplePalette.copyOf().apply { this[3] = 0xfa.toByte() }
        assertEquals(10, Identification.read(config(palette = remapped)).palette!![Ink.BLACK])
        val badTables =
            listOf(
                byteArrayOf(),
                samplePalette.copyOf().apply { this[0] = 0x45 },
                samplePalette.copyOf().apply { this[1] = 0 },
                samplePalette.copyOf(12),
                samplePalette.copyOf().apply { this[4] = 0 },
                samplePalette.copyOf().apply { this[5] = 0x70 },
                samplePalette.copyOf().apply { this[4] = 6 },
            )
        for (table in badTables) {
            val rejected = Identification.read(config(palette = table))
            assertNull(rejected.palette)
            assertNotNull(rejected.paletteError)
        }
    }

    @Test fun packsSixColorRowsIntoFourConsecutiveDestinations() {
        val width = Profile.SIX.width
        val height = Profile.SIX.height
        val pixels = MutableList(width * height) { Ink.WHITE }
        pixels[width - 1] = Ink.RED
        pixels[width - 2] = Ink.YELLOW
        pixels[0] = Ink.BLACK
        pixels[width * 61 - 1] = Ink.GREEN
        pixels[width * 61 - 2] = Ink.BLUE
        pixels[width * height - 1] = Ink.YELLOW
        val data = PanelEncoding.encode(PreparedImage(Profile.SIX, pixels), Profile.SIX.fallback)
        assertEquals(listOf(7200, 7200, 7200, 7200), data.map { it.size })
        assertEquals(0x32, data[0][0].unsigned())
        assertEquals(0x10, data[0][119].unsigned())
        assertEquals(0x65, data[1][0].unsigned())
        assertEquals(0x21, data[3][7080].unsigned())
    }

    @Test fun packsEinky3sInCalibratedColumnOrderIntoFourConsecutiveDestinations() {
        val width = Profile.EINKY_3S.width
        val height = Profile.EINKY_3S.height
        val pixels = MutableList(width * height) { Ink.WHITE }

        // Leftmost column: top two pixels, then bottom two pixels.
        pixels[0] = Ink.RED
        pixels[width] = Ink.GREEN
        pixels[(height - 1) * width] = Ink.YELLOW

        // Next column to the right starts 200 packed bytes after the leftmost column.
        pixels[1] = Ink.YELLOW
        pixels[width + 1] = Ink.BLUE

        // The last byte of destination 0 and the first byte of destination 1.
        pixels[398 * width + 75] = Ink.RED
        pixels[399 * width + 75] = Ink.YELLOW
        pixels[76] = Ink.GREEN
        pixels[width + 76] = Ink.BLUE

        // Destination 3 starts with column 228 and ends with the rightmost column.
        pixels[228] = Ink.BLACK
        pixels[398 * width + width - 1] = Ink.BLACK
        pixels[399 * width + width - 1] = Ink.RED

        val data = PanelEncoding.encode(PreparedImage(Profile.EINKY_3S, pixels), Profile.EINKY_3S.fallback)
        assertEquals(listOf(15_200, 15_200, 15_200, 15_200), data.map { it.size })
        assertEquals(width * height / 2, data.sumOf { it.size })

        // E0 wire codes confirmed on Einky 3S hardware:
        // BLACK=0, WHITE=1, RED=3, YELLOW=2, GREEN=6, BLUE=5.
        // Two pixels in one byte are vertically adjacent in one logical column, top first.
        assertEquals(0x36, data[0][0].unsigned())
        assertEquals(0x12, data[0][199].unsigned())
        assertEquals(0x25, data[0][200].unsigned())
        assertEquals(0x11, data[0][15000].unsigned())
        assertEquals(0x32, data[0][15199].unsigned())
        assertEquals(0x65, data[1][0].unsigned())
        assertEquals(0x01, data[3][0].unsigned())
        assertEquals(0x11, data[3][15000].unsigned())
        assertEquals(0x03, data[3][15199].unsigned())
    }

    @Test fun packsFourColorColumnsWithBothReferenceTransforms() {
        val size = Profile.FOUR.width
        val pixels = MutableList(size * size) { Ink.WHITE }
        pixels[0] = Ink.BLACK
        pixels[1] = Ink.WHITE
        pixels[2] = Ink.YELLOW
        pixels[3] = Ink.RED
        pixels[size - 1] = Ink.BLACK
        pixels[size - 2] = Ink.RED
        pixels[size - 3] = Ink.YELLOW
        pixels[size - 4] = Ink.BLACK
        pixels[size * 2 - 1] = Ink.RED
        val image = PreparedImage(Profile.FOUR, pixels)
        val hipoink = PanelEncoding.encode(image, Profile.FOUR.fallback).single()
        val goodDisplay = PanelEncoding.encode(image, Profile.FOUR.fallback, FourColorOrientation.GOOD_DISPLAY).single()
        assertEquals(10_000, hipoink.size)
        assertEquals(0x38, hipoink[0].unsigned())
        assertEquals(0xd5, hipoink[50].unsigned())
        assertEquals(0x1b, goodDisplay[0].unsigned())
    }

    @Test fun fragmentsEveryBlockAndResetsNumbersForEachDestination() {
        val payload = D3.build(List(4) { ByteArray(7200) }, LzoPolicy.LITERAL)
        assertEquals(128, payload.commands.size)
        assertEquals(257, payload.largestCommand)
        assertEquals(4 * (2012 * 3 + 1209) + 128 * 7, payload.byteCount)
        for (destination in 0..3) {
            for (block in 0..3) {
                val streams = if (block == 3) 5 else 9
                for (fragment in 0 until streams) {
                    val command = payload.commands[destination * 32 + block * 9 + fragment]
                    val last = fragment == streams - 1
                    assertArrayEquals(
                        bytes(
                            0xf0,
                            0xd3,
                            destination,
                            if (last) 1 else 0,
                            command.size - 5,
                            block,
                            fragment,
                        ),
                        command.copyOf(7),
                    )
                    assertEquals(
                        if (!last) {
                            257
                        } else if (block == 3) {
                            216
                        } else {
                            19
                        },
                        command.size,
                    )
                }
            }
        }
    }

    @Test fun fragmentsEachEinky3sDestinationIntoEightLzoBlocks() {
        val payload = D3.build(List(4) { ByteArray(15_200) }, LzoPolicy.LITERAL)
        assertEquals(272, payload.commands.size)
        assertEquals(257, payload.largestCommand)
        for (destination in 0..3) {
            for (block in 0..7) {
                val fragments = if (block == 7) 5 else 9
                for (fragment in 0 until fragments) {
                    val command = payload.commands[destination * 68 + block * 9 + fragment]
                    val last = fragment == fragments - 1
                    assertArrayEquals(
                        bytes(
                            0xf0,
                            0xd3,
                            destination,
                            if (last) 1 else 0,
                            command.size - 5,
                            block,
                            fragment,
                        ),
                        command.copyOf(7),
                    )
                    assertEquals(
                        if (!last) {
                            257
                        } else if (block == 7) {
                            216
                        } else {
                            19
                        },
                        command.size,
                    )
                }
            }
        }
    }

    @Test fun choosesAWholeImagePolicyByFragmentedApduSize() {
        val raw = listOf(ByteArray(4000).apply { this[2000] = 1 })
        val smaller =
            D3.build(raw, LzoPolicy.WHEN_SMALLER) {
                ByteArray(if (it[0] == 0.toByte()) 2013 else 20)
            }
        assertTrue(smaller.compressed)
        assertEquals(20, smaller.commands.last().size - 7)
        assertEquals(2013, smaller.commands.filter { it[5] == 0.toByte() }.sumOf { it.size - 7 })

        val tie = D3.build(raw, LzoPolicy.WHEN_SMALLER) { ByteArray(2012) }
        val larger = D3.build(raw, LzoPolicy.WHEN_SMALLER) { ByteArray(2013) }
        assertFalse(tie.compressed)
        assertFalse(larger.compressed)
        val fewerHeaders =
            D3.build(raw, LzoPolicy.WHEN_SMALLER) {
                ByteArray(if (it[0] == 0.toByte()) 2000 else 2024)
            }
        val overheadTie =
            D3.build(raw, LzoPolicy.WHEN_SMALLER) {
                ByteArray(if (it[0] == 0.toByte()) 2000 else 2031)
            }
        assertTrue(fewerHeaders.compressed)
        assertFalse(overheadTie.compressed)
    }

    @Test fun lzoFramesMatchReferenceStreams() {
        val one = bytes(0xcd)
        assertArrayEquals(bytes(18, 0xcd, 0x11, 0, 0), Lzo1x.literal(one))
        val repeated = ByteArray(2000) { 0xab.toByte() }
        val literal = Lzo1x.literal(repeated)
        assertArrayEquals(bytes(0, 0, 0, 0, 0, 0, 0, 0, 197), literal.copyOf(9))
        assertArrayEquals(repeated, literal.copyOfRange(9, literal.size - 3))
        assertArrayEquals(
            bytes(18, 0xab, 32, 0, 0, 0, 0, 0, 0, 0, 181, 0, 0, 17, 0, 0),
            Lzo1x.compress(repeated),
        )
    }
}
