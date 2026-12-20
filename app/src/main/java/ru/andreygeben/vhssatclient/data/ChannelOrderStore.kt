package ru.andreygeben.vhssatclient.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.channelOrderDataStore by preferencesDataStore(name = "channel_order_prefs")

/**
 * User's personal channel order, stored on this TV.
 *
 * A full ordered ID list is kept per server URL. Unknown/new server channels are
 * appended in server order by [applyChannelOrder]; removed IDs are ignored.
 */
class ChannelOrderStore(private val context: Context) {
    private val key = stringPreferencesKey("orders_json")
    private val json = Json { ignoreUnknownKeys = true }

    private fun serverKey(baseUrl: String): String = baseUrl.trimEnd('/')

    suspend fun load(baseUrl: String): List<Int> {
        return try {
            val raw = context.channelOrderDataStore.data.first()[key] ?: return emptyList()
            val all = json.decodeFromString<Map<String, List<Int>>>(raw)
            all[serverKey(baseUrl)] ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun save(baseUrl: String, orderedIds: List<Int>) {
        context.channelOrderDataStore.edit { prefs ->
            val current = try {
                prefs[key]?.let { json.decodeFromString<Map<String, List<Int>>>(it) } ?: emptyMap()
            } catch (_: Exception) {
                emptyMap()
            }
            val updated = current.toMutableMap()
            updated[serverKey(baseUrl)] = orderedIds.distinct()
            prefs[key] = json.encodeToString(updated)
        }
    }
}

/**
 * Put channels in the user's saved order without losing fresh server data.
 * Missing/deleted IDs disappear; newly discovered channels follow at the end
 * in the order supplied by the server.
 */
fun applyChannelOrder(channels: List<Channel>, orderedIds: List<Int>): List<Channel> {
    if (orderedIds.isEmpty()) return channels
    val byId = channels.associateBy { it.id }
    val result = ArrayList<Channel>(channels.size)
    val seen = HashSet<Int>()
    for (id in orderedIds) {
        val channel = byId[id] ?: continue
        if (seen.add(id)) result.add(channel)
    }
    for (channel in channels) {
        if (seen.add(channel.id)) result.add(channel)
    }
    return result
}
