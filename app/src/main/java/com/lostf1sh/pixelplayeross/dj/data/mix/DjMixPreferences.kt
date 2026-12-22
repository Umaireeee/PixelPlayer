package com.lostf1sh.pixelplayeross.dj.data.mix

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.lostf1sh.pixelplayeross.dj.domain.TransitionPreset
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

data class DjMixConfig(
    val autoMixEnabled: Boolean = true,
    val transitionPreset: TransitionPreset = TransitionPreset.AUTO,
    val bassSwapEnabled: Boolean = true,
    val lufsMatchEnabled: Boolean = true
)

private val Context.djMixDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "euphoria_dj_mix"
)

@Singleton
class DjMixPreferences internal constructor(
    private val dataStore: DataStore<Preferences>
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context.djMixDataStore)

    private object Keys {
        val AUTO_MIX_ENABLED = booleanPreferencesKey("auto_mix_enabled")
        val TRANSITION_PRESET = stringPreferencesKey("transition_preset")
        val BASS_SWAP_ENABLED = booleanPreferencesKey("bass_swap_enabled")
        val LUFS_MATCH_ENABLED = booleanPreferencesKey("lufs_match_enabled")
    }

    val configFlow: Flow<DjMixConfig> = dataStore.data
        .map { prefs ->
            val presetName = prefs[Keys.TRANSITION_PRESET]
            val preset = TransitionPreset.entries.firstOrNull { it.name == presetName }
                ?: TransitionPreset.AUTO
            DjMixConfig(
                autoMixEnabled = prefs[Keys.AUTO_MIX_ENABLED] ?: true,
                transitionPreset = preset,
                bassSwapEnabled = prefs[Keys.BASS_SWAP_ENABLED] ?: true,
                lufsMatchEnabled = prefs[Keys.LUFS_MATCH_ENABLED] ?: true
            )
        }
        .distinctUntilChanged()

    suspend fun setAutoMixEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.AUTO_MIX_ENABLED] = enabled }
    }

    suspend fun setTransitionPreset(preset: TransitionPreset) {
        dataStore.edit { it[Keys.TRANSITION_PRESET] = preset.name }
    }

    suspend fun setBassSwapEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.BASS_SWAP_ENABLED] = enabled }
    }

    suspend fun setLufsMatchEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.LUFS_MATCH_ENABLED] = enabled }
    }
}
