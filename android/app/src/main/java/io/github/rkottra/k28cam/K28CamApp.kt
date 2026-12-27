package io.github.rkottra.k28cam

import android.app.Application

class K28CamApp : Application() {
    val profiles by lazy { ProfileStore(this) }
}
