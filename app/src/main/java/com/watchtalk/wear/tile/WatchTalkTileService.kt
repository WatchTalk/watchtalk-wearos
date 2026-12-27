package com.watchtalk.wear.tile

import android.content.Context
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.DimensionBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material.ChipColors
import androidx.wear.protolayout.material.Colors
import androidx.wear.protolayout.material.CompactChip
import androidx.wear.protolayout.material.Text
import androidx.wear.protolayout.material.Typography
import androidx.wear.protolayout.material.layouts.PrimaryLayout
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import com.watchtalk.wear.MainActivity
import com.watchtalk.wear.WatchTalkApplication
import com.watchtalk.wear.network.ComplicationsSnapshot
import com.watchtalk.wear.settings.ServerConfigResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Standalone Wear OS Glance Tile for Eluvix / WatchTalk (Phase 8.1).
 *
 * Shows paired tenant handle, Cluster Shield status, pending tap count, next
 * commitment, and a 1-tap primary chip ("Talk" or "Pair Watch").
 */
class WatchTalkTileService : TileService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onTileRequest(
        requestParams: RequestBuilders.TileRequest,
    ): ListenableFuture<TileBuilders.Tile> = serviceScope.future {
        val container = (application as? WatchTalkApplication)?.container
        val config = (container?.settings?.configuration() as? ServerConfigResult.Success)?.config
        val pairedUser = container?.settings?.pairedUser?.value

        val snapshot: ComplicationsSnapshot? = if (config != null) {
            val fetched = withTimeoutOrNull(FETCH_TIMEOUT_MS) {
                runCatching { container.api.complications(config) }.getOrNull()
            }
            if (fetched != null) {
                container.complicationStore.save(fetched)
                fetched
            } else {
                container.complicationStore.load()
            }
        } else {
            null
        }

        val layoutElement = buildEluvixTileLayout(
            context = applicationContext,
            deviceConfig = requestParams.deviceConfiguration,
            isPaired = config != null,
            pairedUser = pairedUser,
            snapshot = snapshot,
        )

        val timeline = TimelineBuilders.Timeline.Builder()
            .addTimelineEntry(
                TimelineBuilders.TimelineEntry.Builder()
                    .setLayout(
                        LayoutElementBuilders.Layout.Builder()
                            .setRoot(layoutElement)
                            .build(),
                    )
                    .build(),
            )
            .build()

        TileBuilders.Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            .setFreshnessIntervalMillis(FRESHNESS_INTERVAL_MS)
            .setTileTimeline(timeline)
            .build()
    }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest,
    ): ListenableFuture<ResourceBuilders.Resources> = serviceScope.future {
        ResourceBuilders.Resources.Builder()
            .setVersion(RESOURCES_VERSION)
            .build()
    }

    companion object {
        const val RESOURCES_VERSION = "1"
        const val FRESHNESS_INTERVAL_MS = 300_000L
        const val FETCH_TIMEOUT_MS = 2_500L

        fun requestTileUpdate(context: Context) {
            runCatching {
                getUpdater(context.applicationContext).requestUpdate(WatchTalkTileService::class.java)
            }
        }
    }
}

private const val COLOR_GREEN = 0xFF34C759.toInt()
private const val COLOR_AMBER = 0xFFFF9500.toInt()
private const val COLOR_RED = 0xFFFF3B30.toInt()
private const val COLOR_BLUE = 0xFF0A84FF.toInt()
private const val COLOR_BLACK = 0xFF000000.toInt()
private const val COLOR_WHITE = 0xFFFFFFFF.toInt()
private const val COLOR_SUBTLE = 0xFFB0B0B8.toInt()

/**
 * Pure ProtoLayout builder extracted for deterministic JUnit testing without
 * requiring a live Wear OS emulator.
 */
