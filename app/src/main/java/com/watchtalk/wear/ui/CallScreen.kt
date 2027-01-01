package com.watchtalk.wear.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.wear.compose.foundation.lazy.AutoCenteringParams
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material.CompactButton
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Text
import com.watchtalk.wear.network.ComplicationsSnapshot
import com.watchtalk.wear.protocol.ServerMessage
import com.watchtalk.wear.session.CallFailure
import com.watchtalk.wear.session.ServerStatusController
import com.watchtalk.wear.session.SessionController

private val WatchGreen = Color(0xFF34C759)
private val WatchRed = Color(0xFFFF3B30)
private val WatchOrange = Color(0xFFFF9500)
private val WatchBlue = Color(0xFF0A84FF)
private val WatchCyan = Color(0xFF5AC8FA)
private val WatchSubtle = Color(0xFF8E8E93)

@Composable
fun CallScreen(
    phase: SessionController.Phase,
    isMuted: Boolean,
    transcript: String?,
    routeInfo: ServerMessage.AgentRoute? = null,
    stagedApproval: ServerMessage.ApprovalStaged? = null,
    stagedApprovalQueueSize: Int = if (stagedApproval != null) 1 else 0,
    isDecidingApproval: Boolean = false,
    approvalFeedback: String? = null,
    voicemailCount: Int,
    serverStatus: ServerStatusController.Status,
    pairedUser: String? = null,
    complicationSnapshot: ComplicationsSnapshot? = null,
    isConfigured: Boolean = true,
    onStart: () -> Unit,
    onEnd: () -> Unit,
    onToggleMute: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPairWatch: () -> Unit = {},
    onOpenVoicemails: () -> Unit,
    onApproveStaged: (String) -> Unit = {},
    onRejectStaged: (String) -> Unit = {},
    onDismissPasskeyNotice: (String) -> Unit = {},
) {
    val canEditSettings = phase == SessionController.Phase.Idle || phase is SessionController.Phase.Failed
    val listState = rememberScalingLazyListState(initialCenterItemIndex = 0)

    Box(modifier = Modifier.fillMaxSize()) {
        // Rotary-crown scrollable column so Mute/End/approvals never clip on 192dp round bezels.
        ScalingLazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            autoCentering = AutoCenteringParams(itemIndex = 0),
        ) {
            if (canEditSettings) {
                item(key = "settings_btn") {
                    CompactButton(
                        onClick = onOpenSettings,
                        colors = ButtonDefaults.secondaryButtonColors(),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = "Settings",
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            when (phase) {
                SessionController.Phase.Idle -> {
                    if (!isConfigured) {
                        item(key = "pair_cta") {
                            PairWatchPrimaryChip(onClick = onOpenPairWatch)
                        }
                    } else {
                        if (complicationSnapshot != null || pairedUser != null) {
                            item(key = "idle_hud") {
                                IdleEluvixHudCard(
                                    pairedUser = pairedUser,
                                    snapshot = complicationSnapshot,
                                )
                            }
                        }
                        if (voicemailCount > 0) {
                            item(key = "voicemail") {
                                VoicemailBanner(voicemailCount = voicemailCount, onClick = onOpenVoicemails)
                            }
                        }
                        item(key = "start") {
                            StartCallChip(onClick = onStart)
                        }
                    }
                    item(key = "status") {
                        ServerStatusRow(status = serverStatus)
                    }
                }

                is SessionController.Phase.Failed -> {
                    item(key = "failure") {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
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
                                    fontSize = 12.sp,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    if (!isConfigured) {
                        item(key = "pair_cta") {
                            PairWatchPrimaryChip(onClick = onOpenPairWatch)
                        }
                    } else {
                        if (voicemailCount > 0) {
                            item(key = "voicemail") {
                                VoicemailBanner(voicemailCount = voicemailCount, onClick = onOpenVoicemails)
                            }
                        }
                        item(key = "start") {
                            StartCallChip(onClick = onStart)
                        }
                    }
                    item(key = "status") {
                        ServerStatusRow(status = serverStatus)
                    }
                }

                SessionController.Phase.Starting -> {
                    item(key = "starting") { CallProgressState(title = "Starting…") }
                    item(key = "end") { EndCallButton(onClick = onEnd) }
                }

                SessionController.Phase.Connecting -> {
                    item(key = "connecting") { CallProgressState(title = "Connecting…") }
                    item(key = "end") { EndCallButton(onClick = onEnd) }
                }

                is SessionController.Phase.Active -> {
                    if (routeInfo != null) {
                        item(key = "route") { RouteBadge(routeInfo = routeInfo) }
                    }
                    if (stagedApproval != null) {
                        item(key = "approval") {
                            StagedApprovalBanner(
                                stagedApproval = stagedApproval,
                                queueSize = stagedApprovalQueueSize,
                                isDeciding = isDecidingApproval,
                                onApprove = { onApproveStaged(stagedApproval.approvalId) },
                                onReject = { onRejectStaged(stagedApproval.approvalId) },
                                onDismissPasskey = { onDismissPasskeyNotice(stagedApproval.approvalId) },
                            )
                        }
                    }
                    if (!approvalFeedback.isNullOrBlank()) {
                        item(key = "approval_feedback") {
                            ApprovalFeedbackPill(message = approvalFeedback)
                        }
                    }
                    item(key = "active_status") {
                        ActiveCallIndicator(
                            activity = phase.activity,
                            isMuted = isMuted,
                            transcript = transcript,
                        )
                    }
                    item(key = "controls") {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(top = 4.dp),
                        ) {
                            MuteCallButton(isMuted = isMuted, onClick = onToggleMute)
                            EndCallButton(onClick = onEnd)
                        }
                    }
                }

                SessionController.Phase.Ending -> {
                    item(key = "ending") { CallProgressState(title = "Ending…") }
                }
            }
        }

        PositionIndicator(
            scalingLazyListState = listState,
            modifier = Modifier.align(Alignment.CenterEnd),
        )
    }
}

@Composable
private fun PairWatchPrimaryChip(onClick: () -> Unit) {
    Chip(
        onClick = onClick,
        colors = ChipDefaults.primaryChipColors(
            backgroundColor = WatchBlue,
            contentColor = Color.White,
        ),
        modifier = Modifier
            .fillMaxWidth(0.9f)
            .heightIn(min = 48.dp),
        label = {
            Text(
                text = "Pair Pixel Watch",
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

@Composable
private fun IdleEluvixHudCard(
    pairedUser: String?,
    snapshot: ComplicationsSnapshot?,
) {
    val shieldColor = when (snapshot?.clusterShield?.lowercase()) {
        "red" -> WatchRed
        "amber" -> WatchOrange
        else -> WatchGreen
    }
    val handle = pairedUser?.takeIf { it.isNotBlank() }
        ?: snapshot?.tenantId?.takeIf { it.isNotBlank() }
        ?: "eluvix"
    val pending = snapshot?.pendingApprovals ?: 0

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier
            .fillMaxWidth(0.92f)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.08f))
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(shieldColor),
            )
            Text(
                text = "@$handle",
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (pending > 0) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(WatchOrange.copy(alpha = 0.22f))
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = "$pending tap",
                        color = WatchOrange,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
            }
        }
        val next = snapshot?.nextCommitment?.takeIf { it.isNotBlank() }
        if (next != null) {
            Text(
                text = next,
                color = WatchSubtle,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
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
            .heightIn(min = 48.dp),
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
            .heightIn(min = 48.dp),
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
            fontSize = 12.sp,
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
private fun ActiveCallIndicator(
    activity: SessionController.Activity,
    isMuted: Boolean,
    transcript: String?,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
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
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
        } else if (!transcript.isNullOrBlank()) {
            Text(
                text = transcript,
                color = WatchSubtle,
                fontSize = 12.sp,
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

@Composable
private fun ApprovalFeedbackPill(message: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.12f))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(
            text = message,
            color = Color.White,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Compact wrist banner for a server-staged approval (Phase 8 / 8.1).
 *
 * Voice-approvable kinds (`file-issue`, `run-report`, `delegate-work`,
 * `reminder-complete`) get one-tap Approve/Reject pills with duplicate-tap lock.
 * Everything else (`NEVER_VOICE_KINDS`) shows an amber passkey badge and a
 * local Dismiss pill — never an Approve button.
 */
@Composable
private fun StagedApprovalBanner(
    stagedApproval: ServerMessage.ApprovalStaged,
    queueSize: Int,
    isDeciding: Boolean,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    onDismissPasskey: () -> Unit,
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
        if (queueSize > 1) {
            Text(
                text = "1 of $queueSize",
                color = WatchSubtle,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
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
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
        if (stagedApproval.voiceApprovable) {
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Chip(
                    enabled = !isDeciding,
                    onClick = onApprove,
                    colors = ChipDefaults.primaryChipColors(
                        backgroundColor = WatchGreen,
                        contentColor = Color.Black,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    label = {
                        Text(
                            text = if (isDeciding) "Sending…" else "Approve",
                            color = Color.Black,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    },
                )
                Chip(
                    enabled = !isDeciding,
                    onClick = onReject,
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    label = {
                        Text(
                            text = "Reject",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    },
                )
            }
        } else {
            // Passkey kinds cannot be approved from the wrist, but a
            // rejection needs no passkey (brain decide route), so offer
            // Reject alongside the local-only Dismiss.
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Chip(
                    enabled = !isDeciding,
                    onClick = onReject,
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    label = {
                        Text(
                            text = if (isDeciding) "Sending…" else "Reject",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    },
                )
                Chip(
                    onClick = onDismissPasskey,
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    label = {
                        Text(
                            text = "Dismiss",
                            color = WatchSubtle,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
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
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}
