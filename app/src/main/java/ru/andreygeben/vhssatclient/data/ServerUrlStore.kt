package ru.andreygeben.vhssatclient.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "server_prefs")

class ServerUrlStore(private val context: Context) {
    private val key = stringPreferencesKey("server_url")

    val serverUrl: Flow<String?> = context.dataStore.data.map { prefs ->
        prefs[key]
    }

    suspend fun saveUrl(url: String) {
        context.dataStore.edit { prefs ->
            prefs[key] = url
        }
    }

    suspend fun clear() {
        context.dataStore.edit { prefs ->
            prefs.remove(key)
        }
    }
}