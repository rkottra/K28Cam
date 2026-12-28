package io.github.rkottra.k28cam.core

/** A kamera saját beállításnevei. A módok listái megadják a kulcsok sorrendjét, a feliratok a választható értékeket. */
class SettingNames(listXml: String, labelXml: String) {
    private val lists = parse(listXml)
    private val options = parse(labelXml)
    private val titles = TITLE.findAll(labelXml.replace(COMMENT, "")).associate { it.groupValues[1] to plain(it.groupValues[2]) }

    /** Egy beállítás. A [label] és a [value] a kamera angol felirata, vagy null, ha nem ismert. */
    data class Setting(val key: String?, val index: Int, val label: String?, val value: String?, val number: Int, val options: List<String> = emptyList()) {
        /** Csak ismert beállítás módosítható, és csak akkor, ha a mostani értéke is a választékból való. */
        val editable: Boolean get() = key in EDITABLE && options.size > 1 && number in options.indices
    }

    /** A kapott értékek a kamera sorrendjében. A mínusz egy értékűek parancsok, például a formázás, ezek kimaradnak. */
    fun describe(mode: Int, values: Map<Int, Int>): List<Setting> {
        val keys = LISTS.getOrNull(mode)?.let { lists["${it}_setting_keys"] }.orEmpty()
        return values.toSortedMap().filterValues { it >= 0 }.map { (index, number) ->
            val key = keys.getOrNull(index)
            val choices = key?.let(options::get).orEmpty()
            Setting(key, index, key?.let(titles::get), choices.getOrNull(number), number, choices)
        }
    }

    /** A beállítás sorszáma a mód listájában, vagy null, ha a kamera nem ismeri. */
    fun indexOf(mode: Int, key: String): Int? =
        LISTS.getOrNull(mode)?.let { lists["${it}_setting_keys"] }?.indexOf(key)?.takeIf { it >= 0 }

    companion object {
        /** A formázás, a gyári visszaállítás, a wifi visszaállítása és az óra szándékosan nincs köztük. */
        val EDITABLE = setOf(
            "ml_record_resolution", "ml_record_eis", "ml_camera_distortioncalibration", CameraControl.FACE_TRACKING,
            "ml_camera_whitebalance", "ml_camera_exposure", "ml_camera_metering", "ml_camera_sharpness", "ml_video_quality",
            "ml_camera_iso", "ml_camera_timewatermark", "ml_record_audio", "ml_record_slowmotion", "ml_record_length",
            "ml_timelapse_resolution", "ml_record_interval", "ml_video_length", "ml_photo_resolution", "ml_photo_countdown",
            "ml_photo_interval", "ml_photo_freq", "ml_camera_imagerotation", "ml_camera_lightsourcefrequency",
            "ml_camera_ledindicator", "ml_camera_autoscreensaver", "ml_device_mic2", "ml_camera_timedshutdown",
            "ml_device_beep", "ml_device_language", "ml_device_datetime_format",
        )

        /** A felvételi mód száma szerint. A fájl sorrendje ettől eltér. */
        private val LISTS = listOf(
            "record_normal", "record_slow", "record_loop", "record_timelapse",
            "photo_normal", "photo_auto", "photo_burst", "photo_time", "system",
        )
        private val ARRAY = Regex("""<string-array\s+name="([^"]+)"[^>]*>(.*?)</string-array>""", RegexOption.DOT_MATCHES_ALL)
        private val TITLE = Regex("""<string\s+name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        private val ITEM = Regex("""<item[^>]*>(.*?)</item>""", RegexOption.DOT_MATCHES_ALL)
        private val COMMENT = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)

        private fun parse(xml: String): Map<String, List<String>> =
            ARRAY.findAll(xml.replace(COMMENT, "")).associate { array ->
                array.groupValues[1] to ITEM.findAll(array.groupValues[2]).map { plain(it.groupValues[1]) }.toList()
            }

        private fun plain(text: String): String =
            text.trim().replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
    }
}
