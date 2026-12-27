package io.github.rkottra.k28cam

import io.github.rkottra.k28cam.core.CameraControl
import io.github.rkottra.k28cam.core.CameraException
import io.github.rkottra.k28cam.core.CameraMode
import io.github.rkottra.k28cam.core.CardState
import io.github.rkottra.k28cam.core.ControlLog
import io.github.rkottra.k28cam.core.ControlState
import io.github.rkottra.k28cam.core.Problem
import io.github.rkottra.k28cam.core.TcpControlLink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** A vezérlés logikája és a régebbi, TCP-s kapcsolat. */
class ControlTest {
    private val sent = CopyOnWriteArrayList<Pair<Int, ByteArray>>()
    private val log = ControlLog()
    private val closing = mutableListOf<AutoCloseable>()

    @Volatile private var state = ControlState()
    @Volatile private var problem: CameraException? = null
    @Volatile private var refusals = 0
    @Volatile private var camera: Socket? = null
    @Volatile private var finished = false

    @After
    fun stop() = closing.forEach { runCatching { it.close() } }

    private fun ints(vararg values: Int): ByteArray =
        ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { values.forEach(::putInt) }.array()

    private fun tell(type: Int, payload: ByteArray = ByteArray(0), magic: Int = 0xABCD) {
        val header = ByteBuffer.allocate(8).putShort(magic.toShort()).putShort(payload.size.toShort()).putInt(type)
        synchronized(this) { camera!!.getOutputStream().write(header.array() + payload) }
    }

