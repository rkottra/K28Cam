package io.github.rkottra.k28cam.core

/*
 * A TUTK-csomagok keverése. Az eljárás a go2rtc projekt nyilvános leírását követi:
 * https://github.com/AlexxIT/go2rtc/tree/master/pkg/tutk
 * Copyright (c) 2022 Alexey Khit, MIT licenc. Lásd: THIRD_PARTY.md.
 */
internal object TutkCodec {
    private val KEY = "Charlie is the designer of P2P!!".toByteArray()

    // A kimenet i. bájtja a bemenet ORDER[i]. bájtja.
    private val ORDER = mapOf(
        2 to intArrayOf(1, 0),
        4 to intArrayOf(2, 3, 0, 1),
        8 to intArrayOf(7, 4, 3, 2, 1, 6, 5, 0),
        16 to intArrayOf(11, 9, 8, 15, 13, 10, 12, 14, 2, 1, 5, 0, 6, 4, 7, 3),
    )

    fun encode(data: ByteArray): ByteArray {
        val out = ByteArray(data.size)
        var at = 0
        while (data.size - at >= 16) {
            val block = data.copyOfRange(at, at + 16)
            rotate(block) { -it - 1 }
            mix(block)
            val swapped = swap(block)
            rotate(swapped) { -it - 3 }
            swapped.copyInto(out, at)
            at += 16
        }
        val rest = data.copyOfRange(at, data.size)
        mix(rest)
        swap(rest).copyInto(out, at)
        return out
    }

    fun decode(data: ByteArray): ByteArray {
        val out = ByteArray(data.size)
        var at = 0
        while (data.size - at >= 16) {
            val block = data.copyOfRange(at, at + 16)
            rotate(block) { it + 3 }
            val swapped = swap(block)
            mix(swapped)
            rotate(swapped) { it + 1 }
            swapped.copyInto(out, at)
            at += 16
        }
        val rest = swap(data.copyOfRange(at, data.size))
        mix(rest)
        rest.copyInto(out, at)
        return out
    }

    private fun mix(block: ByteArray) {
        for (i in block.indices) block[i] = (block[i].toInt() xor KEY[i].toInt()).toByte()
    }

    private fun swap(block: ByteArray): ByteArray {
        val order = ORDER[block.size] ?: return block
        return ByteArray(block.size) { block[order[it]] }
    }

    private inline fun rotate(block: ByteArray, bits: (Int) -> Int) {
        for (i in 0 until 16 step 4) block.putIntLe(i, block.intLe(i).rotateLeft(bits(i)))
    }
}

internal fun ByteArray.intLe(at: Int): Int =
    (this[at].toInt() and 0xff) or ((this[at + 1].toInt() and 0xff) shl 8) or
        ((this[at + 2].toInt() and 0xff) shl 16) or ((this[at + 3].toInt() and 0xff) shl 24)

internal fun ByteArray.shortLe(at: Int): Int = (this[at].toInt() and 0xff) or ((this[at + 1].toInt() and 0xff) shl 8)

internal fun ByteArray.putIntLe(at: Int, value: Int) {
    putShortLe(at, value)
    putShortLe(at + 2, value ushr 16)
}

internal fun ByteArray.putShortLe(at: Int, value: Int) {
    this[at] = value.toByte()
    this[at + 1] = (value ushr 8).toByte()
}

internal fun ByteArray.putBytes(at: Int, vararg values: Int) {
    values.forEachIndexed { i, value -> this[at + i] = value.toByte() }
}
