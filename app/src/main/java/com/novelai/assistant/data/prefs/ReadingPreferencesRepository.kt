package com.novelai.assistant.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

enum class PageMode { SCROLL, PAGED }

/** 听书语音合成引擎模式 */
enum class TtsEngineMode(val label: String) {
    SYSTEM("系统语音"),
    AI_MODEL("AI 语音模型")
}

enum class ReaderBgTheme(val label: String) {
    WHITE("浅色"), DARK("深色")
}

enum class AppThemeMode { FOLLOW_SYSTEM, LIGHT, DARK }

/** 全局主题强调色（深浅色模式下自动匹配高对比度与柔和容器色） */
enum class AppAccentColor(val label: String, val swatchHex: Long) {
    INDIGO("极光靛蓝", 0xFF5E5CE6),
    OCEAN("晴空海蓝", 0xFF0A84FF),
    EMERALD("松柏青翠", 0xFF1F9D6E),
    TEAL("青瓷湖蓝", 0xFF0E969C),
    AMBER("暖阳琥珀", 0xFFD97706),
    ROSE("樱落绯红", 0xFFE14B75),
    CRIMSON("朱砂丹红", 0xFFD04545),
    SLATE("石墨极简", 0xFF475569)
}

data class ReadingAnchor(val paragraph: Int = 0, val character: Int = 0, val scroll: Int = 0)

data class ReadingSettings(
    val fontSizeSp: Int = 18,
    val lineSpacingMultiplier: Float = 1.65f,
    val horizontalPaddingDp: Int = 22,
    val paragraphSpacingDp: Int = 10,
    val pageMode: PageMode = PageMode.PAGED,
    val bgTheme: ReaderBgTheme = ReaderBgTheme.WHITE,
    val serifFont: Boolean = false,
    val appThemeMode: AppThemeMode = AppThemeMode.FOLLOW_SYSTEM,
    val appAccentColor: AppAccentColor = AppAccentColor.INDIGO
)

