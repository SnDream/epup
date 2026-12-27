package com.github.dayflower.epup

import java.io.IOException

internal fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

internal fun Byte.unsigned() = toInt() and 0xff

internal fun ByteArray.hex() = joinToString(" ") { "%02X".format(it.unsigned()) }

internal enum class Ink(
    val id: Int,
) {
    BLACK(0),
    WHITE(1),
    RED(2),
    YELLOW(3),
    GREEN(5),
    BLUE(7),
}

// Wire nibbles for the six-color E0 palette. Hardware feedback from the Einky 3S,
// after its orientation was corrected, confirmed these are also its physical colors:
// 0=black, 1=white, 2=yellow, 3=red, 5=blue, 6=green. Do not confuse them with the
// logical Ink ids (red=2, yellow=3, green=5, blue=7).
private val sixInkWireCodes =
    mapOf(
        Ink.BLACK to 0,
        Ink.WHITE to 1,
        Ink.RED to 3,
        Ink.YELLOW to 2,
        Ink.GREEN to 6,
        Ink.BLUE to 5,
    )

// OpenDisplay/epaper-dithering, spectra_7_3_6color_cr30.json (7.3-inch Spectra 6).
// Panel-white-relative D65 Lab converted to sRGB for use as an approximation.
private val sixInkAppearance =
    mapOf(
        Ink.BLACK to 0x493450,
        Ink.WHITE to 0xffffff,
        Ink.RED to 0xba3227,
        Ink.YELLOW to 0xfffb06,
        Ink.GREEN to 0x3f8b6c,
        Ink.BLUE to 0x2a7dd5,
    )

// Rectangle in the native panel frame that is visible through the housing. The
// controller still receives the complete frame; image preparation composes into
// this visible area.
internal data class PixelBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    init {
        require(left >= 0 && top >= 0 && right > left && bottom > top)
    }

    val width get() = right - left

    val height get() = bottom - top
}

// Order in which a panel consumes consecutive packed pixels from the wire stream.
internal enum class PixelOrder {
    ROW_LEFT_TO_RIGHT,
    ROW_RIGHT_TO_LEFT,
    COLUMN_LEFT_TO_RIGHT,
}

internal enum class Profile(
    val label: String,
    val width: Int,
    val height: Int,
    val bitsPerPixel: Int,
    val destinationCount: Int,
    val pixelOrder: PixelOrder,
    val fallback: Map<Ink, Int>,
    private val appearanceRgb: Map<Ink, Int>,
    val visibleArea: PixelBounds,
) {
    SIX(
        "Hipoink Einky 1.54 inch (6 colors)",
        240,
        240,
        4,
        4,
        PixelOrder.ROW_RIGHT_TO_LEFT,
        sixInkWireCodes,
        sixInkAppearance,
        PixelBounds(0, 0, 240, 240),
    ),

    // Hipoink Einky 3S (type A). A0 carries the big-endian dimensions 400 and 304;
    // the type byte is 0x60 and D1/E0 use the same six-color format as SIX. The panel
    // consumes vertical columns from left to right, top to bottom within each column.
    // Keep this a separate profile so square and rectangular galleries cannot mix.
    EINKY_3S(
        "Hipoink Einky 3S (6 colors)",
        304,
        400,
        4,
        4,
        PixelOrder.COLUMN_LEFT_TO_RIGHT,
        sixInkWireCodes,
        sixInkAppearance,
        // Visible artwork bounds of the Einky 3S frame: x=6..297, y=6..393 (292 x 388).
        PixelBounds(6, 6, 298, 394),
    ),

    // OpenDisplay/epaper-dithering, bwry16_measured.json (2.9-inch GDEY029F51H).
    // Approximate ink swatches from a photograph, converted from panel-white-relative D65 Lab.
    FOUR(
        "Hipoink Einky 1.54 inch (4 colors)",
        200,
        200,
        2,
        1,
        PixelOrder.ROW_RIGHT_TO_LEFT,
        mapOf(
            Ink.BLACK to 0,
            Ink.WHITE to 1,
            Ink.YELLOW to 2,
            Ink.RED to 3,
        ),
        mapOf(
            Ink.BLACK to 0x231416,
            Ink.WHITE to 0xffffff,
            Ink.YELLOW to 0xffdb1f,
            Ink.RED to 0xe04e4a,
        ),
        PixelBounds(0, 0, 200, 200),
    ),
    ;

    val pixelCount get() = width * height

    val aspect: Double get() = visibleArea.width.toDouble() / visibleArea.height

    val isSixColor get() = bitsPerPixel == 4

    fun argb(ink: Ink) = appearanceRgb.getValue(ink) or 0xff000000.toInt()
}

internal enum class Compression { SUPPORTED, UNSUPPORTED, UNKNOWN }

