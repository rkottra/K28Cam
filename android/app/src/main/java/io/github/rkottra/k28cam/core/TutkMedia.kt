package io.github.rkottra.k28cam.core

import java.io.ByteArrayOutputStream

/*
 * A képkockák összerakása a go2rtc projekt nyilvános megvalósítását követi, MIT licenc. Lásd: THIRD_PARTY.md.
 */

/** Egy teljes képkocka. Az [info] a TUTK leíró fejléce, a [data] a tömörített kép. */
class TutkFrame(val info: ByteArray, val data: ByteArray) {
    val codec: Int get() = if (info.size < 2) -1 else info.shortLe(0)
    val isKey: Boolean get() = info.size > 2 && info[2].toInt() == 1

    /** A kamera órája a felvétel pillanatában. A K28 milliomod, más kiadások ezredmásodpercben adják meg. */
    val time: Long get() = if (info.size < 16) 0 else info.intLe(12).toLong() and 0xffffffffL

    companion object {
        const val H264 = 78
        const val H265 = 80
    }
}

/** A több csomagban érkező képkockákat rakja össze. A hiányos képkockát eldobja. */
internal class TutkMedia {
    private val buffer = ByteArrayOutputStream()
    private var frame = -1
    private var nextChunk = 0

    // Az új protokollban a csomagok sorszámozottak. A nyugta megadja, meddig hiánytalan a sor, meddig jutott, és mi hiányzik.
    private val early = HashMap<Int, ByteArray>()
    private var expected = -1
    private var newest = NOTHING
    private var gapSince = 0L

    /** Az utolsó csomag, ameddig semmi sem hiányzik. */
    val completeUntil: Int get() = if (expected < 0) newest else (expected - 1) and 0xffff
    val newestChunk: Int get() = newest
    var lostFrames = 0
        private set

    /** Pótlás után mégis megérkezett csomagok. */
    var recovered = 0
        private set

    /** Más üzenet is viheti tovább a nyugtázandó sorszámot. */
    fun seen(number: Int) {
        if (expected < 0) newest = number
    }

    /** A hiányzó csomagok, a legrégebbivel kezdve. A kamera ezeket küldi újra. */
    fun missing(): List<Int> {
        if (expected < 0 || early.isEmpty()) return emptyList()
        return generateSequence(expected) { (it + 1) and 0xffff }.takeWhile { it != newest }.filter { it !in early }.take(MAX_MISSING).toList()
    }

    fun classic(body: ByteArray): TutkFrame? {
        val infoSize = body.shortLe(14)
        if (body[1].toInt() == 4) {
            if (body.size < 24 + infoSize) return null
            return TutkFrame(body.copyOfRange(24, 24 + infoSize), body.copyOfRange(24 + infoSize, body.size))
        }
        val number = body.shortLe(4)
        val chunk = body.shortLe(12)
        val dataSize = body.intLe(8)
        if (dataSize < 0 || dataSize > MAX_FRAME) return null
        if (chunk == 0) {
            buffer.reset()
            frame = number
            nextChunk = 0
        } else if (number != frame || chunk != nextChunk) {
            frame = -1
            return null
        }
        buffer.write(body, 24, body.size - 24)
        nextChunk++
        val total = dataSize + infoSize
        if (buffer.size() < total) return null
        frame = -1
        if (buffer.size() != total) return null
        val all = buffer.toByteArray()
        return TutkFrame(all.copyOfRange(dataSize, total), all.copyOf(dataSize))
    }

    /** A csomagokat sorba rendezi. Az [onFrameEnd] minden képkocka végén meghívódik, hiányosnál nullal. */
    fun modern(body: ByteArray, now: Long, onFrameEnd: (TutkFrame?) -> Unit) {
        val number = chunkNumber(body) ?: return
        // Az első csomag elveszhetett, ilyenkor azt is kérjük.
        if (expected < 0) expected = if (number < FIRST) 0 else number
        if (((number - expected) and 0xffff) >= 0x8000 || number in early) return // ismétlés
        if (newest == NOTHING || early.isEmpty() || ((number - newest) and 0xffff) < 0x8000) newest = number else recovered++
        if (number != expected && early.isEmpty()) gapSince = now
        early[number] = body
        // Ami eddig nem jött meg, arra már nem érdemes várni.
        if (number != expected && (now - gapSince > PATIENCE_MS || early.size > MAX_EARLY)) {
            while (expected !in early) expected = (expected + 1) and 0xffff
        }
        while (true) {
            val next = early.remove(expected) ?: break
            chunk(next, expected) { frame ->
                if (frame == null) lostFrames++
                onFrameEnd(frame)
            }
            expected = (expected + 1) and 0xffff
            gapSince = now
        }
    }

    private fun headerOf(body: ByteArray) = if (body[1].toInt() and 0b1000 == 0) 8 else 16

    private fun chunkNumber(body: ByteArray): Int? {
        val at = headerOf(body)
        return if (body.size < at + 20) null else body.shortLe(at + 2)
    }

    private fun chunk(body: ByteArray, number: Int, onFrameEnd: (TutkFrame?) -> Unit) {
        val at = headerOf(body)
        val isLast = body[1].toInt() and 1 != 0
        if (body.shortLe(at + 6) == 0 || body.shortLe(at + 4) == 1) {
            buffer.reset()
            nextChunk = number
        }
        if (number != nextChunk || buffer.size() > MAX_FRAME) {
            // Elveszett csomag: a képkocka hátralévő részét kihagyjuk.
            nextChunk = -1
            if (isLast) onFrameEnd(null)
            return
        }
        buffer.write(body, at + 20, body.size - at - 20)
        nextChunk = (number + 1) and 0xffff
        if (!isLast) return
        val all = buffer.toByteArray()
        // A K28 16 bájtos leírót küld, más kiadások 32 bájtosat. A kodek jele dönti el, melyik van a végén.
        val dataSize = all.size - if (codecAt(all, LONG_INFO) !in CODECS && codecAt(all, SHORT_INFO) in CODECS) SHORT_INFO else LONG_INFO
        onFrameEnd(if (dataSize <= 0) null else TutkFrame(all.copyOfRange(dataSize, all.size), all.copyOf(dataSize)))
    }

    private companion object {
        const val MAX_FRAME = 8 * 1024 * 1024
        const val NOTHING = 0xffff
        const val FIRST = 64
        const val PATIENCE_MS = 300L
        const val MAX_EARLY = 1_000
        const val MAX_MISSING = 200
        const val LONG_INFO = 32
        const val SHORT_INFO = 16
        val CODECS = setOf(TutkFrame.H264, TutkFrame.H265)

        fun codecAt(data: ByteArray, fromEnd: Int): Int = if (data.size < fromEnd) -1 else data.shortLe(data.size - fromEnd)
    }
}
