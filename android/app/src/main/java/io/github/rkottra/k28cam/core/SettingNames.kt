package io.github.rkottra.k28cam.core

/** A kamera saját beállításnevei. A módok listái megadják a kulcsok sorrendjét, a feliratok a választható értékeket. */
class SettingNames(listXml: String, labelXml: String) {
    private val lists = parse(listXml)
    private val options = parse(labelXml)
    private val titles = TITLE.findAll(labelXml.replace(COMMENT, "")).associate { it.groupValues[1] to plain(it.groupValues[2]) }

    /** Egy beállítás. A [label] és a [value] a kamera angol felirata, vagy null, ha nem ismert. */
    data class Setting(val key: String?, val index: Int, val label: String?, val value: String?, val number: Int)

    /** A kapott értékek a kamera sorrendjében. A mínusz egy értékűek parancsok, például a formázás, ezek kimaradnak. */
    fun describe(mode: Int, values: Map<Int, Int>): List<Setting> {
        val keys = LISTS.getOrNull(mode)?.let { lists["${it}_setting_keys"] }.orEmpty()
        return values.toSortedMap().filterValues { it >= 0 }.map { (index, number) ->
            val key = keys.getOrNull(index)
            Setting(key, index, key?.let(titles::get), key?.let(options::get)?.getOrNull(number), number)
        }
    }

    /** A beállítás sorszáma a mód listájában, vagy null, ha a kamera nem ismeri. */
    fun indexOf(mode: Int, key: String): Int? =
        LISTS.getOrNull(mode)?.let { lists["${it}_setting_keys"] }?.indexOf(key)?.takeIf { it >= 0 }

    private companion object {
        /** A felvételi mód száma szerint. A fájl sorrendje ettől eltér. */
        val LISTS = listOf(
            "record_normal", "record_slow", "record_loop", "record_timelapse",
            "photo_normal", "photo_auto", "photo_burst", "photo_time", "system",
        )
        val ARRAY = Regex("""<string-array\s+name="([^"]+)"[^>]*>(.*?)</string-array>""", RegexOption.DOT_MATCHES_ALL)
        val TITLE = Regex("""<string\s+name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        val ITEM = Regex("""<item[^>]*>(.*?)</item>""", RegexOption.DOT_MATCHES_ALL)
        val COMMENT = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)

        fun parse(xml: String): Map<String, List<String>> =
            ARRAY.findAll(xml.replace(COMMENT, "")).associate { array ->
                array.groupValues[1] to ITEM.findAll(array.groupValues[2]).map { plain(it.groupValues[1]) }.toList()
            }

        fun plain(text: String): String =
            text.trim().replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
    }
}