    /** Elindít egy utánzott kamerát és egy klienst. Az [answer] a kérésekre válaszol. */
    private fun start(loginReply: Int = 0x111, answer: (Int, Int) -> Unit = ::usual): CameraControl {
        val server = ServerSocket(0, 5, InetAddress.getLoopbackAddress()).also(closing::add)
        thread(isDaemon = true) {
            runCatching {
                val socket = server.accept().also(closing::add)
                camera = socket
                val input = DataInputStream(socket.getInputStream())
                while (true) {
                    assertEquals(0xABCD, input.readUnsignedShort())
                    val payload = ByteArray(input.readUnsignedShort())
                    val type = input.readInt()
                    input.readFully(payload)
                    sent += type to payload
                    if (type == 0x110) tell(loginReply, payload)
                    else answer(type, if (payload.size == 12) ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).getInt(4) else 0)
                }
            }
        }
        return client(server.localPort)
    }

    private fun client(port: Int): CameraControl {
        val link = TcpControlLink("127.0.0.1", port, 1.0, "admin", "12345", log, { Socket() })
        val control = CameraControl(
            listOf(link), onState = { state = it }, onRefused = { refusals++ },
        ).also(closing::add)
        thread(isDaemon = true) {
            try {
                control.run()
            } catch (e: CameraException) {
                problem = e
            }
            finished = true
        }
        return control
    }

    private var mode = 0

    private fun usual(type: Int, value: Int) {
        when (type) {
            1636 -> tell(1637, ints(mode, 0, 0, 55, 100, 200, 0))
            1607 -> tell(1608, ints(60000, 30000, 0, 0))
            1613 -> {
                mode = value
                tell(1614, ints(0, value, 0))
            }
            1632 -> tell(1633, ints(0, 0, 0))
            1634 -> tell(1635, ints(0, value, 0))
        }
    }

    private fun until(what: String, seconds: Int = 5, condition: () -> Boolean) {
        repeat(seconds * 50) {
            if (condition()) return
            Thread.sleep(20)
        }
        throw AssertionError("$what; $state; $problem")
    }

    private fun values(type: Int) = sent.filter { it.first == type }
        .map { ByteBuffer.wrap(it.second).order(ByteOrder.LITTLE_ENDIAN).getInt(4) }

    @Test
    fun logsInAndReadsTheStatus() {
        start()
        until("állapot") { state.ready && state.card != null }
        val login = sent.first()
        assertEquals(0x110, login.first)
        assertEquals(129, login.second.size)
        assertEquals("admin", String(login.second, 0, 5))
        assertEquals("12345", String(login.second, 64, 5))
        assertEquals(CameraMode.VIDEO, state.mode)
        assertEquals(55, state.battery)
        assertEquals(CardState.OK, state.card)
        assertEquals(30000, state.freeMb)
        assertTrue(state.canPress)
    }

    @Test
    fun recordsAndStops() {
        val control = start()
        until("állapot") { state.canPress }
        control.press()
        until("felvétel") { state.running && !state.busy }
        tell(1638, ints(6, 12, 0))
        until("idő") { state.seconds == 12 }
        control.changeMode(CameraMode.PHOTO)
        control.press()
        until("leállt") { !state.running && !state.busy }
        // Egy elkésett időjelzés nem indítja újra a kijelzést.
        tell(1638, ints(6, 13, 0))
        tell(1638, ints(5, 0, 0))
        until("elkészült") { state.finished == 1 }
        assertFalse(state.running)
        assertEquals(listOf(1, 0), values(1634))
        assertTrue(values(1613).isEmpty())
    }

    @Test
    fun changesModeAndTakesAPhoto() {
        val control = start()
        until("állapot") { state.canPress }
        control.changeMode(CameraMode.PHOTO)
        until("mód") { state.mode == CameraMode.PHOTO && !state.busy }
        control.press()
        until("vár") { state.busy }
        // Amíg a fotó készül, az újabb nyomás nem számít.
        control.press()
        tell(1638, ints(4, 0, 0))
        until("elkészült") { state.finished == 1 && !state.busy }
        assertEquals(listOf(4), values(1613))
        assertEquals(listOf(1), values(1632))
    }

    @Test
    fun tellsWhenTheCameraRefuses() {
        val control = start { type, value -> if (type == 1634) tell(1635, ints(0, -1, 0)) else usual(type, value) }
        until("állapot") { state.canPress }
        control.press()
        until("elutasítás") { refusals == 1 && !state.busy }
        assertFalse(state.running)
        assertNull(problem)
    }

    @Test
    fun nothingStartsWithoutACard() {
        val control = start()
        until("állapot") { state.canPress }
        tell(1638, ints(1, 0, 0))
        until("nincs kártya") { state.card == CardState.MISSING }
        assertFalse(state.canPress)
        control.press()
        assertTrue(values(1634).isEmpty())
    }

    @Test
    fun answersPingAndSkipsVideo() {
        start()
        until("állapot") { state.ready }
        tell(0x00010000, ByteArray(500), magic = 0xBCDE)
        tell(0x112)
        until("pong") { sent.any { it.first == 0x113 } }
        assertNull(problem)
    }

    @Test
    fun explainsEveryFailure() {
        val closed = ServerSocket(0).use { it.localPort }
        client(closed)
        until("port") { problem?.problem == Problem.CONTROL_PORT }

        problem = null
        start(loginReply = 0x999)
        until("bejelentkezés") { problem?.problem == Problem.CONTROL_LOGIN }

        problem = null
        start { type, _ -> if (type == 1636) tell(1637, ints(77, 0, 0, 0, 0, 0, 0)) }
        until("ismeretlen válasz") { problem?.problem == Problem.CONTROL_PROTOCOL }
    }

    @Test
    fun closingIsNotAnError() {
        val control = start()
        until("állapot") { state.ready }
        control.close()
        until("vége") { finished }
        assertNull(problem)
        assertTrue(log.lines.none { "12345" in it || "31323334" in it })
    }

    @Test
    fun onlySafeCommandsAreEverSent() {
        val control = start()
        until("állapot") { state.canPress }
        CameraMode.entries.forEach { target ->
            control.changeMode(target)
            until("mód") { state.mode == target && !state.busy }
        }
        val allowed = setOf(0x110, 0x112, 0x113, 1607, 1613, 1632, 1634, 1636)
        assertTrue(sent.all { it.first in allowed })
    }
}
