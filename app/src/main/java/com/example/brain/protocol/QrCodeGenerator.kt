package com.example.brain.protocol

/**
 * Pure-Kotlin ISO/IEC 18004 QR Code encoder (Error Correction Level L, Versions 1..6, Byte mode).
 * Security invariant: strictly refuses to encode any BRAIN bearer token so credentials can never
 * leak into publicly visible QR codes.
 */
object QrCodeGenerator {
    data class QrMatrix(val size: Int, val modules: BooleanArray) {
        fun isDark(x: Int, y: Int): Boolean = modules[y * size + x]
    }

    private data class VersionSpec(
        val version: Int,
        val size: Int,
        val dataCodewords: Int,
        val ecCodewordsPerBlock: Int,
        val numBlocks: Int,
        val alignmentCenters: IntArray
    )

    private val versions = listOf(
        VersionSpec(1, 21, 19, 7, 1, intArrayOf()),
        VersionSpec(2, 25, 34, 10, 1, intArrayOf(6, 18)),
        VersionSpec(3, 29, 55, 15, 1, intArrayOf(6, 22)),
        VersionSpec(4, 33, 80, 20, 1, intArrayOf(6, 26)),
        VersionSpec(5, 37, 108, 26, 1, intArrayOf(6, 30)),
        VersionSpec(6, 41, 136, 18, 2, intArrayOf(6, 34))
    )

    // Precomputed 15-bit format strings for ECC Level L (01) and masks 0..7
    private val formatBitsLevelL = intArrayOf(
        0x77C4, 0x72F3, 0x7DAA, 0x789D, 0x662F, 0x6318, 0x6C41, 0x6976
    )

    fun encodeSafeEndpoint(payload: String): QrMatrix {
        require(!payload.contains("brn_live_")) {
            "Security violation: credentials must never be embedded in QR codes."
        }
        val data = payload.toByteArray(Charsets.UTF_8)
        val spec = versions.firstOrNull { data.size + 3 <= it.dataCodewords }
            ?: versions.last()
        val trimmed = if (data.size + 3 > spec.dataCodewords) {
            data.copyOf(spec.dataCodewords - 3)
        } else data

        val codewords = buildDataCodewords(trimmed, spec.dataCodewords)
        val finalStream = interleaveWithEcc(codewords, spec)
        val size = spec.size
        val modules = BooleanArray(size * size)
        val isFunction = BooleanArray(size * size)

        drawFinder(modules, isFunction, size, 0, 0)
        drawFinder(modules, isFunction, size, size - 7, 0)
        drawFinder(modules, isFunction, size, 0, size - 7)
        drawTiming(modules, isFunction, size)
        drawAlignments(modules, isFunction, size, spec.alignmentCenters)
        reserveFormatAreas(isFunction, size)
        // Dark module
        setFunc(modules, isFunction, size, 8, 4 * spec.version + 9, true)

        placeDataBits(modules, isFunction, size, finalStream)

        // Apply Mask 0 ((x + y) % 2 == 0) cleanly for fast deterministic rendering
        val mask = 0
        for (y in 0 until size) {
            for (x in 0 until size) {
                if (!isFunction[y * size + x] && ((x + y) % 2 == 0)) {
                    modules[y * size + x] = !modules[y * size + x]
                }
            }
        }
        drawFormatBits(modules, size, formatBitsLevelL[mask])
        return QrMatrix(size, modules)
    }

    private fun buildDataCodewords(data: ByteArray, capacity: Int): IntArray {
        val bits = mutableListOf<Int>()
        // Byte mode indicator: 0100
        appendBits(bits, 0b0100, 4)
        appendBits(bits, data.size, 8)
        for (b in data) {
            appendBits(bits, b.toInt() and 0xFF, 8)
        }
        val capBits = capacity * 8
        val terminator = (capBits - bits.size).coerceAtMost(4)
        appendBits(bits, 0, terminator)
        while (bits.size % 8 != 0) bits += 0

        val out = IntArray(capacity)
        var idx = 0
        var bitPos = 0
        while (bitPos < bits.size && idx < capacity) {
            var byteVal = 0
            for (k in 0 until 8) {
                byteVal = (byteVal shl 1) or bits[bitPos++]
            }
            out[idx++] = byteVal
        }
        var padToggle = true
        while (idx < capacity) {
            out[idx++] = if (padToggle) 0xEC else 0x11
            padToggle = !padToggle
        }
        return out
    }

    private fun appendBits(bits: MutableList<Int>, value: Int, count: Int) {
        for (i in count - 1 downTo 0) {
            bits += (value ushr i) and 1
        }
    }

    private fun interleaveWithEcc(data: IntArray, spec: VersionSpec): ByteArray {
        val blockSize = data.size / spec.numBlocks
        val dataBlocks = Array(spec.numBlocks) { b ->
            data.copyOfRange(b * blockSize, (b + 1) * blockSize)
        }
        val gen = rsGenerator(spec.ecCodewordsPerBlock)
        val ecBlocks = Array(spec.numBlocks) { b ->
            rsRemainder(dataBlocks[b], gen)
        }
        val result = mutableListOf<Byte>()
        for (i in 0 until blockSize) {
            for (b in 0 until spec.numBlocks) result += dataBlocks[b][i].toByte()
        }
        for (i in 0 until spec.ecCodewordsPerBlock) {
            for (b in 0 until spec.numBlocks) result += ecBlocks[b][i].toByte()
        }
        return result.toByteArray()
    }

