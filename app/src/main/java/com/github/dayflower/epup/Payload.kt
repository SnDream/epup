package com.github.dayflower.epup

import java.io.ByteArrayOutputStream

internal enum class LzoPolicy(
    val label: String,
) {
    WHEN_SMALLER("Compress when smaller"),
    LITERAL("Always use literal-only LZO1X"),
}

internal enum class FourColorOrientation { HIPOINK, GOOD_DISPLAY }

internal object PanelEncoding {
    // Each panel consumes the packed stream in its own native order:
    // - SIX scans rows from top to bottom, each row from right to left.
    // - EINKY_3S consumes vertical columns from left to right, top to bottom within
    //   each column. Two nibbles in one byte are adjacent rows, top pixel first.
    // - FOUR follows the supplied reference orientation.
    // In every case the first pixel in a byte occupies the high bits, and each frame
    // is split into consecutive destinations of equal size (not separate color planes).
    fun encode(
        image: PreparedImage,
        codes: Map<Ink, Int>,
        orientation: FourColorOrientation = FourColorOrientation.HIPOINK,
    ): List<ByteArray> {
        val profile = image.profile
        require(codes.keys.containsAll(image.colors)) { "The destination palette cannot represent the image." }
        val width = profile.width
        val height = profile.height
        val bits = profile.bitsPerPixel
        val pixelsPerByte = 8 / bits
        require(width % pixelsPerByte == 0) { "The panel width must contain a whole number of packed bytes." }
        require(height % pixelsPerByte == 0) { "The panel height must contain a whole number of packed bytes." }
        require(profile.pixelCount * bits % 8 == 0) { "The frame must contain a whole number of bytes." }
        val order =
            if (!profile.isSixColor && orientation == FourColorOrientation.GOOD_DISPLAY) {
                PixelOrder.ROW_LEFT_TO_RIGHT
            } else {
                profile.pixelOrder
            }
        val frame = ByteArray(profile.pixelCount * bits / 8)
        val indexed = image.pixels.map { codes.getValue(it).also { code -> require(code in 0 until (1 shl bits)) } }
        var output = 0
        var packed = 0
        for (position in 0 until profile.pixelCount) {
            val index =
                when (order) {
                    PixelOrder.ROW_LEFT_TO_RIGHT -> position
                    PixelOrder.ROW_RIGHT_TO_LEFT -> {
                        val line = position / width
                        val pixel = position % width
                        line * width + width - 1 - pixel
                    }
                    PixelOrder.COLUMN_LEFT_TO_RIGHT -> {
                        val column = position / height
                        val row = position % height
                        row * width + column
                    }
                }
            packed = (packed shl bits) or indexed[index]
            if ((position + 1) % pixelsPerByte == 0) {
                frame[output++] = packed.toByte()
                packed = 0
            }
        }
        require(output == frame.size)
        require(profile.destinationCount > 0 && frame.size % profile.destinationCount == 0) {
            "The frame must split evenly between the destination regions."
        }
        val destinationSize = frame.size / profile.destinationCount
        return (frame.indices step destinationSize).map { frame.copyOfRange(it, it + destinationSize) }
    }
}

internal object Lzo1x {
    private data class Match(
        val start: Int,
        val length: Int,
        val distance: Int,
    )

    fun literal(input: ByteArray): ByteArray {
        require(input.size in 1..2000)
        return ByteArrayOutputStream()
            .apply {
                writeLiterals(input, 0, input.size, first = true)
                write(bytes(0x11, 0, 0))
            }.toByteArray()
    }

    fun compress(input: ByteArray): ByteArray {
        require(input.size in 1..2000)
        val matches = mutableListOf<Match>()
        val previous = HashMap<Int, Int>()
        var position = 0
        while (position + 3 < input.size) {
            val start = previous.put(key(input, position), position)
            var length = 0
            if (start != null) {
                while (position + length < input.size && input[start + length] == input[position + length]) {
                    length++
                }
            }
            if (start != null && length >= 4) {
                matches += Match(position, length, position - start)
                val end = position + length
                for (index in position + 1 until minOf(end, input.size - 3)) previous[key(input, index)] = index
                position = end
            } else {
                position++
            }
        }
        if (matches.isEmpty()) return literal(input)

        return ByteArrayOutputStream()
            .apply {
                writeLiterals(input, 0, matches.first().start, first = true)
                matches.forEachIndexed { index, match ->
                    val end = match.start + match.length
                    val next = matches.getOrNull(index + 1)?.start ?: input.size
                    val gap = next - end
                    // M3 stores the match length, offset, and up to three following literals.
                    val length = match.length - 2
                    if (length <= 31) {
                        write(32 or length)
                    } else {
                        write(32)
                        writeExtendedLength(length - 31)
                    }
                    val offset = (match.distance - 1) shl 2
                    write(offset or if (gap <= 3) gap else 0)
                    write(offset ushr 8)
                    writeLiterals(input, end, gap, first = false)
                }
                write(bytes(0x11, 0, 0))
            }.toByteArray()
    }

    private fun key(
        data: ByteArray,
        at: Int,
    ) = (data[at].unsigned() shl 16) or (data[at + 1].unsigned() shl 8) or data[at + 2].unsigned()

    private fun ByteArrayOutputStream.writeLiterals(
        data: ByteArray,
        start: Int,
        count: Int,
        first: Boolean,
    ) {
        when {
            first && count <= 238 -> write(17 + count)
            count > 18 -> {
                write(0)
                writeExtendedLength(count - 18)
            }
            count >= 4 -> write(count - 3)
        }
        write(data, start, count)
    }

    private fun ByteArrayOutputStream.writeExtendedLength(length: Int) {
        var remaining = length
        while (remaining > 255) {
            write(0)
            remaining -= 255
        }
        write(remaining)
    }
}

internal class D3Payload(
    val commands: List<ByteArray>,
    val compressed: Boolean,
) {
    val byteCount = commands.sumOf { it.size }
    val largestCommand = commands.maxOf { it.size }
}

internal object D3 {
    fun build(
        destinations: List<ByteArray>,
        policy: LzoPolicy,
        compressor: (ByteArray) -> ByteArray = Lzo1x::compress,
    ): D3Payload {
        val literal = D3Payload(fragment(destinations, Lzo1x::literal), compressed = false)
        if (policy == LzoPolicy.LITERAL) return literal
        val compressed = D3Payload(fragment(destinations, compressor), compressed = true)
        return if (compressed.byteCount < literal.byteCount) compressed else literal
    }

    private fun fragment(
        destinations: List<ByteArray>,
        encode: (ByteArray) -> ByteArray,
    ): List<ByteArray> =
        buildList {
            destinations.forEachIndexed { destination, data ->
                for ((block, offset) in (data.indices step 2000).withIndex()) {
                    val stream = encode(data.copyOfRange(offset, minOf(offset + 2000, data.size)))
                    for ((fragment, start) in (stream.indices step 250).withIndex()) {
                        val end = minOf(start + 250, stream.size)
                        val last = if (end == stream.size) 1 else 0
                        add(
                            bytes(0xf0, 0xd3, destination, last, end - start + 2, block, fragment) +
                                stream.copyOfRange(start, end),
                        )
                    }
                }
            }
        }
}
