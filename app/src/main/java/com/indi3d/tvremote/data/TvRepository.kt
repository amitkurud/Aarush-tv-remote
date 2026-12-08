package com.indi3d.tvremote.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "tvs")

class TvRepository(private val context: Context) {
    private val key = stringPreferencesKey("saved_tvs")
    private val lastKey = stringPreferencesKey("last_host")

    val savedTvs: Flow<List<SavedTv>> = context.dataStore.data.map { SavedTvCodec.decode(it[key].orEmpty()) }
    val lastHost: Flow<String?> = context.dataStore.data.map { it[lastKey] }

    /** Adds the TV, or updates the one with the same host. */
    suspend fun upsert(tv: SavedTv) = context.dataStore.edit { prefs ->
        val list = SavedTvCodec.decode(prefs[key].orEmpty()).filterNot { it.host == tv.host } + tv
        prefs[key] = SavedTvCodec.encode(list)
    }

    suspend fun changeHost(change: HostChange) = context.dataStore.edit { prefs ->
        val list = SavedTvCodec.decode(prefs[key].orEmpty()).map { if (it.host == change.old) change.updated else it }
        prefs[key] = SavedTvCodec.encode(list)
        if (prefs[lastKey] == change.old) prefs[lastKey] = change.updated.host
    }

    suspend fun remove(host: String) = context.dataStore.edit { prefs ->
        prefs[key] = SavedTvCodec.encode(SavedTvCodec.decode(prefs[key].orEmpty()).filterNot { it.host == host })
    }

    suspend fun setLastHost(host: String) = context.dataStore.edit { it[lastKey] = host }
}
