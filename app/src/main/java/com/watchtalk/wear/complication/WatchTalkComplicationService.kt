package com.watchtalk.wear.complication

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.LongTextComplicationData
import androidx.wear.watchface.complications.data.MonochromaticImage
import androidx.wear.watchface.complications.data.MonochromaticImageComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.data.SmallImage
import androidx.wear.watchface.complications.data.SmallImageComplicationData
import androidx.wear.watchface.complications.data.SmallImageType
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import com.watchtalk.wear.MainActivity
import com.watchtalk.wear.R
import com.watchtalk.wear.WatchTalkApplication
import com.watchtalk.wear.network.ComplicationsSnapshot
import com.watchtalk.wear.settings.ServerConfigResult
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Watch-face complication that opens WatchTalk on its Start screen without
 * auto-starting a call (SPEC §4.6).
 *
 * Phase 8: `SHORT_TEXT` / `LONG_TEXT` render the Eluvix cluster shield,
 * pending-approval count, and next commitment from `GET /complications`,
 * fetched with a short timeout and falling back to the cached
 * [ComplicationSnapshotStore] snapshot. Unpaired watches keep the plain
 * "Talk" short text.
 */
class WatchTalkComplicationService : SuspendingComplicationDataSourceService() {

    override fun getPreviewData(type: ComplicationType): ComplicationData? =
        buildComplicationData(type, tapIntent = null, snapshot = cachedSnapshot())

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return buildComplicationData(request.complicationType, openIntent, freshSnapshot())
    }

    /**
     * Best-effort refresh: fetch within [FETCH_TIMEOUT_MS], persist on
     * success, and fall back to the cached snapshot on timeout/failure.
     * Returns null when unpaired so no tenant data renders on the face.
     */
    private suspend fun freshSnapshot(): ComplicationsSnapshot? {
        val container = (application as? WatchTalkApplication)?.container ?: return null
        val config = (container.settings.configuration() as? ServerConfigResult.Success)?.config
            ?: return null
        val store = ComplicationSnapshotStore(container.prefs)
        val fetched = withTimeoutOrNull(FETCH_TIMEOUT_MS) {
            runCatching { container.api.complications(config) }.getOrNull()
        }
        if (fetched != null) {
            store.save(fetched)
            return fetched
        }
        return store.load()
    }

    private fun cachedSnapshot(): ComplicationsSnapshot? {
        val container = (application as? WatchTalkApplication)?.container ?: return null
        if (container.settings.configuration() !is ServerConfigResult.Success) return null
        return ComplicationSnapshotStore(container.prefs).load()
    }

    private fun buildComplicationData(
        type: ComplicationType,
        tapIntent: PendingIntent?,
        snapshot: ComplicationsSnapshot?,
    ): ComplicationData? {
        val icon = Icon.createWithResource(this, R.drawable.ic_watchtalk)
        val monoImage = MonochromaticImage.Builder(icon).build()
        val description = PlainComplicationText.Builder(getString(R.string.app_name)).build()

        return when (type) {
            ComplicationType.SHORT_TEXT -> {
                if (snapshot == null) {
                    ShortTextComplicationData.Builder(
                        text = PlainComplicationText.Builder("Talk").build(),
                        contentDescription = description,
                    )
                        .setMonochromaticImage(monoImage)
                        .setTapAction(tapIntent)
                        .build()
                } else {
                    val shieldLabel = when (snapshot.clusterShield.lowercase()) {
                        "red" -> "ALRT"
                        "amber" -> "WARN"
                        else -> "OK"
                    }
                    val mainText = if (snapshot.pendingApprovals > 0) {
                        "${snapshot.pendingApprovals} tap"
                    } else {
                        snapshot.shortText.ifBlank { shieldLabel }
                    }
                    ShortTextComplicationData.Builder(
                        text = PlainComplicationText.Builder(mainText).build(),
                        contentDescription = description,
                    )
                        .setTitle(PlainComplicationText.Builder(shieldLabel).build())
                        .setMonochromaticImage(monoImage)
                        .setTapAction(tapIntent)
                        .build()
                }
            }

            ComplicationType.LONG_TEXT -> LongTextComplicationData.Builder(
                text = PlainComplicationText.Builder(
                    snapshot?.nextCommitment?.ifBlank { "All clear" } ?: "Tap to talk to Eluvix"
                ).build(),
                contentDescription = description,
            )
                .setTitle(
                    PlainComplicationText.Builder(
                        "Eluvix · ${(snapshot?.clusterShield ?: "ready").uppercase()}"
                    ).build()
                )
                .setMonochromaticImage(monoImage)
                .setTapAction(tapIntent)
                .build()

            ComplicationType.RANGED_VALUE -> {
                if (snapshot == null) {
                    RangedValueComplicationData.Builder(
                        value = 0f,
                        min = 0f,
                        max = 100f,
                        contentDescription = description,
                    )
                        .setText(PlainComplicationText.Builder("Talk").build())
                        .setMonochromaticImage(monoImage)
                        .setTapAction(tapIntent)
                        .build()
                } else {
                    val shieldLabel = when (snapshot.clusterShield.lowercase()) {
                        "red" -> "ALRT"
                        "amber" -> "WARN"
                        else -> "OK"
                    }
                    val gaugeValue = when (snapshot.clusterShield.lowercase()) {
                        "red" -> 15f
                        "amber" -> 50f
                        else -> 100f
                    }
                    val mainText = if (snapshot.pendingApprovals > 0) {
                        "${snapshot.pendingApprovals} tap"
                    } else {
                        snapshot.shortText.ifBlank { shieldLabel }
                    }
                    RangedValueComplicationData.Builder(
                        value = gaugeValue,
                        min = 0f,
                        max = 100f,
                        contentDescription = description,
                    )
                        .setTitle(PlainComplicationText.Builder(shieldLabel).build())
                        .setText(PlainComplicationText.Builder(mainText).build())
                        .setMonochromaticImage(monoImage)
                        .setTapAction(tapIntent)
                        .build()
                }
            }

            ComplicationType.MONOCHROMATIC_IMAGE -> MonochromaticImageComplicationData.Builder(
                monochromaticImage = monoImage,
                contentDescription = description,
            )
                .setTapAction(tapIntent)
                .build()

            ComplicationType.SMALL_IMAGE -> SmallImageComplicationData.Builder(
                smallImage = SmallImage.Builder(icon, SmallImageType.ICON).build(),
                contentDescription = description,
            )
                .setTapAction(tapIntent)
                .build()

            else -> null
        }
    }

    companion object {
        const val FETCH_TIMEOUT_MS = 2_500L
    }
}