@Singleton
class ReadingPreferencesRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>,
    @ApplicationContext private val context: Context
) {
    private val positions by lazy {
        context.getSharedPreferences("reader_positions", Context.MODE_PRIVATE)
    }

    fun getLastChapterIndex(bookId: String): Int =
        positions.getInt("$bookId:lastChapter", -1)

    fun getLastChapterId(bookId: String): String? =
        positions.getString("$bookId:lastChapterId", null)

    fun hasChapterAnchor(chapterId: String): Boolean =
        positions.contains("$chapterId:paragraph")

    fun getChapterAnchor(chapterId: String): ReadingAnchor = ReadingAnchor(
        paragraph = positions.getInt("$chapterId:paragraph", 0),
        character = positions.getInt("$chapterId:character", 0),
        scroll = positions.getInt("$chapterId:scroll", 0)
    )

    fun saveChapterAnchor(
        bookId: String,
        chapterId: String,
        chapterIndex: Int,
        anchor: ReadingAnchor
    ) {
        positions.edit()
            .putInt("$chapterId:paragraph", anchor.paragraph)
            .putInt("$chapterId:character", anchor.character)
            .putInt("$chapterId:scroll", anchor.scroll)
            .putInt("$bookId:lastChapter", chapterIndex)
            .putString("$bookId:lastChapterId", chapterId)
            .apply()
    }

    internal fun restoreSyncedAnchor(
        bookId: String,
        chapterId: String,
        chapterIndex: Int,
        paragraph: Int,
        character: Int
    ) {
        val current = getChapterAnchor(chapterId)
        val sameAnchor = getLastChapterIndex(bookId) == chapterIndex &&
            current.paragraph == paragraph && current.character == character
        if (sameAnchor && getLastChapterId(bookId) == chapterId) return

        val editor = positions.edit()
            .putInt("$bookId:lastChapter", chapterIndex)
            .putString("$bookId:lastChapterId", chapterId)
        if (!sameAnchor) {
            editor.putInt("$chapterId:paragraph", paragraph)
                .putInt("$chapterId:character", character)
                .putInt("$chapterId:scroll", 0)
        }
        check(editor.commit())
    }
    private object Keys {
        val fontSize = intPreferencesKey("reader_font_size")
        val lineSpacing = floatPreferencesKey("reader_line_spacing")
        val hPadding = intPreferencesKey("reader_h_padding")
        val paraSpacing = intPreferencesKey("reader_para_spacing")
        val pageMode = stringPreferencesKey("reader_page_mode_v2")
        val bgTheme = stringPreferencesKey("reader_bg_theme")
        val serif = booleanPreferencesKey("reader_serif")
        val appTheme = stringPreferencesKey("app_theme_mode")
        val appAccent = stringPreferencesKey("app_accent_color")
        val onboardingDone = booleanPreferencesKey("onboarding_done")
        val tocDescending = booleanPreferencesKey("reader_toc_descending")
    }

    val onboardingDoneFlow: Flow<Boolean> = dataStore.data.map { it[Keys.onboardingDone] ?: false }

    suspend fun setOnboardingDone() = dataStore.edit { it[Keys.onboardingDone] = true }

    val tocDirection: Flow<SortDirection> = dataStore.data.map {
        if (it[Keys.tocDescending] == true) SortDirection.DESC else SortDirection.ASC
    }

    suspend fun toggleTocDirection() = dataStore.edit {
        it[Keys.tocDescending] = it[Keys.tocDescending] != true
    }

    private val ttsSpeed = floatPreferencesKey("tts_speed")

    suspend fun setTtsSpeed(speed: Float) = dataStore.edit { it[ttsSpeed] = speed.coerceIn(0.5f, 3f) }
    suspend fun currentTtsSpeed(): Float = dataStore.data.map { it[ttsSpeed] ?: 1.0f }.first()

    private val ttsVoiceName = stringPreferencesKey("tts_voice_name")
    private val ttsEngineMode = stringPreferencesKey("tts_engine_mode")
    private val aiTtsVoiceId = stringPreferencesKey("ai_tts_voice_id")
    private val aiTtsFallbackToSystem = booleanPreferencesKey("ai_tts_fallback_to_system")
    private val listenPillX = floatPreferencesKey("listen_pill_x_frac")
    private val listenPillY = floatPreferencesKey("listen_pill_y_frac")

    /** 听书音色（null = 系统默认音色） */
    suspend fun setTtsVoice(name: String?) = dataStore.edit {
        if (name == null) it.remove(ttsVoiceName) else it[ttsVoiceName] = name
    }

    suspend fun currentTtsVoice(): String? = dataStore.data.map { it[ttsVoiceName] }.first()

    /** 听书引擎模式（系统语音 / AI 语音模型） */
    val ttsEngineModeFlow: Flow<TtsEngineMode> = dataStore.data.map { p ->
        p[ttsEngineMode]?.let { runCatching { TtsEngineMode.valueOf(it) }.getOrNull() }
            ?: TtsEngineMode.SYSTEM
    }

    suspend fun setTtsEngineMode(mode: TtsEngineMode) = dataStore.edit { it[ttsEngineMode] = mode.name }
    suspend fun currentTtsEngineMode(): TtsEngineMode = ttsEngineModeFlow.first()

    /** AI 语音模型音色 ID（如 Kore / alloy） */
    val aiTtsVoiceFlow: Flow<String> = dataStore.data.map { it[aiTtsVoiceId].orEmpty() }
    suspend fun setAiTtsVoice(voiceId: String) = dataStore.edit { it[aiTtsVoiceId] = voiceId.trim() }
    suspend fun currentAiTtsVoice(): String = aiTtsVoiceFlow.first()

    /** 云端语音合成失败时是否自动回退系统音色 */
    val aiTtsFallbackToSystemFlow: Flow<Boolean> = dataStore.data.map { it[aiTtsFallbackToSystem] ?: true }
    suspend fun setAiTtsFallbackToSystem(enabled: Boolean) = dataStore.edit { it[aiTtsFallbackToSystem] = enabled }
    suspend fun currentAiTtsFallbackToSystem(): Boolean = aiTtsFallbackToSystemFlow.first()

    /** 听书悬浮胶囊位置（屏幕比例坐标 0..1，跨分辨率恢复） */
    val listenPillPosition: Flow<Pair<Float, Float>> = dataStore.data.map { p ->
        (p[listenPillX] ?: 0.78f) to (p[listenPillY] ?: 0.52f)
    }

    suspend fun setListenPillPosition(xFraction: Float, yFraction: Float) = dataStore.edit {
        it[listenPillX] = xFraction.coerceIn(0f, 1f)
        it[listenPillY] = yFraction.coerceIn(0f, 1f)
    }

    val settings: Flow<ReadingSettings> = dataStore.data.map { p ->
        ReadingSettings(
            fontSizeSp = p[Keys.fontSize] ?: 18,
            lineSpacingMultiplier = p[Keys.lineSpacing] ?: 1.65f,
            horizontalPaddingDp = p[Keys.hPadding] ?: 22,
            paragraphSpacingDp = p[Keys.paraSpacing] ?: 10,
            pageMode = p[Keys.pageMode]?.let { runCatching { PageMode.valueOf(it) }.getOrNull() } ?: PageMode.PAGED,
            bgTheme = when (p[Keys.bgTheme]) {
                "DARK", "BLACK" -> ReaderBgTheme.DARK
                else -> ReaderBgTheme.WHITE
            },
            serifFont = p[Keys.serif] ?: false,
            appThemeMode = p[Keys.appTheme]?.let { runCatching { AppThemeMode.valueOf(it) }.getOrNull() }
                ?: AppThemeMode.FOLLOW_SYSTEM,
            appAccentColor = p[Keys.appAccent]?.let { runCatching { AppAccentColor.valueOf(it) }.getOrNull() }
                ?: AppAccentColor.INDIGO
        )
    }

    suspend fun current(): ReadingSettings = settings.first()

    suspend fun setFontSize(size: Int) = dataStore.edit { it[Keys.fontSize] = size.coerceIn(12, 32) }
    suspend fun setLineSpacing(m: Float) = dataStore.edit { it[Keys.lineSpacing] = m.coerceIn(1.2f, 2.4f) }
    suspend fun setHorizontalPadding(dp: Int) = dataStore.edit { it[Keys.hPadding] = dp.coerceIn(8, 48) }
    suspend fun setParagraphSpacing(dp: Int) = dataStore.edit { it[Keys.paraSpacing] = dp.coerceIn(2, 28) }
    suspend fun setPageMode(mode: PageMode) = dataStore.edit { it[Keys.pageMode] = mode.name }
    suspend fun setBgTheme(theme: ReaderBgTheme) = dataStore.edit { it[Keys.bgTheme] = theme.name }
    suspend fun setSerif(serif: Boolean) = dataStore.edit { it[Keys.serif] = serif }
    suspend fun setAppThemeMode(mode: AppThemeMode) = dataStore.edit { it[Keys.appTheme] = mode.name }
    suspend fun setAppAccentColor(accent: AppAccentColor) = dataStore.edit { it[Keys.appAccent] = accent.name }

    companion object {
        fun createDataStore(context: Context): DataStore<Preferences> =
            androidx.datastore.preferences.core.PreferenceDataStoreFactory.create(
                produceFile = { context.preferencesDataStoreFile("novel_ai_settings") }
            )
    }
}
