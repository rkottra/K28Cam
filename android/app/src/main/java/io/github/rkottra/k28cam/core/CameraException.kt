package io.github.rkottra.k28cam.core

import java.io.IOException

/** Minden hiba, amit a felület saját szöveggel magyaráz el. */
enum class Problem {
    NO_CAMERA_WIFI, WIFI_NOT_JOINED, WIFI_PASSWORD, CONNECTION_LOST,
    TIMEOUT, REFUSED, UNREACHABLE, VPN_BLOCKED, BAD_HOST, INTERRUPTED, INCOMPLETE,
    HTTP_STATUS, NOT_FOUND, TOO_LARGE, NOT_A_CAMERA,
    NO_DATABASE, BAD_DATABASE, NO_MEDIA_TABLE, BAD_COLUMN, MEDIA_NOT_FOUND,
    NO_STREAMING, CANNOT_PLAY,
    CONTROL_PORT, CONTROL_LOGIN, CONTROL_PROTOCOL, CONTROL_NO_ANSWER, CONTROL_REFUSED, SETTING_REFUSED,
    PROFILE_INVALID, NO_SPACE, SAVE_FAILED, UNEXPECTED,
}

/** Az [args] a felirat behelyettesített értékei, sorrendben. */
class CameraException(
    val problem: Problem,
    vararg args: Any?,
    cause: Throwable? = null,
) : IOException("$problem ${args.joinToString(" | ")}", cause) {
    val args: List<String> = args.map { it.toString() }
}

fun Throwable.asCameraException(): CameraException =
    this as? CameraException
        ?: CameraException(Problem.UNEXPECTED, "${javaClass.simpleName}: ${message ?: "-"}", cause = this)
