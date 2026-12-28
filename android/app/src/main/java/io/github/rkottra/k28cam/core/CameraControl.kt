package io.github.rkottra.k28cam.core

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class CameraMode(val code: Int, val isPhoto: Boolean, val canStop: Boolean) {
    VIDEO(0, false, true), SLOW_MOTION(1, false, true), LOOP(2, false, true), TIME_LAPSE(3, false, true),
    PHOTO(4, true, false), AUTO_PHOTO(5, true, true), BURST(6, true, false), TIMER(7, true, false),
}

enum class CardState { OK, UNFORMATTED, ERROR, WRONG_FORMAT, SLEEPING, MISSING, FORMATTING, UNKNOWN }

data class ControlState(
    /** Megjött az első értelmezhető állapotjelentés. Addig semmit sem lehet indítani. */
    val ready: Boolean = false,
    /** Null, ha a kamera nem felvételi módban van, például a menüjében. */
    val mode: CameraMode? = null,
    val battery: Int? = null,
    val charging: Boolean = false,
    val card: CardState? = null,
    val freeMb: Int = 0,
    val totalMb: Int = 0,
    val photosLeft: Int? = null,
    val running: Boolean = false,
    /** Felvételnél az eltelt, időzítésnél a hátralévő idő. */
    val seconds: Int? = null,
    /** Parancs után a kamera válaszára vár. */
    val busy: Boolean = false,
    /** Módonként a kiolvasott beállítások: sorszám és érték. A [CameraControl.SYSTEM_MODE] a kamera általános beállításai. */
    val settings: Map<Int, Map<Int, Int>> = emptyMap(),
    /** Az elkészült felvételek száma a csatlakozás óta. */
    val finished: Int = 0,
) {
    val hasSpace: Boolean get() = totalMb > 0 && freeMb > 100
    val canPress: Boolean get() = ready && !busy && mode != null && if (running) mode.canStop else hasSpace
}

/**
 * A kamera távvezérlése. A [links] az üzenetek lehetséges útjai: sorban próbálja őket, és az elsőt használja, amelyik él.
 * Csak az itt felsorolt parancsokat tudja elküldeni: formázás, törlés, gyári visszaállítás és wifi-átnevezés
 * szándékosan nincs köztük. Beállítást csak a [SettingNames.EDITABLE] listájáról módosít.
 */