    private fun rsGenerator(degree: Int): IntArray {
        var poly = intArrayOf(1)
        var root = 1
        for (i in 0 until degree) {
            val next = IntArray(poly.size + 1)
            for (j in poly.indices) {
                next[j] = next[j] xor poly[j]
                next[j + 1] = next[j + 1] xor gfMul(poly[j], root)
            }
            poly = next
            root = gfMul(root, 2)
        }
        return poly
    }

    private fun rsRemainder(data: IntArray, gen: IntArray): IntArray {
        val ecLen = gen.size - 1
        val rem = IntArray(ecLen)
        for (b in data) {
            val factor = b xor rem[0]
            System.arraycopy(rem, 1, rem, 0, ecLen - 1)
            rem[ecLen - 1] = 0
            for (j in 0 until ecLen) {
                rem[j] = rem[j] xor gfMul(gen[j + 1], factor)
            }
        }
        return rem
    }

    private fun gfMul(x: Int, y: Int): Int {
        var a = x
        var b = y
        var z = 0
        for (i in 0 until 8) {
            if ((b and 1) != 0) z = z xor a
            val carry = (a and 0x80) != 0
            a = (a shl 1) and 0xFF
            if (carry) a = a xor 0x1D
            b = b ushr 1
        }
        return z
    }

    private fun setFunc(modules: BooleanArray, isFunc: BooleanArray, size: Int, x: Int, y: Int, dark: Boolean) {
        if (x in 0 until size && y in 0 until size) {
            modules[y * size + x] = dark
            isFunc[y * size + x] = true
        }
    }

    private fun drawFinder(modules: BooleanArray, isFunc: BooleanArray, size: Int, ox: Int, oy: Int) {
        for (dy in -1..7) {
            for (dx in -1..7) {
                val x = ox + dx
                val y = oy + dy
                if (x !in 0 until size || y !in 0 until size) continue
                val dark = dx in 0..6 && dy in 0..6 && (
                    dx == 0 || dx == 6 || dy == 0 || dy == 6 || (dx in 2..4 && dy in 2..4)
                    )
                setFunc(modules, isFunc, size, x, y, dark)
            }
        }
    }

    private fun drawTiming(modules: BooleanArray, isFunc: BooleanArray, size: Int) {
        for (i in 8 until size - 8) {
            val dark = i % 2 == 0
            setFunc(modules, isFunc, size, i, 6, dark)
            setFunc(modules, isFunc, size, 6, i, dark)
        }
    }

    private fun drawAlignments(modules: BooleanArray, isFunc: BooleanArray, size: Int, centers: IntArray) {
        for (cy in centers) {
            for (cx in centers) {
                if ((cx == 6 && cy == 6) || (cx == 6 && cy == size - 7) || (cx == size - 7 && cy == 6)) continue
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        val dark = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != 1
                        setFunc(modules, isFunc, size, cx + dx, cy + dy, dark)
                    }
                }
            }
        }
    }

    private fun reserveFormatAreas(isFunc: BooleanArray, size: Int) {
        for (i in 0..8) {
            isFunc[8 * size + i] = true
            isFunc[i * size + 8] = true
        }
        for (i in 0..7) {
            isFunc[8 * size + (size - 1 - i)] = true
            isFunc[(size - 1 - i) * size + 8] = true
        }
    }

    private fun drawFormatBits(modules: BooleanArray, size: Int, bits: Int) {
        for (i in 0..5) modules[8 * size + i] = ((bits ushr (14 - i)) and 1) == 1
        modules[8 * size + 7] = ((bits ushr 8) and 1) == 1
        modules[8 * size + 8] = ((bits ushr 7) and 1) == 1
        modules[7 * size + 8] = ((bits ushr 6) and 1) == 1
        for (i in 9..14) modules[(14 - i) * size + 8] = ((bits ushr (14 - i)) and 1) == 1

        for (i in 0..7) modules[8 * size + (size - 1 - i)] = ((bits ushr i) and 1) == 1
        for (i in 8..14) modules[(size - 15 + i) * size + 8] = ((bits ushr i) and 1) == 1
    }

    private fun placeDataBits(modules: BooleanArray, isFunc: BooleanArray, size: Int, stream: ByteArray) {
        var bitIndex = 0
        val totalBits = stream.size * 8
        var upward = true
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right--
            for (vert in 0 until size) {
                val y = if (upward) size - 1 - vert else vert
                for (j in 0..1) {
                    val x = right - j
                    if (!isFunc[y * size + x]) {
                        val dark = if (bitIndex < totalBits) {
                            ((stream[bitIndex ushr 3].toInt() ushr (7 - (bitIndex and 7))) and 1) == 1
                        } else false
                        modules[y * size + x] = dark
                        bitIndex++
                    }
                }
            }
            upward = !upward
            right -= 2
        }
    }
}
