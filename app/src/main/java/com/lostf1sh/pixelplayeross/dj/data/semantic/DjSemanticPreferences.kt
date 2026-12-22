package com.lostf1sh.pixelplayeross.dj.data.semantic

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

data class DeepSeekConfig(
    val apiKey: String = "",
    val baseUrl: String = DEFAULT_BASE_URL,
    val model: String = DEFAULT_MODEL
) {
    val isConfigured: Boolean
        get() = apiKey.trim().isNotEmpty()

    companion object {
        const val DEFAULT_BASE_URL = "https://api.deepseek.com"
        const val DEFAULT_MODEL = "deepseek-flash"
    }
}

private val Context.djSemanticDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "euphoria_dj_semantic"
)

@Singleton
class DjSemanticPreferences internal constructor(
    private val dataStore: DataStore<Preferences>
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context.djSemanticDataStore)

    private object Keys {
        val API_KEY = stringPreferencesKey("deepseek_api_key")
        val BASE_URL = stringPreferencesKey("deepseek_base_url")
        val MODEL = stringPreferencesKey("deepseek_model")
    }

    val configFlow: Flow<DeepSeekConfig> = dataStore.data
        .map { prefs ->
            DeepSeekConfig(
                apiKey = prefs[Keys.API_KEY].orEmpty().trim(),
                baseUrl = prefs[Keys.BASE_URL]?.trim().orEmpty()
                    .ifEmpty { DeepSeekConfig.DEFAULT_BASE_URL },
                model = prefs[Keys.MODEL]?.trim().orEmpty()
                    .ifEmpty { DeepSeekConfig.DEFAULT_MODEL }
            )
        }
        .distinctUntilChanged()

    suspend fun getConfig(): DeepSeekConfig = configFlow.first()

    suspend fun setApiKey(apiKey: String) {
        dataStore.edit { prefs ->
            val cleaned = apiKey.trim()
            if (cleaned.isEmpty()) prefs.remove(Keys.API_KEY) else prefs[Keys.API_KEY] = cleaned
        }
    }

    suspend fun setBaseUrl(baseUrl: String) {
        dataStore.edit { prefs ->
            val cleaned = baseUrl.trim().trimEnd('/')
            if (cleaned.isEmpty()) {
                prefs.remove(Keys.BASE_URL)
            } else {
                prefs[Keys.BASE_URL] = cleaned
            }
        }
    }

    suspend fun setModel(model: String) {
        dataStore.edit { prefs ->
            val cleaned = model.trim()
            if (cleaned.isEmpty()) prefs.remove(Keys.MODEL) else prefs[Keys.MODEL] = cleaned
        }
    }
}
