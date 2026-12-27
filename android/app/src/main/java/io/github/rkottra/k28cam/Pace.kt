package io.github.rkottra.k28cam

import kotlin.math.abs

/** Az élőkép időzítése. Minden idő mikroszekundum. A legkorábban érkező képekhez igazodik, a többi ahhoz képest késik. */
class Pace(private val delay: Long = 100_000) {
    private var offset = 0L
    private var frames = 0
    private var firstAt = 0L
    private var lastAt = 0L
    private var lastTime = 0L
    private var longestWait = 0L
    private var longestStep = 0L

    /** Mikor látszódjon a kép, amelyet a kamera [time] időpontban vett fel, és [at] időpontban érkezett meg. */
    fun dueAt(time: Long, at: Long): Long {
        val current = at - time
        // Az első képnél, illetve ha a kamera órája ugrott vagy áll, újrakezdi.
        if (frames == 0 || abs(current - offset) > RESTART) offset = current
        offset = if (current < offset) current else offset + (current - offset) / 200
        if (frames++ == 0) {
            firstAt = at
        } else {
            longestWait = maxOf(longestWait, at - lastAt)
            longestStep = maxOf(longestStep, time - lastTime)
        }
        lastAt = at
        lastTime = time
        return time + offset + delay
    }

    /** A hibajelentéshez. A hosszú szünet a wifire, a kamera óráján mért nagy lépés kimaradt képre utal. */
    fun summary(): String {
        val rate = if (frames < 2 || lastAt <= firstAt) 0.0 else (frames - 1) * 1e6 / (lastAt - firstAt)
        return "$frames kép, %.1f/mp, leghosszabb szünet ${longestWait / 1000} ms, leghosszabb lépés ${longestStep / 1000} ms".format(rate)
    }

    private companion object {
        const val RESTART = 1_000_000L
    }
}
