package io.github.rkottra.k28cam

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import io.github.rkottra.k28cam.core.TutkFrame
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Az élőkép kibontása és kirajzolása. Inkább eldob képkockákat, mint hogy késsen. */
class LiveDecoder(
    private val surface: Surface,
    private val note: (String) -> Unit,
    /** Az első kirajzolt képkockánál és minden méretváltásnál. */
    private val onSize: (width: Int, height: Int) -> Unit,
    private val onFailure: (Exception) -> Unit,
) : AutoCloseable {
    private val queue = ArrayBlockingQueue<TutkFrame>(QUEUE)
    @Volatile private var closed = false
    @Volatile private var needsKey = true
    private var codec: MediaCodec? = null
    private var type = 0
    private var size: Pair<Int, Int>? = null
    private var shown = 0L
    private val worker = thread(name = "elokep") { run() }

    /** A hálózati szál hívja, ezért nem várakozhat. */
    fun offer(frame: TutkFrame) {
        if (frame.codec != TutkFrame.H264 && frame.codec != TutkFrame.H265) return
        if (!queue.offer(frame)) {
            queue.clear()
            needsKey = true
        }
    }

    /** Megvárja a szál végét, mert a felület utána már nem használható. */
    override fun close() {
        closed = true
        worker.join(1_000)
    }

    private fun run() {
        var failures = 0
        while (!closed) {
            try {
                val frame = queue.poll(10, TimeUnit.MILLISECONDS)
                if (frame != null) decode(frame)
                draw()
            } catch (e: Exception) {
                if (closed) break
                if (e !is IllegalStateException && e !is IllegalArgumentException && e !is IOException) throw e
                note("élőkép: ${e.javaClass.simpleName} ${e.message.orEmpty()}")
                release()
                if (++failures >= FAILURES) {
                    onFailure(e)
                    break
                }
            }
        }
        release()
    }

    private fun decode(frame: TutkFrame) {
        val complete = startsPicture(frame)
        if (needsKey && !complete) return
        if (complete && frame.codec != type) release()
        val active = codec ?: create(frame.codec)
        needsKey = false
        var input = active.dequeueInputBuffer(WAIT_US)
        val until = System.nanoTime() + 1_000_000_000
        while (input < 0 && !closed && System.nanoTime() < until) {
            draw()
            input = active.dequeueInputBuffer(WAIT_US)
        }
        val buffer = if (input < 0) null else active.getInputBuffer(input)
        if (buffer == null || buffer.capacity() < frame.data.size) {
            if (input >= 0) active.queueInputBuffer(input, 0, 0, 0, 0)
            needsKey = true
            return
        }
        buffer.clear()
        buffer.put(frame.data)
        active.queueInputBuffer(input, 0, frame.data.size, System.nanoTime() / 1000, 0)
    }

    private fun create(kind: Int): MediaCodec {
        val mime = if (kind == TutkFrame.H265) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        // A valódi méret a képfolyamban van, a dekóder onnan veszi át.
        val format = MediaFormat.createVideoFormat(mime, 1280, 720)
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024)
        format.setInteger(MediaFormat.KEY_PRIORITY, 0)
        if (Build.VERSION.SDK_INT >= 30) format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        val created = MediaCodec.createDecoderByType(mime)
        codec = created
        type = kind
        created.configure(format, surface, null, 0)
        created.start()
        note("élőkép: ${created.name}")
        return created
    }

    private fun draw() {
        val active = codec ?: return
        val info = MediaCodec.BufferInfo()
        while (true) {
            val index = active.dequeueOutputBuffer(info, 0)
            when {
                index >= 0 -> {
                    active.releaseOutputBuffer(index, true)
                    if (shown++ == 0L) size?.let { onSize(it.first, it.second) }
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val next = visibleSize(active.outputFormat)
                    note("élőkép: ${next.first}x${next.second}")
                    size = next
                    if (shown > 0) onSize(next.first, next.second)
                }
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
            }
        }
    }

    private fun visibleSize(format: MediaFormat): Pair<Int, Int> {
        fun span(low: String, high: String, whole: String) =
            if (format.containsKey(low) && format.containsKey(high)) format.getInteger(high) - format.getInteger(low) + 1
            else format.getInteger(whole)
        return span("crop-left", "crop-right", MediaFormat.KEY_WIDTH) to span("crop-top", "crop-bottom", MediaFormat.KEY_HEIGHT)
    }

    private fun release() {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        needsKey = true
    }

    /** A dekóder csak ott kezdhet, ahol a képfolyam leírása is benne van. */
    private fun startsPicture(frame: TutkFrame): Boolean {
        val data = frame.data
        for (i in 0 until minOf(data.size - 4, 256)) {
            if (data[i].toInt() != 0 || data[i + 1].toInt() != 0 || data[i + 2].toInt() != 1) continue
            val unit = data[i + 3].toInt()
            if (if (frame.codec == TutkFrame.H265) (unit shr 1) and 0x3f in 32..33 else unit and 0x1f == 7) return true
        }
        return false
    }

    private companion object {
        const val QUEUE = 30
        const val FAILURES = 3
        const val WAIT_US = 10_000L
    }
}