internal data class Keychain(
    val tlvs: Map<Int, ByteArray>,
    val profile: Profile?,
    val assessment: String,
    val compression: Compression,
    val palette: Map<Ink, Int>?,
    val paletteError: String? = null,
)

internal class ProtocolError(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

internal object Identification {
    val request get() = bytes(0x00, 0xd1, 0x00, 0x00, 0x00)
    private val vendor = bytes(0x20, 0x1e, 0xa0, 0x01)
    private val six = bytes(0xf0, 0x07, 0x60, 0x00, 0xf0, 0x00, 0xf0)
    private val einky3s = bytes(0xf0, 0x07, 0x60, 0x01, 0x90, 0x01, 0x30)
    private val four = bytes(0xf0, 0x07, 0x40, 0x00, 0xc8, 0x00, 0xc8)
    private val fourReportedAsTwo = bytes(0xf0, 0x07, 0x20, 0x01, 0x90, 0x00, 0xc8)
    private val verifiedFourD1 = bytes(1, 0x10, 0, 0, 0, 0, 0)

    fun hasVerifiedFourColorLayout(keychain: Keychain): Boolean =
        keychain.profile == Profile.FOUR &&
            keychain.tlvs[0xa0].contentEquals(fourReportedAsTwo) &&
            keychain.tlvs[0xd1].contentEquals(verifiedFourD1) &&
            0xe0 !in keychain.tlvs

    fun read(response: ByteArray): Keychain {
        if (response.size < 2) throw ProtocolError("Get Config Info returned no complete status word.")
        val end = response.size - 2
        val status = response.copyOfRange(end, response.size)
        if (!status.contentEquals(bytes(0x90, 0))) {
            throw ProtocolError("Get Config Info failed (status ${status.hex()}).")
        }
        val tlvs = mutableMapOf<Int, ByteArray>()
        var offset = 0
        while (offset < end) {
            if (end - offset < 2) throw ProtocolError("Incomplete configuration TLV header.")
            val tag = response[offset++].unsigned()
            val length = response[offset++].unsigned()
            if (length > end - offset) throw ProtocolError("Truncated TLV %02X.".format(tag))
            if (tag in tlvs) throw ProtocolError("Duplicate TLV %02X.".format(tag))
            tlvs[tag] = response.copyOfRange(offset, offset + length)
            offset += length
        }

        val a0 = tlvs[0xa0]
        val d1 = tlvs[0xd1]
        val capability =
            when (d1?.firstOrNull()?.unsigned()) {
                0 -> Compression.UNSUPPORTED
                1 -> Compression.SUPPORTED
                else -> Compression.UNKNOWN
            }
        val prefix = d1?.take(2)?.toByteArray()
        val profile: Profile
        when {
            !tlvs[0xc0].contentEquals(vendor) ->
                return Keychain(tlvs, null, "Unsupported C0 vendor value.", capability, null)
            a0.contentEquals(six) && prefix.contentEquals(bytes(1, 0x20)) -> profile = Profile.SIX
            a0.contentEquals(einky3s) && prefix.contentEquals(bytes(1, 0x20)) -> profile = Profile.EINKY_3S
            (a0.contentEquals(four) || a0.contentEquals(fourReportedAsTwo)) &&
                prefix.contentEquals(bytes(1, 0x10)) -> profile = Profile.FOUR
            else -> return Keychain(tlvs, null, "Unrecognized A0 and D1 combination.", capability, null)
        }
        return try {
            Keychain(tlvs, profile, profile.label, capability, resolvePalette(profile, tlvs[0xe0]))
        } catch (e: IllegalArgumentException) {
            Keychain(tlvs, profile, profile.label, capability, null, e.message)
        }
    }

    private fun resolvePalette(
        profile: Profile,
        table: ByteArray?,
    ): Map<Ink, Int> {
        if (table == null) return profile.fallback
        require(profile.isSixColor) { "The four-color E0 format has yet to be verified." }
        require(table.size >= 2 && table[0].unsigned() == 0x46 && table[1].unsigned() == 0xe0) {
            "Unsupported E0 header. Expected 46 E0."
        }
        require(table.size == 2 + 2 * (table[0].unsigned() and 0x0f)) { "Invalid E0 table length." }
        val codes = mutableMapOf<Ink, Int>()
        for (index in 2 until table.size step 2) {
            val id = table[index].unsigned()
            val ink = requireNotNull(Ink.entries.find { it.id == id }) { "Unknown E0 logical color ID %02X.".format(id) }
            val code = table[index + 1].unsigned() and 0x0f
            require(ink !in codes) { "Duplicate E0 logical color ${ink.name}." }
            require(code !in codes.values) { "Duplicate E0 pixel code %X.".format(code) }
            codes[ink] = code
        }
        require(Ink.WHITE in codes) { "E0 is missing white." }
        require(codes.keys == profile.fallback.keys) { "E0 colors are incompatible with the profile." }
        return codes
    }
}
