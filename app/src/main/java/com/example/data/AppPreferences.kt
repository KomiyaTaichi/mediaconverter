package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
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

data class UserPreferences(
    val language: AppLanguage = AppLanguage.SYSTEM,
    val outputFolderUri: String? = null,
    val outputFolderName: String? = null,
)

class AppPreferences(private val context: Context) {

    private object Keys {
        val LANGUAGE_TAG = stringPreferencesKey("language_tag")
        val OUTPUT_FOLDER_URI = stringPreferencesKey("output_folder_uri")
        val OUTPUT_FOLDER_NAME = stringPreferencesKey("output_folder_name")
    }

    val preferences: Flow<UserPreferences> = context.appDataStore.data.map { prefs ->
        UserPreferences(
            language = AppLanguage.fromTag(prefs[Keys.LANGUAGE_TAG]),
            outputFolderUri = prefs[Keys.OUTPUT_FOLDER_URI],
            outputFolderName = prefs[Keys.OUTPUT_FOLDER_NAME],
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
}