internal fun buildEluvixTileLayout(
    context: Context,
    deviceConfig: DeviceParametersBuilders.DeviceParameters,
    isPaired: Boolean,
    pairedUser: String?,
    snapshot: ComplicationsSnapshot?,
    packageName: String = context.packageName,
): LayoutElementBuilders.LayoutElement {
    val actionName = if (isPaired) {
        MainActivity.ACTION_START_CALL
    } else {
        MainActivity.ACTION_OPEN_PAIRING
    }

    val launchActivity = ActionBuilders.AndroidActivity.Builder()
        .setPackageName(packageName)
        .setClassName(MainActivity::class.java.name)
        .addKeyToExtraMapping(
            MainActivity.EXTRA_TILE_ACTION,
            ActionBuilders.AndroidStringExtra.Builder().setValue(actionName).build(),
        )
        .build()

    val clickable = ModifiersBuilders.Clickable.Builder()
        .setId(if (isPaired) "start_call" else "open_pairing")
        .setOnClick(
            ActionBuilders.LaunchAction.Builder()
                .setAndroidActivity(launchActivity)
                .build(),
        )
        .build()

    val primaryLabelText = if (isPaired) {
        "Eluvix${pairedUser?.takeIf { it.isNotBlank() }?.let { " · @$it" }.orEmpty()}"
    } else {
        "WatchTalk · Eluvix"
    }

    val contentElement: LayoutElementBuilders.LayoutElement = if (!isPaired) {
        Text.Builder(context, "Pair with a 6-char code from your phone or web cockpit")
            .setTypography(Typography.TYPOGRAPHY_CAPTION1)
            .setColor(argb(COLOR_SUBTLE))
            .setMaxLines(3)
            .build()
    } else {
        val shieldKey = snapshot?.clusterShield?.lowercase().orEmpty()
        val (shieldLabel, shieldColor) = when (shieldKey) {
            "red" -> "SHIELD ALERT" to COLOR_RED
            "amber" -> "SHIELD WARN" to COLOR_AMBER
            else -> "SHIELD OK" to COLOR_GREEN
        }
        val pending = snapshot?.pendingApprovals ?: 0
        val pendingText = if (pending > 0) " · $pending tap" else " · 0 pending"
        val commitmentText = snapshot?.nextCommitment?.takeIf { it.isNotBlank() }
            ?: if (snapshot != null) "All clear" else "Ready"

        LayoutElementBuilders.Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setWidth(DimensionBuilders.expand())
            .addContent(
                Text.Builder(context, "$shieldLabel$pendingText")
                    .setTypography(Typography.TYPOGRAPHY_CAPTION1)
                    .setColor(argb(shieldColor))
                    .setMaxLines(1)
                    .build(),
            )
            .addContent(
                LayoutElementBuilders.Spacer.Builder()
                    .setHeight(DimensionBuilders.dp(6f))
                    .build(),
            )
            .addContent(
                Text.Builder(context, commitmentText)
                    .setTypography(Typography.TYPOGRAPHY_BODY2)
                    .setColor(argb(COLOR_WHITE))
                    .setMaxLines(2)
                    .build(),
            )
            .build()
    }

    val chipColors = if (isPaired) {
        ChipColors(argb(COLOR_GREEN), argb(COLOR_BLACK))
    } else {
        ChipColors(argb(COLOR_BLUE), argb(COLOR_WHITE))
    }

    val primaryChip = CompactChip.Builder(
        context,
        if (isPaired) "Talk" else "Pair Watch",
        clickable,
        deviceConfig,
    )
        .setChipColors(chipColors)
        .build()

    return PrimaryLayout.Builder(deviceConfig)
        .setResponsiveContentInsetEnabled(true)
        .setPrimaryLabelTextContent(
            Text.Builder(context, primaryLabelText)
                .setTypography(Typography.TYPOGRAPHY_CAPTION2)
                .setColor(argb(Colors.DEFAULT.primary))
                .setMaxLines(1)
                .build(),
        )
        .setContent(contentElement)
        .setPrimaryChipContent(primaryChip)
        .build()
}