class CameraControl(
    private val links: List<ControlLink>,
    private val onState: (ControlState) -> Unit,
    private val onRefused: (Problem) -> Unit = {},
) : AutoCloseable {

    private enum class Command(val request: Int, val reply: Int) {
        CARD(1607, 1608), MODE(1613, 1614), PHOTO(1632, 1633), RECORD(1634, 1635), STATUS(1636, 1637),
        MODE_SETTINGS(1617, 1618), SYSTEM_SETTINGS(1619, 1620), CHANGE_SETTING(1615, 1616),
    }

    private class Change(val mode: Int, val index: Int, val value: Int)

    private val lock = Any()
    private val started = System.nanoTime()

    @Volatile private var link: ControlLink? = null
    @Volatile private var closed = false
    private var state = ControlState()

    // Időpontok ezredmásodpercben, a [now] szerint. A 0 azt jelenti, hogy nincs ilyen teendő.
    private var busyUntil = 0L
    private var answered = true
    private var refreshAt = 0L
    private var requested = 0
    /** A kért módosítás, amíg a visszaolvasás meg nem erősíti. */
    private var change: Change? = null
    /** Leállítás után egy elkésett időjelzés ne mutasson újra futó felvételt. */
    private var quietUntil = 0L

    /** Csatlakozik, majd a [close] hívásáig vagy a kapcsolat végéig figyeli a kamerát. Háttérszálon kell hívni. */
    fun run() {
        try {
            val active = connect()
            send(Command.STATUS)
            send(Command.CARD, valueAt4(0))
            watch(active)
        } catch (e: IOException) {
            if (!closed) throw e as? CameraException ?: CameraException(Problem.INTERRUPTED, e.message ?: e.javaClass.simpleName, cause = e)
        } finally {
            close()
        }
    }

    override fun close() {
        closed = true
        link?.close()
    }

    /** Kioldó: fotót készít, vagy elindítja, illetve leállítja a felvételt. */
    fun press() {
        val current = synchronized(lock) { state }
        val mode = current.mode
        if (!current.canPress || mode == null) return
        val value = if (current.running) 0 else 1
        begin(value)
        send(if (mode.isPhoto) Command.PHOTO else Command.RECORD, valueAt4(value))
    }

    fun changeMode(mode: CameraMode) {
        val current = synchronized(lock) { state }
        if (!current.ready || current.busy || current.running || current.mode == mode) return
        begin(mode.code)
        send(Command.MODE, valueAt4(mode.code))
    }

    /** Kiolvassa egy mód vagy a [SYSTEM_MODE] beállításait. */
    fun readSettings(mode: Int) {
        val payload = ByteBuffer.allocate(36).order(ByteOrder.LITTLE_ENDIAN).putInt(0, mode).array()
        send(if (mode == SYSTEM_MODE) Command.SYSTEM_SETTINGS else Command.MODE_SETTINGS, payload)
    }

    /**
     * Módosít egy beállítást. A [mode] a felvételi mód vagy a [SYSTEM_MODE], az [index] a beállítás helye annak listájában.
     * A válasz után visszaolvassa az értékeket, így mindig az látszik, ami a kamerán tényleg be van állítva.
     */
    fun changeSetting(mode: Int, index: Int, key: String, value: Int) {
        require(key in SettingNames.EDITABLE && value >= 0) { key }
        val current = synchronized(lock) { state }
        if (!current.ready || current.busy || current.running) return
        synchronized(lock) { change = Change(mode, index, value) }
        begin(value)
        val payload = ByteBuffer.allocate(76).order(ByteOrder.LITTLE_ENDIAN).putInt(mode).putInt(value)
        send(Command.CHANGE_SETTING, payload.put(key.toByteArray()).array())
    }

    /** Az élőkép indítása és leállítása. A képkockák a kapcsolat saját útján érkeznek. */
    fun showLive(on: Boolean) {
        val active = link ?: throw IOException("closed")
        if (on) active.send(LIVE_PREPARE, ByteArray(2))
        active.send(if (on) LIVE_START else LIVE_STOP, ByteArray(8))
    }

    private fun begin(value: Int) {
        synchronized(lock) {
            requested = value
            answered = false
            busyUntil = now() + ANSWER_MS
        }
        update { it.copy(busy = true) }
    }

    // --- Kapcsolat ---

    private fun connect(): ControlLink {
        var failure: IOException? = null
        for (candidate in links) {
            link = candidate
            if (closed) throw IOException("closed")
            try {
                candidate.connect()
                return candidate
            } catch (e: IOException) {
                candidate.close()
                if (failure == null) failure = e
            }
        }
        throw failure ?: CameraException(Problem.PROFILE_INVALID, "options.control_protocols", "-")
    }

    private fun watch(active: ControlLink) {
        var polled = now()
        while (!closed) {
            active.receive()?.let(::handle)
            val time = now()
            // Felvétel közben a kamera magától jelzi az időt, a lekérdezés csak a leállítás útjában lenne.
            val (occupied, expired, refresh) = synchronized(lock) {
                Triple(state.busy || state.running, state.busy && time > busyUntil, refreshAt in 1..time)
            }
            if (expired) {
                val silent = synchronized(lock) { !answered }
                update { if (it.mode?.canStop == true) it.copy(busy = false) else it.copy(busy = false, running = false, seconds = null) }
                // Egy nem támogatott beállításra a kamera hallgathat, attól a kapcsolat még él.
                val dropped = synchronized(lock) { change.also { change = null } }
                if (dropped != null) {
                    onRefused(Problem.SETTING_REFUSED)
                    readSettings(dropped.mode)
                } else if (silent) {
                    throw CameraException(Problem.CONTROL_NO_ANSWER)
                }
            }
            if (refresh) {
                synchronized(lock) { refreshAt = 0 }
                send(Command.STATUS)
                send(Command.CARD, valueAt4(0))
                polled = time
            } else if (!occupied && time - polled > POLL_MS) {
                send(Command.STATUS)
                polled = time
            }
        }
    }

    private fun send(command: Command, payload: ByteArray = ByteArray(0)) {
        val active = link ?: throw IOException("closed")
        active.send(command.request, payload)
    }

    // --- Válaszok ---

    private fun handle(message: ControlMessage) {
        when (message.type) {
            Command.STATUS.reply -> onStatus(message)
            Command.CARD.reply -> onCard(message)
            Command.MODE.reply -> {
                synchronized(lock) {
                    answered = true
                    refreshAt = now() + 100
                }
            }
            Command.CHANGE_SETTING.reply -> {
                synchronized(lock) {
                    answered = true
                    refreshAt = now() + 100
                }
                synchronized(lock) { change }?.let { readSettings(it.mode) }
            }
            Command.PHOTO.reply, Command.RECORD.reply -> onShutter(message)
            Command.MODE_SETTINGS.reply, Command.SYSTEM_SETTINGS.reply -> onSettings(message)
            EVENT -> onEvent(message)
        }
    }

    /** A mód, a darabszám, majd érték és sorszám párok. */
    private fun onSettings(message: ControlMessage) {
        val mode = message.int(0) ?: return
        val count = message.int(4)?.takeIf { it in 0..64 } ?: return
        val values = (0 until count).mapNotNull { i ->
            val value = message.int(8 + i * 8)
            val index = message.int(12 + i * 8)
            if (value == null || index == null) null else index to value
        }.toMap()
        update { it.copy(settings = it.settings + (mode to values)) }
        val wanted = synchronized(lock) { change?.takeIf { answered && it.mode == mode }?.also { change = null } } ?: return
        update { it.copy(busy = false) }
        if (values[wanted.index] != wanted.value) onRefused(Problem.SETTING_REFUSED)
    }

    private fun onStatus(message: ControlMessage) {
        val code = message.int(0)
        val battery = message.int(12)
        if (code == null || battery == null || code !in 0..SYSTEM_MODE) {
            throw CameraException(Problem.CONTROL_PROTOCOL, "${message.type}: ${message.payload.hex()}")
        }
        val mode = CameraMode.entries.firstOrNull { it.code == code }
        val waiting = synchronized(lock) { !answered || refreshAt > 0 }
        update {
            it.copy(
                ready = true,
                mode = mode,
                battery = battery.takeIf { value -> value in 0..100 },
                charging = battery == CHARGING,
                photosLeft = message.int(20)?.takeIf { left -> left >= 0 },
                running = it.running && mode == it.mode,
                // Módváltás után az új állapot zárja le a várakozást, exponálásnál a kész esemény.
                busy = it.busy && (waiting || mode == it.mode),
            )
        }
    }

    private fun onCard(message: ControlMessage) {
        val total = message.int(0) ?: return
        val free = message.int(4) ?: return
        val card = CardState.entries.getOrNull(message.int(8) ?: -1) ?: CardState.UNKNOWN
        update { it.copy(totalMb = maxOf(total, 0), freeMb = maxOf(free, 0), card = card) }
    }

    private fun onShutter(message: ControlMessage) {
        val refused = message.int(4) == -1
        val start = synchronized(lock) {
            answered = true
            if (requested == 0) quietUntil = now() + 2000
            requested == 1
        }
        if (refused) {
            update { it.copy(busy = false, running = false, seconds = null) }
            onRefused(Problem.CONTROL_REFUSED)
            return
        }
        // Az önállóan befejeződő fotónál a kész eseményre várunk, a többinél a válasz már az új állapot.
        if (synchronized(lock) { state.mode?.canStop } == true) {
            update { it.copy(busy = false, running = start, seconds = null) }
        } else {
            synchronized(lock) { busyUntil = now() + EXPOSURE_MS }
        }
        if (!start) refreshSoon()
    }

    private fun onEvent(message: ControlMessage) {
        val value = message.int(4) ?: return
        when (message.int(0)) {
            CARD_INSERTED -> refreshSoon(2000)
            CARD_REMOVED -> {
                update { it.copy(card = CardState.MISSING, totalMb = 0, freeMb = 0, running = false, seconds = null, busy = false) }
                refreshSoon(3000)
            }
            PHOTO_DONE -> {
                update {
                    if (it.mode?.canStop == true) it.copy(finished = it.finished + 1)
                    else it.copy(finished = it.finished + 1, running = false, seconds = null, busy = false)
                }
                refreshSoon()
            }
            RECORD_DONE -> {
                update { it.copy(finished = it.finished + 1, running = false, seconds = null, busy = false) }
                refreshSoon()
            }
            RECORDING -> if (synchronized(lock) { answered && now() > quietUntil }) update { it.copy(running = true, seconds = value) }
            COUNTDOWN -> if (synchronized(lock) { now() > quietUntil }) {
                synchronized(lock) { busyUntil = now() + EXPOSURE_MS }
                update { it.copy(running = true, seconds = value) }
            }
        }
    }

    private fun refreshSoon(delay: Long = 500) = synchronized(lock) { refreshAt = now() + delay }

    private fun update(change: (ControlState) -> ControlState) {
        val next = synchronized(lock) {
            state = change(state)
            state
        }
        if (!closed) onState(next)
    }

    // --- Segédek ---

    private fun now() = (System.nanoTime() - started) / 1_000_000 + 1

    companion object {
        const val SYSTEM_MODE = 8
        const val FACE_TRACKING = "ml_device_motor"

        private const val LIVE_PREPARE = 0xFF
        private const val LIVE_START = 0x1FF
        private const val LIVE_STOP = 0x2FF
        private const val EVENT = 1638

        private const val CARD_INSERTED = 0
        private const val CARD_REMOVED = 1
        private const val PHOTO_DONE = 4
        private const val RECORD_DONE = 5
        private const val RECORDING = 6
        private const val COUNTDOWN = 8

        private const val CHARGING = -1

        private const val POLL_MS = 5_000L
        private const val ANSWER_MS = 8_000L
        private const val EXPOSURE_MS = 15_000L

        private fun valueAt4(value: Int): ByteArray =
            ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putInt(4, value).array()
    }
}
