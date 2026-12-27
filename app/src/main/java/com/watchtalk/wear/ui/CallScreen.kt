package com.watchtalk.wear.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material.CompactButton
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import com.watchtalk.wear.protocol.ServerMessage
import com.watchtalk.wear.session.CallFailure
import com.watchtalk.wear.session.ServerStatusController
import com.watchtalk.wear.session.SessionController

private val WatchGreen = Color(0xFF34C759)
private val WatchRed = Color(0xFFFF3B30)
private val WatchOrange = Color(0xFFFF9500)
private val WatchCyan = Color(0xFF5AC8FA)
private val WatchSubtle = Color(0xFF8E8E93)

@Composable
fun CallScreen(
    phase: SessionController.Phase,
    isMuted: Boolean,
    transcript: String?,
    routeInfo: ServerMessage.AgentRoute? = null,
    stagedApproval: ServerMessage.ApprovalStaged? = null,
    voicemailCount: Int,
    serverStatus: ServerStatusController.Status,
    onStart: () -> Unit,
    onEnd: () -> Unit,
    onToggleMute: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenVoicemails: () -> Unit,
    onApproveStaged: (String) -> Unit = {},
    onRejectStaged: (String) -> Unit = {},
) {
    val canEditSettings = phase == SessionController.Phase.Idle || phase is SessionController.Phase.Failed

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 18.dp),
    ) {
        if (canEditSettings) {
            CompactButton(
                onClick = onOpenSettings,
                colors = ButtonDefaults.secondaryButtonColors(),
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                Icon(
                    imageVector = Icons.Default.Settings,
                    contentDescription = "Settings",
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.Center)
                .padding(top = if (canEditSettings) 22.dp else 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            when (phase) {
                SessionController.Phase.Idle -> {
                    VoicemailBanner(voicemailCount = voicemailCount, onClick = onOpenVoicemails)
                    StartCallChip(onClick = onStart)
                    ServerStatusRow(status = serverStatus)
                }

                is SessionController.Phase.Failed -> {
                    Text(
                        text = phase.failure.message,
                        color = WatchRed,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!phase.detail.isNullOrBlank()) {
                        Text(
                            text = phase.detail,
                            color = WatchSubtle,
                            fontSize = 10.sp,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                        )
                    }
                    VoicemailBanner(voicemailCount = voicemailCount, onClick = onOpenVoicemails)
                    StartCallChip(onClick = onStart)
                    ServerStatusRow(status = serverStatus)
                }

                SessionController.Phase.Starting -> {
                    CallProgressState(title = "Starting…")
                    EndCallButton(onClick = onEnd)
                }

                SessionController.Phase.Connecting -> {
                    CallProgressState(title = "Connecting…")
                    EndCallButton(onClick = onEnd)
                }

                is SessionController.Phase.Active -> {
                    ActiveCallStatus(
                        activity = phase.activity,
                        isMuted = isMuted,
                        transcript = transcript,
                        routeInfo = routeInfo,
                        stagedApproval = stagedApproval,
                        onApproveStaged = onApproveStaged,
                        onRejectStaged = onRejectStaged,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MuteCallButton(isMuted = isMuted, onClick = onToggleMute)
                        EndCallButton(onClick = onEnd)
                    }
                }

                SessionController.Phase.Ending -> {
                    CallProgressState(title = "Ending…")
                }
            }
        }
    }
}

@Composable
private fun VoicemailBanner(
    voicemailCount: Int,
    onClick: () -> Unit,
) {
    if (voicemailCount <= 0) return
    val label = if (voicemailCount == 1) "1 voicemail" else "$voicemailCount voicemails"
    Chip(
        onClick = onClick,
        colors = ChipDefaults.secondaryChipColors(),
        modifier = Modifier
            .fillMaxWidth(0.88f)
            .height(34.dp),
        icon = {
            Icon(
                imageVector = Icons.Default.Email,
                contentDescription = null,
                modifier = Modifier.size(15.dp),
            )
        },
        label = {
            Text(
                text = label,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

@Composable
private fun StartCallChip(onClick: () -> Unit) {
    Chip(
        onClick = onClick,
        colors = ChipDefaults.primaryChipColors(
            backgroundColor = WatchGreen,
            contentColor = Color.Black,
        ),
        modifier = Modifier
            .fillMaxWidth(0.82f)
            .height(44.dp),
        icon = {
            Icon(
                imageVector = Icons.Default.Call,
                contentDescription = null,
                tint = Color.Black,
                modifier = Modifier.size(18.dp),
            )
        },
        label = {
            Text(
                text = "Start",
                color = Color.Black,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
            )
        },
    )
}

@Composable
private fun MuteCallButton(
    isMuted: Boolean,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        colors = if (isMuted) {
            ButtonDefaults.primaryButtonColors(
                backgroundColor = WatchOrange,
                contentColor = Color.Black,
            )
        } else {
            ButtonDefaults.secondaryButtonColors()
        },
        modifier = Modifier.size(48.dp),
    ) {
        Text(
            text = if (isMuted) "Unmute" else "Mute",
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun EndCallButton(onClick: () -> Unit) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.primaryButtonColors(
            backgroundColor = WatchRed,
            contentColor = Color.White,
        ),
        modifier = Modifier.size(48.dp),
    ) {
        Icon(
            imageVector = Icons.Default.Close,
            contentDescription = "End call",
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
private fun CallProgressState(title: String) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.5.dp)
        Text(
            text = title,
            style = MaterialTheme.typography.body2,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ActiveCallStatus(
    activity: SessionController.Activity,
    isMuted: Boolean,
    transcript: String?,
    routeInfo: ServerMessage.AgentRoute?,
    stagedApproval: ServerMessage.ApprovalStaged? = null,
    onApproveStaged: (String) -> Unit = {},
    onRejectStaged: (String) -> Unit = {},
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (routeInfo != null) {
            RouteBadge(routeInfo = routeInfo)
        }
        if (stagedApproval != null) {
            StagedApprovalBanner(
                stagedApproval = stagedApproval,
                onApprove = { onApproveStaged(stagedApproval.approvalId) },
                onReject = { onRejectStaged(stagedApproval.approvalId) },
            )
        }
        when (activity) {
            SessionController.Activity.RECONNECTING -> {
                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                Text(text = "Reconnecting…", fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }

            SessionController.Activity.AGENT_SPEAKING -> {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(WatchGreen),
                )
                Text(
                    text = "Agent speaking",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = WatchGreen,
                )
            }

            SessionController.Activity.LISTENING -> {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(Color.White),
                )
                Text(
                    text = "Listening",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }

        if (isMuted) {
            Text(
                text = "Muted",
                color = WatchOrange,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
        } else if (!transcript.isNullOrBlank()) {
            Text(
                text = transcript,
                color = WatchSubtle,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        }
    }
}

@Composable
private fun RouteBadge(routeInfo: ServerMessage.AgentRoute) {
    val accent = if (routeInfo.local) WatchGreen else WatchCyan
    val label = if (routeInfo.local) {
        "Local · $0.00"
    } else {
        "Cloud · ${routeInfo.model.ifBlank { routeInfo.upstream }}"
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(accent.copy(alpha = 0.16f))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(
            text = label,
            color = accent,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Compact wrist banner for a server-staged approval (Phase 8).
 *
 * Voice-approvable kinds (`file-issue`, `run-report`, `delegate-work`,
 * `reminder-complete`) get one-tap Approve/Reject pills without hanging up.
 * Everything else (`NEVER_VOICE_KINDS`) shows an amber passkey badge and no
 * wrist approve button: the hardware-UV passkey tap happens on the phone.
 */
@Composable
private fun StagedApprovalBanner(
    stagedApproval: ServerMessage.ApprovalStaged,
    onApprove: () -> Unit,
    onReject: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .fillMaxWidth(0.92f)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.08f))
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        if (!stagedApproval.voiceApprovable) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(WatchOrange.copy(alpha = 0.18f))
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text(
                    text = "Passkey tap on phone",
                    color = WatchOrange,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Text(
            text = stagedApproval.title,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
        if (stagedApproval.voiceApprovable) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Chip(
                    onClick = onApprove,
                    colors = ChipDefaults.primaryChipColors(
                        backgroundColor = WatchGreen,
                        contentColor = Color.Black,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(30.dp),
                    label = {
                        Text(
                            text = "Approve",
                            color = Color.Black,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    },
                )
                Chip(
                    onClick = onReject,
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier
                        .weight(1f)
                        .height(30.dp),
                    label = {
                        Text(
                            text = "Reject",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    },
                )
            }
        }
    }
}

@Composable
fun ServerStatusRow(status: ServerStatusController.Status) {
    val dotColor = when (status) {
        ServerStatusController.Status.Live -> WatchGreen
        is ServerStatusController.Status.Down -> WatchRed
        ServerStatusController.Status.Unknown,
        ServerStatusController.Status.NotConfigured -> WatchSubtle
    }
    val label = when (status) {
        ServerStatusController.Status.Live -> "Server live"
        is ServerStatusController.Status.Down -> status.reason
        ServerStatusController.Status.Unknown -> "Checking server…"
        ServerStatusController.Status.NotConfigured -> CallFailure.NOT_CONFIGURED.message
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = Modifier.padding(top = 2.dp),
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = label,
            color = WatchSubtle,
            fontSize = 11.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}
