package com.watchtalk.wear.haptics

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

interface WristHaptics {
    fun onCallConnected()
    fun onApprovalStaged(voiceApprovable: Boolean)
    fun onApprovalDecisionTap()
    fun onApprovalResult(ok: Boolean)
}

object NoOpWristHaptics : WristHaptics {
    override fun onCallConnected() = Unit
    override fun onApprovalStaged(voiceApprovable: Boolean) = Unit
    override fun onApprovalDecisionTap() = Unit
    override fun onApprovalResult(ok: Boolean) = Unit
}

class AndroidWristHaptics(context: Context) : WristHaptics {
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Vibrator::class.java)
    }

    override fun onCallConnected() {
        vibrateEffect(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
    }

    override fun onApprovalStaged(voiceApprovable: Boolean) {
        // Double-tick for 1-tap wrist approval; distinct triple-pulse for phone Passkey tap.
        val timings = if (voiceApprovable) {
            longArrayOf(0L, 35L, 55L, 45L)
        } else {
            longArrayOf(0L, 30L, 45L, 30L, 45L, 65L)
        }
        val amplitudes = if (voiceApprovable) {
            intArrayOf(0, 190, 0, 255)
        } else {
            intArrayOf(0, 180, 0, 180, 0, 255)
        }
        vibrateWaveform(timings, amplitudes)
    }

    override fun onApprovalDecisionTap() {
        vibrateEffect(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
    }

    override fun onApprovalResult(ok: Boolean) {
        if (ok) {
            vibrateEffect(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
        } else {
            vibrateWaveform(longArrayOf(0L, 60L, 50L, 80L), intArrayOf(0, 220, 0, 255))
        }
    }

    private fun vibrateEffect(effect: VibrationEffect) {
        runCatching {
            if (vibrator?.hasVibrator() == true) vibrator.vibrate(effect)
        }
    }

    private fun vibrateWaveform(timings: LongArray, amplitudes: IntArray) {
        runCatching {
            val v = vibrator ?: return
            if (!v.hasVibrator()) return
            val effect = if (v.hasAmplitudeControl()) {
                VibrationEffect.createWaveform(timings, amplitudes, -1)
            } else {
                VibrationEffect.createWaveform(timings, -1)
            }
            v.vibrate(effect)
        }
    }
}
