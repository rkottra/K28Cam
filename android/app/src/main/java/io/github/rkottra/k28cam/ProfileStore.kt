package io.github.rkottra.k28cam

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import io.github.rkottra.k28cam.core.Profile
import org.json.JSONArray
import org.json.JSONObject

/** A beépített és a felhasználó által módosított profilok. A wifijelszó külön van, a profilba nem kerül be. */
class ProfileStore(private val context: Context) {
    private val preferences: SharedPreferences = context.getSharedPreferences("profiles", Context.MODE_PRIVATE)

    private val builtin: List<Profile> by lazy {
        context.assets.list("").orEmpty().filter { it.endsWith(".json") }.sorted().map { name ->
            Profile.fromJson(JSONObject(context.assets.open(name).bufferedReader().use { it.readText() }))
        }
    }

    fun all(): List<Profile> {
        val saved = saved()
        val changed = saved.associateBy { it.id }
        return builtin.map { original -> changed[original.id]?.let { completed(it, original) } ?: original } + saved.filterNot { isBuiltin(it.id) }
    }

    /** Egy appfrissítéssel érkező új beállítás a korábban módosított profilban is megjelenik. */
    private fun completed(changed: Profile, original: Profile): Profile {
        val options = JSONObject(changed.options)
        val defaults = JSONObject(original.options)
        val missing = defaults.keys().asSequence().filterNot(options::has).toList()
        if (missing.isEmpty()) return changed
        missing.forEach { options.put(it, defaults.get(it)) }
        return changed.copy(options = options.toString(2).replace("\\/", "/"))
    }

    fun isBuiltin(id: String) = builtin.any { it.id == id }

    var selectedId: String
        get() = preferences.getString("selected", null)?.takeIf { id -> all().any { it.id == id } } ?: builtin.first().id
        set(value) = preferences.edit { putString("selected", value) }

    fun save(profile: Profile) = write(saved().filterNot { it.id == profile.id } + profile)

    /** A beépített profil visszaáll az eredetire, a saját törlődik. */
    fun remove(id: String) {
        write(saved().filterNot { it.id == id })
        preferences.edit { remove(passwordKey(id)) }
    }

    fun password(id: String): String = preferences.getString(passwordKey(id), "").orEmpty()

    fun savePassword(id: String, value: String) = preferences.edit { putString(passwordKey(id), value) }

    private fun passwordKey(id: String) = "wifi_password_$id"

    // Egy hibás mentett profil nem akadályozhatja az app indulását.
    private fun saved(): List<Profile> = runCatching { JSONArray(preferences.getString("saved", "[]")) }
        .getOrElse { JSONArray() }
        .let { array ->
            (0 until array.length()).mapNotNull { i -> runCatching { Profile.fromJson(array.getJSONObject(i)) }.getOrNull() }
        }

    private fun write(profiles: List<Profile>) = preferences.edit {
        putString("saved", JSONArray(profiles.map { it.toJson() }).toString())
    }
}
