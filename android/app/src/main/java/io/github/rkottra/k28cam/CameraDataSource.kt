package io.github.rkottra.k28cam

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import io.github.rkottra.k28cam.core.CameraClient
import io.github.rkottra.k28cam.core.CameraHttp

/** A lejátszó ezen át olvas a kameráról, így a videó is a kamera wifijén érkezik, a többi hálózattól függetlenül. */
@OptIn(UnstableApi::class)
class CameraDataSource(private val camera: CameraClient, private val devicePath: String) : BaseDataSource(true) {

    class Factory(private val camera: CameraClient, private val devicePath: String) : DataSource.Factory {
        override fun createDataSource() = CameraDataSource(camera, devicePath)
    }

    private var file: CameraHttp.RemoteFile? = null
    private var spec: DataSpec? = null
    private var limit = C.LENGTH_UNSET.toLong()

    override fun open(dataSpec: DataSpec): Long {
        spec = dataSpec
        transferInitializing(dataSpec)
        val opened = camera.openAt(devicePath, dataSpec.position)
        file = opened
        limit = when {
            dataSpec.length == C.LENGTH_UNSET.toLong() -> opened.remaining
            opened.remaining < 0 -> dataSpec.length
            else -> minOf(dataSpec.length, opened.remaining)
        }
        transferStarted(dataSpec)
        return limit
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (limit == 0L) return C.RESULT_END_OF_INPUT
        val wanted = if (limit < 0) length else minOf(length.toLong(), limit).toInt()
        val count = checkNotNull(file).read(buffer, offset, wanted)
        if (count < 0) return C.RESULT_END_OF_INPUT
        if (limit > 0) limit -= count
        bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = spec?.uri

    override fun close() {
        spec = null
        file?.let {
            file = null
            it.close()
            transferEnded()
        }
    }
}
