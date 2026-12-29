package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.appDataStore: DataStore<Preferences> by preferencesDataStore(name = "media_converter_prefs")

enum class AppLanguage(val tag: String, val nativeLabel: String) {
    SYSTEM("", "跟隨系統"),
    ZH_TW("zh-TW", "繁體中文"),
    ZH_CN("zh-CN", "简体中文"),
    EN("en", "English"),
    JA("ja", "日本語"),
    ;

    companion object {
        fun fromTag(tag: String?): AppLanguage {
            return entries.firstOrNull { it.tag.equals(tag, ignoreCase = true) } ?: SYSTEM
        }
    }
}

enum class ThemeMode(val key: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark"),
    ;

    companion object {
        fun fromKey(key: String?): ThemeMode {
            return entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: DARK
        }
    }
}

data class UserPreferences(
    val language: AppLanguage = AppLanguage.SYSTEM,
    val outputFolderUri: String? = null,
    val outputFolderName: String? = null,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val usePureBlackDark: Boolean = false,
    val useDynamicColor: Boolean = false,
    val displayScale: Float = DEFAULT_DISPLAY_SCALE,
) {
    companion object {
        const val MIN_DISPLAY_SCALE = 0.5f
        const val MAX_DISPLAY_SCALE = 2.0f
        const val DEFAULT_DISPLAY_SCALE = 1.0f

        fun clampDisplayScale(value: Float): Float {
            if (!value.isFinite()) return DEFAULT_DISPLAY_SCALE
            return value.coerceIn(MIN_DISPLAY_SCALE, MAX_DISPLAY_SCALE)
        }
    }
}

class AppPreferences(private val context: Context) {

    private object Keys {
        val LANGUAGE_TAG = stringPreferencesKey("language_tag")
        val OUTPUT_FOLDER_URI = stringPreferencesKey("output_folder_uri")
        val OUTPUT_FOLDER_NAME = stringPreferencesKey("output_folder_name")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val USE_PURE_BLACK_DARK = booleanPreferencesKey("use_pure_black_dark")
        val USE_DYNAMIC_COLOR = booleanPreferencesKey("use_dynamic_color")
        val DISPLAY_SCALE = floatPreferencesKey("display_scale")
    }

    val preferences: Flow<UserPreferences> = context.appDataStore.data.map { prefs ->
        UserPreferences(
            language = AppLanguage.fromTag(prefs[Keys.LANGUAGE_TAG]),
            outputFolderUri = prefs[Keys.OUTPUT_FOLDER_URI],
            outputFolderName = prefs[Keys.OUTPUT_FOLDER_NAME],
            themeMode = ThemeMode.fromKey(prefs[Keys.THEME_MODE]),
            usePureBlackDark = prefs[Keys.USE_PURE_BLACK_DARK] ?: false,
            useDynamicColor = prefs[Keys.USE_DYNAMIC_COLOR] ?: false,
            displayScale = UserPreferences.clampDisplayScale(prefs[Keys.DISPLAY_SCALE] ?: UserPreferences.DEFAULT_DISPLAY_SCALE),
        )
    }

    suspend fun setLanguage(language: AppLanguage) {
        context.appDataStore.edit { prefs ->
            prefs[Keys.LANGUAGE_TAG] = language.tag
        }
    }

    suspend fun setOutputFolder(uriString: String, displayName: String) {
        context.appDataStore.edit { prefs ->
            prefs[Keys.OUTPUT_FOLDER_URI] = uriString
            prefs[Keys.OUTPUT_FOLDER_NAME] = displayName
        }
    }

    suspend fun clearOutputFolder() {
        context.appDataStore.edit { prefs ->
            prefs.remove(Keys.OUTPUT_FOLDER_URI)
            prefs.remove(Keys.OUTPUT_FOLDER_NAME)
        }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.appDataStore.edit { prefs ->
            prefs[Keys.THEME_MODE] = mode.key
        }
    }

    suspend fun setPureBlackDark(enabled: Boolean) {
        context.appDataStore.edit { prefs ->
            prefs[Keys.USE_PURE_BLACK_DARK] = enabled
        }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        context.appDataStore.edit { prefs ->
            prefs[Keys.USE_DYNAMIC_COLOR] = enabled
        }
    }

    suspend fun setDisplayScale(scale: Float) {
        val clamped = UserPreferences.clampDisplayScale(scale)
        context.appDataStore.edit { prefs ->
            prefs[Keys.DISPLAY_SCALE] = clamped
        }
    }
}
