package com.novelai.assistant.data.cloud

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import javax.inject.Inject

internal class CloudLocalPreferences @Inject constructor(
    private val store: DataStore<Preferences>
) {
    suspend fun read(): Map<String, JsonObject> = store.data.first().asMap().mapNotNull { (key, value) ->
        if (key.name !in allowed) return@mapNotNull null
        val primitive = when (value) {
            is String -> JsonPrimitive(value)
            is Number -> JsonPrimitive(value)
            is Boolean -> JsonPrimitive(value)
            else -> return@mapNotNull null
        }
        "prefs/${key.name}" to JsonObject(mapOf("setting" to primitive))
    }.toMap()

    suspend fun write(changes: Map<String, JsonObject?>) {
        if (changes.isEmpty()) return
        store.edit { preferences ->
            changes.forEach { (id, payload) ->
                val name = id.substringAfter('/')
                val value = payload?.get("setting") as? JsonPrimitive
                when (name) {
                    in strings -> {
                        val key = stringPreferencesKey(name)
                        if (value == null) preferences.remove(key)
                        else if (value.isString && value.content.length <= 256) preferences[key] = value.content
                    }
                    in booleans -> {
                        val key = booleanPreferencesKey(name)
                        if (value == null) preferences.remove(key)
                        else value.booleanOrNull?.let { preferences[key] = it }
                    }
                    in integers -> {
                        val key = intPreferencesKey(name)
                        if (value == null) preferences.remove(key)
                        else value.intOrNull?.let { preferences[key] = it.coerceIn(integers.getValue(name)) }
                    }
                    in floats -> {
                        val key = floatPreferencesKey(name)
                        val limits = floats.getValue(name)
                        if (value == null) preferences.remove(key)
                        else value.floatOrNull?.takeIf(Float::isFinite)?.let {
                            preferences[key] = it.coerceIn(limits.start, limits.endInclusive)
                        }
                    }
                }
            }
        }
    }

    private companion object {
        val strings = setOf(
            "reader_page_mode_v2", "reader_bg_theme", "app_theme_mode", "app_accent_color",
            "local_bookshelf_sort", "local_bookshelf_sort_direction", "cloud_bookshelf_sort",
            "cloud_bookshelf_sort_direction", "tts_engine_mode", "ai_tts_voice_id",
            "cloud_profile_provider"
        )
        val booleans = setOf("reader_serif", "reader_toc_descending", "ai_tts_fallback_to_system")
        val integers = mapOf("reader_font_size" to 12..32, "reader_h_padding" to 8..48, "reader_para_spacing" to 2..28)
        val floats = mapOf("reader_line_spacing" to 1.2f..2.4f, "tts_speed" to 0.5f..3f)
        val allowed = strings + booleans + integers.keys + floats.keys
    }
}
