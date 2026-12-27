package com.watchtalk.wear

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.material.layouts.PrimaryLayout
import com.watchtalk.wear.network.ComplicationsSnapshot
import com.watchtalk.wear.tile.buildEluvixTileLayout
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TileAndNetworkConfigTest {

    private fun testContext(): Context {
        val resources = object : Resources(null, null, null) {
            private val config = Configuration()
            override fun getConfiguration(): Configuration = config
        }
        return object : ContextWrapper(null) {
            override fun getResources(): Resources = resources
            override fun getPackageName(): String = "com.watchtalk.wear"
        }
    }

    private fun testDeviceParameters(): DeviceParametersBuilders.DeviceParameters =
        DeviceParametersBuilders.DeviceParameters.Builder()
            .setScreenWidthDp(192)
            .setScreenHeightDp(192)
            .setScreenDensity(2.0f)
            .setFontScale(1.0f)
            .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_ROUND)
            .build()

    @Test
    fun buildEluvixTileLayoutUnpairedRendersPairWatchPrimaryLayout() {
        val layout = buildEluvixTileLayout(
            context = testContext(),
            deviceConfig = testDeviceParameters(),
            isPaired = false,
            pairedUser = null,
            snapshot = null,
            packageName = "com.watchtalk.wear",
        )
        assertNotNull(layout)
        assertTrue(layout is PrimaryLayout)
    }

    @Test
    fun buildEluvixTileLayoutPairedRendersShieldAndCommitmentPrimaryLayout() {
        val snapshot = ComplicationsSnapshot(
            clusterShield = "amber",
            pendingApprovals = 2,
            nextCommitment = "K3s scrub 4pm",
            shortText = "WARN",
            updatedAt = "2026-12-27T14:00:00Z",
            tenantId = "josh",
        )
        val layout = buildEluvixTileLayout(
            context = testContext(),
            deviceConfig = testDeviceParameters(),
            isPaired = true,
            pairedUser = "josh",
            snapshot = snapshot,
            packageName = "com.watchtalk.wear",
        )
        assertNotNull(layout)
        assertTrue(layout is PrimaryLayout)
    }
}
