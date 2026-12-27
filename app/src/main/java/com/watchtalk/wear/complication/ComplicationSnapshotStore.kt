package com.watchtalk.wear.complication

import android.content.ComponentName
import android.content.Context
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import com.watchtalk.wear.network.ComplicationsSnapshot
import com.watchtalk.wear.settings.PreferencesStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Persists the latest watch-face complication snapshot (Phase 8 / 8.1) so the
 * complication data source, Tile, and Idle HUD can render instantly and fall
 * back to the cached values when a refresh fetch times out or the watch is offline.
 *
 * The snapshot is tenant-scoped data: [com.watchtalk.wear.settings.ServerSettings]
 * purges [KEY] whenever the paired tenant changes or is removed.
 */
class ComplicationSnapshotStore(
    private val prefs: PreferencesStore,
) {
    private val json = Json { ignoreUnknownKeys = true }

    private val _snapshot = MutableStateFlow<ComplicationsSnapshot?>(load())
    val snapshot: StateFlow<ComplicationsSnapshot?> = _snapshot.asStateFlow()

    fun save(snapshot: ComplicationsSnapshot) {
        prefs.putString(KEY, json.encodeToString(snapshot))
        _snapshot.value = snapshot
    }

    fun load(): ComplicationsSnapshot? {
        val raw = prefs.getString(KEY) ?: return null
        return try {
            json.decodeFromString<ComplicationsSnapshot>(raw)
        } catch (_: Exception) {
            null
        }
    }

    fun clear() {
        prefs.putString(KEY, null)
        _snapshot.value = null
    }

    fun refreshFromPrefs() {
        _snapshot.value = load()
    }

    companion object {
        const val KEY = "watchtalk.complication.snapshot.v1"

        /**
         * Asks the system to re-request complication data for every watch face
         * using [WatchTalkComplicationService]. Best-effort: safe to call from
         * unit tests and before any watch face has bound the data source.
         */
        fun requestWatchFaceUpdate(context: Context) {
            runCatching {
                ComplicationDataSourceUpdateRequester.create(
                    context,
                    ComponentName(context, WatchTalkComplicationService::class.java),
                ).requestUpdateAll()
            }
        }
    }
}
