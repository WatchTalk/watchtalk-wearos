package com.watchtalk.phone.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.watchtalk.phone.PhoneContainer
import com.watchtalk.phone.network.BrainApproval
import com.watchtalk.phone.network.BrainChatEvent
import com.watchtalk.phone.network.BrainProfile
import com.watchtalk.phone.network.BrainWorkOrder
import com.watchtalk.phone.network.PhoneCallController
import com.watchtalk.phone.protocol.EluvixDeepLink
import com.watchtalk.phone.protocol.PhoneWireProtocol
import com.watchtalk.phone.settings.PhoneSettings
import com.watchtalk.phone.wear.ConnectedWatchNode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

private val VoidBg = Color(0xFF050811)
private val CardBg = Color(0xFF0F172A)
private val Cyan = Color(0xFF0EA5E9)
private val Emerald = Color(0xFF10B981)
private val Amber = Color(0xFFF59E0B)
private val Crimson = Color(0xFFEF4444)
private val Subtle = Color(0xFF94A3B8)

private val EluvixColors = darkColorScheme(
    primary = Cyan,
    secondary = Emerald,
    tertiary = Amber,
    error = Crimson,
    background = VoidBg,
    surface = CardBg,
    onBackground = Color(0xFFE2E8F0),
    onSurface = Color(0xFFE2E8F0),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EluvixPhoneApp(
    container: PhoneContainer,
    pendingDeepLink: MutableStateFlow<EluvixDeepLink?>,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var selectedTab by remember { mutableIntStateOf(0) }
    var statusBanner by remember { mutableStateOf("") }
    var profile by remember { mutableStateOf<BrainProfile?>(null) }
    var briefing by remember { mutableStateOf("Connect to Eluvix Brain for live briefing.") }
    var approvals by remember { mutableStateOf<List<BrainApproval>>(emptyList()) }
    var workOrders by remember { mutableStateOf<List<BrainWorkOrder>>(emptyList()) }
    var connectedWatches by remember { mutableStateOf<List<ConnectedWatchNode>>(emptyList()) }

    val brainUrl by container.settings.brainUrl.collectAsState()
    val brainToken by container.settings.brainToken.collectAsState()
    val watchHost by container.settings.watchGatewayHost.collectAsState()
    val watchToken by container.settings.watchVoiceToken.collectAsState()
    val complications by container.complications.collectAsState()
    val deepLink by pendingDeepLink.collectAsState()

    val refreshBrain: () -> Unit = {
        scope.launch {
            connectedWatches = container.watchPairer.listConnectedWatches()
            if (brainToken.isBlank()) {
                profile = null
                return@launch
            }
            runCatching {
                val me = container.brainApi.getMe(brainUrl, brainToken)
                profile = me
                container.settings.saveTenantId(me.tenantId)
                runCatching { container.brainApi.getComplications(brainUrl, brainToken) }
                    .onSuccess { container.updateComplications(it) }
                runCatching { container.brainApi.getBriefingSummary(brainUrl, brainToken) }
                    .onSuccess { briefing = it }
                runCatching { container.brainApi.listPendingApprovals(brainUrl, brainToken) }
                    .onSuccess { approvals = it }
                runCatching { container.brainApi.listWorkOrders(brainUrl, brainToken) }
                    .onSuccess { workOrders = it }
            }.onFailure { err ->
                statusBanner = "Brain sync failed: ${err.message}"
            }
        }
    }

    LaunchedEffect(brainUrl, brainToken) {
        refreshBrain()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshBrain()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(deepLink) {
        val link = deepLink ?: return@LaunchedEffect
        pendingDeepLink.value = null
        when (link) {
            is EluvixDeepLink.Auth -> {
                val targetBrain = link.brainUrl ?: brainUrl
                val resolvedToken = when {
                    !link.code.isNullOrBlank() -> runCatching {
                        container.brainApi.redeemAuthCode(targetBrain, link.code)
                    }.getOrElse { err ->
                        statusBanner = "Sign-in code exchange failed: ${err.message}"
                        return@LaunchedEffect
                    }
                    !link.token.isNullOrBlank() -> link.token
                    else -> {
                        statusBanner = "Sign-in link missing code."
                        return@LaunchedEffect
                    }
                }
                container.settings.saveBrainAuth(link.brainUrl, resolvedToken)
                link.watchHost?.let { container.settings.saveWatchGatewayHost(it) }
                statusBanner = "Signed in to Eluvix Brain!"
                selectedTab = 1
                refreshBrain()
            }
            is EluvixDeepLink.PairWatch -> {
                val targetHost = link.watchHost ?: watchHost
                selectedTab = 3
                val res = container.watchPairer.pushPairingToWatches(targetHost, link.code)
                statusBanner = res.fold(
                    onSuccess = { count -> "Pushed pairing code to $count watch(es)!" },
                    onFailure = { err -> "Code ${PhoneWireProtocol.formatPairingCode(link.code)} ready (${err.message})" },
                )
            }
            EluvixDeepLink.StartCall -> selectedTab = 0
            is EluvixDeepLink.Approved -> {
                statusBanner = "Passkey approval completed."
                selectedTab = 2
                refreshBrain()
            }
        }
    }

    val micLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            container.callController.start()
        } else {
            statusBanner = "Microphone permission is required for voice calls."
        }
    }

    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {}

    fun startVoiceCall() {
        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (hasMic) {
            container.callController.start()
        } else {
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun openCustomTab(url: String) {
        runCatching {
            CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse(url))
        }.onFailure {
            statusBanner = "Open in browser: $url"
        }
    }

    val shieldColor = when (complications.clusterShield.lowercase()) {
        "red" -> Crimson
        "amber" -> Amber
        else -> Emerald
    }

    MaterialTheme(colorScheme = EluvixColors) {
        Scaffold(
            containerColor = VoidBg,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = VoidBg),
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(shieldColor)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = profile?.let { "Eluvix · @${it.tenantId}" } ?: "Eluvix Phone",
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp,
                            )
                        }
                    },
                    actions = {
                        if (approvals.isNotEmpty()) {
                            Surface(
                                color = Amber.copy(alpha = 0.2f),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.padding(end = 12.dp),
                            ) {
                                Text(
                                    text = "${approvals.size} pending",
                                    color = Amber,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                    },
                )
            },
            bottomBar = {
                NavigationBar(containerColor = CardBg) {
                    NavigationBarItem(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        icon = { Icon(Icons.Default.Call, contentDescription = "Voice") },
                        label = { Text("Voice") },
                    )
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = { Icon(Icons.Default.Home, contentDescription = "Cockpit") },
                        label = { Text("Cockpit") },
                    )
                    NavigationBarItem(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        icon = { Icon(Icons.Default.Check, contentDescription = "Approvals") },
                        label = { Text("Approvals") },
                    )
                    NavigationBarItem(
                        selected = selectedTab == 3,
                        onClick = { selectedTab = 3 },
                        icon = { Icon(Icons.Default.Settings, contentDescription = "Watch") },
                        label = { Text("Watch") },
                    )
                }
            },
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 16.dp),
            ) {
                if (statusBanner.isNotBlank()) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp)
                            .clickable { statusBanner = "" },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text(statusBanner, fontSize = 12.sp, modifier = Modifier.weight(1f))
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Dismiss",
                                modifier = Modifier
                                    .size(20.dp)
                                    .clickable { statusBanner = "" }
                                    .padding(start = 4.dp),
                            )
                        }
                    }
                }

                when (selectedTab) {
                    0 -> VoiceTab(
                        container = container,
                        onStartCall = ::startVoiceCall,
                        onOpenPasskeyTab = { id ->
                            openCustomTab("${brainUrl.trimEnd('/')}/mobile?approve=$id")
                        },
                    )
                    1 -> CockpitTab(
                        container = container,
                        profile = profile,
                        briefing = briefing,
                        workOrders = workOrders,
                        onRefresh = refreshBrain,
                        onOpenPasskeySignIn = { openCustomTab("${brainUrl.trimEnd('/')}/mobile?link_phone=1") },
                    )
                    2 -> ApprovalsTab(
                        approvals = approvals,
                        onApprove = { approval ->
                            if (PhoneWireProtocol.isPasskeyRequired(approval.kind)) {
                                openCustomTab("${brainUrl.trimEnd('/')}/mobile?approve=${approval.id}")
                            } else {
                                scope.launch {
                                    runCatching {
                                        container.brainApi.decideApproval(brainUrl, brainToken, approval.id, "approved")
                                    }.onSuccess {
                                        statusBanner = "Approved: ${approval.title}"
                                        refreshBrain()
                                    }.onFailure { err ->
                                        statusBanner = "Blocked: ${err.message}"
                                    }
                                }
                            }
                        },
                        onReject = { approval ->
                            scope.launch {
                                runCatching {
                                    container.brainApi.decideApproval(brainUrl, brainToken, approval.id, "rejected")
                                }.onSuccess {
                                    statusBanner = "Rejected: ${approval.title}"
                                    refreshBrain()
                                }.onFailure { err ->
                                    statusBanner = "Reject failed: ${err.message}"
                                }
                            }
                        },
                        onRefresh = refreshBrain,
                    )
                    3 -> WatchAndAuthTab(
                        container = container,
                        connectedWatches = connectedWatches,
                        profile = profile,
                        brainUrl = brainUrl,
                        watchHost = watchHost,
                        hasVoiceToken = watchToken.isNotBlank(),
                        onStatus = { statusBanner = it },
                        onRefresh = refreshBrain,
                        onOpenPasskeySignIn = { openCustomTab("${brainUrl.trimEnd('/')}/mobile?link_phone=1") },
                    )
                }
            }
        }
    }
}

@Composable
private fun VoiceTab(
    container: PhoneContainer,
    onStartCall: () -> Unit,
    onOpenPasskeyTab: (String) -> Unit,
) {
    val phase by container.callController.phase.collectAsState()
    val isMuted by container.callController.isMuted.collectAsState()
    val speaker by container.callController.speakerphone.collectAsState()
    val route by container.callController.routeInfo.collectAsState()
    val transcripts by container.callController.transcripts.collectAsState()
    val staged by container.callController.stagedApproval.collectAsState()
    val selectedTier by container.settings.selectedTier.collectAsState()
    val selectedVoice by container.settings.selectedVoiceId.collectAsState()
    val catalog by container.settings.catalog.collectAsState()

    val isActive = phase is PhoneCallController.Phase.Active
    val isConnecting = phase == PhoneCallController.Phase.Connecting

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = CardBg),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                ) {
                    val statusLabel = when (val p = phase) {
                        PhoneCallController.Phase.Idle -> "Ready for Full-Duplex Voice"
                        PhoneCallController.Phase.Connecting -> "Connecting to WatchTalk…"
                        is PhoneCallController.Phase.Active -> if (p.speaking) "Agent speaking" else "Listening (Full-Duplex)"
                        is PhoneCallController.Phase.Failed -> p.message
                    }
                    val statusColor = when (val p = phase) {
                        is PhoneCallController.Phase.Active -> if (p.speaking) Emerald else Cyan
                        is PhoneCallController.Phase.Failed -> Crimson
                        PhoneCallController.Phase.Connecting -> Amber
                        PhoneCallController.Phase.Idle -> Subtle
                    }
                    Text(statusLabel, color = statusColor, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    route?.let {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = if (it.local) "Local · \$0.00 · ${it.model}" else "Cloud · ${it.model}",
                            color = if (it.local) Emerald else Cyan,
                            fontSize = 12.sp,
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    if (isActive || isConnecting) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedButton(onClick = { container.callController.toggleMute() }) {
                                Text(if (isMuted) "Unmute" else "Mute")
                            }
                            OutlinedButton(onClick = { container.callController.toggleSpeakerphone() }) {
                                Text(if (speaker) "Speaker" else "Earpiece")
                            }
                            Button(
                                onClick = { container.callController.end() },
                                colors = ButtonDefaults.buttonColors(containerColor = Crimson),
                            ) {
                                Text("End", color = Color.White, fontWeight = FontWeight.Bold)
                            }
                        }
                    } else {
                        Button(
                            onClick = onStartCall,
                            colors = ButtonDefaults.buttonColors(containerColor = Emerald),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp),
                        ) {
                            Icon(Icons.Default.Call, contentDescription = null, tint = VoidBg)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Start Voice Call", color = VoidBg, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                        }
                    }
                }
            }
        }

        staged?.let { a ->
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF451A03))) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = if (a.voiceApprovable) "Voice Approval" else "Passkey Required",
                            color = Amber,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(a.title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    if (a.voiceApprovable) {
                                        container.callController.decideStagedApproval(a.approvalId, true)
                                    } else {
                                        onOpenPasskeyTab(a.approvalId)
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Emerald),
                            ) {
                                Text(if (a.voiceApprovable) "Approve" else "Passkey", color = VoidBg)
                            }
                            OutlinedButton(
                                onClick = { container.callController.decideStagedApproval(a.approvalId, false) },
                            ) {
                                Text("Reject")
                            }
                        }
                    }
                }
            }
        }

        item {
            Card(colors = CardDefaults.cardColors(containerColor = CardBg)) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text("Model Tier", fontSize = 12.sp, color = Subtle, fontWeight = FontWeight.SemiBold)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        PhoneSettings.DEFAULT_TIERS.take(3).forEach { tier ->
                            FilterChip(
                                selected = (selectedTier ?: "auto") == tier,
                                onClick = { container.settings.selectTier(if (tier == "auto") null else tier) },
                                label = { Text(PhoneSettings.tierLabel(tier).substringBefore(" "), fontSize = 11.sp) },
                            )
                        }
                    }
                    catalog?.let { cat ->
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("Voice: ${selectedVoice ?: cat.current}", fontSize = 12.sp, color = Subtle)
                    }
                }
            }
        }

        items(transcripts) { line ->
            val isUser = line.role.equals("user", ignoreCase = true)
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (isUser) Color(0xFF0C4A6E) else CardBg,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = if (isUser) "You" else "Eluvix",
                        color = if (isUser) Cyan else Emerald,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(line.text, fontSize = 14.sp)
                }
            }
        }
    }
}

@Composable
private fun CockpitTab(
    container: PhoneContainer,
    profile: BrainProfile?,
    briefing: String,
    workOrders: List<BrainWorkOrder>,
    onRefresh: () -> Unit,
    onOpenPasskeySignIn: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val brainUrl by container.settings.brainUrl.collectAsState()
    val brainToken by container.settings.brainToken.collectAsState()
    val complications by container.complications.collectAsState()

    var chatInput by remember { mutableStateOf("") }
    var chatReply by remember { mutableStateOf("") }
    var chatBusy by remember { mutableStateOf(false) }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        if (profile == null) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = CardBg)) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text("Connect Eluvix Brain", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Spacer(modifier = Modifier.height(6.dp))
                        Text("Sign in with your hardware Passkey to sync briefings, approvals, and watch pairing.", color = Subtle, fontSize = 13.sp)
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(onClick = onOpenPasskeySignIn, modifier = Modifier.fillMaxWidth()) {
                            Text("Sign in with Passkey")
                        }
                    }
                }
            }
        } else {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF064E3B))) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Shield: ${complications.clusterShield.uppercase()} · \$${String.format("%.2f", profile.dailyCloudQuotaUsd)}/day",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Emerald,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(briefing, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        if (complications.nextCommitment.isNotBlank()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text("Next: ${complications.nextCommitment}", fontSize = 12.sp, color = Color(0xFFA7F3D0))
                        }
                    }
                }
            }

            item {
                Card(colors = CardDefaults.cardColors(containerColor = CardBg)) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text("Executive Chat", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = chatInput,
                            onValueChange = { chatInput = it },
                            placeholder = { Text("Ask Eluvix Brain…") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                enabled = !chatBusy && chatInput.isNotBlank(),
                                onClick = {
                                    val prompt = chatInput.trim()
                                    chatInput = ""
                                    chatBusy = true
                                    chatReply = ""
                                    scope.launch {
                                        val activeScope = profile.enabledScopes.firstOrNull() ?: "personal"
                                        runCatching {
                                            container.brainApi.streamChat(brainUrl, brainToken, prompt, activeScope).collect { ev ->
                                                when (ev) {
                                                    is BrainChatEvent.Token -> chatReply += ev.text
                                                    is BrainChatEvent.Error -> chatReply += "\n[Error: ${ev.message}]"
                                                    else -> Unit
                                                }
                                            }
                                        }.onFailure { err -> chatReply = "Error: ${err.message}" }
                                        chatBusy = false
                                    }
                                },
                            ) {
                                Text(if (chatBusy) "Thinking…" else "Send")
                            }
                            OutlinedButton(onClick = onRefresh) {
                                Text("Refresh")
                            }
                        }
                        if (chatReply.isNotBlank()) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(chatReply, fontSize = 13.sp, color = Color(0xFFCBD5E1))
                        }
                    }
                }
            }

            item {
                Card(colors = CardDefaults.cardColors(containerColor = CardBg)) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text("Active Work Orders (${workOrders.size})", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        if (workOrders.isEmpty()) {
                            Text("No active work orders.", color = Subtle, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                        } else {
                            workOrders.take(5).forEach { w ->
                                Text(
                                    text = "[${w.status}] ${w.title}",
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ApprovalsTab(
    approvals: List<BrainApproval>,
    onApprove: (BrainApproval) -> Unit,
    onReject: (BrainApproval) -> Unit,
    onRefresh: () -> Unit,
) {
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Pending Approvals (${approvals.size})", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = onRefresh) { Text("Refresh") }
            }
        }
        if (approvals.isEmpty()) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = CardBg)) {
                    Text("No pending approvals.", color = Subtle, modifier = Modifier.padding(16.dp))
                }
            }
        }
        items(approvals, key = { it.id }) { a ->
            val passkeyRequired = PhoneWireProtocol.isPasskeyRequired(a.kind)
            Card(colors = CardDefaults.cardColors(containerColor = CardBg)) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = if (passkeyRequired) "PASSKEY REQUIRED · ${a.kind}" else a.kind,
                        color = if (passkeyRequired) Amber else Cyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(a.title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, modifier = Modifier.padding(vertical = 4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onApprove(a) },
                            colors = ButtonDefaults.buttonColors(containerColor = if (passkeyRequired) Amber else Emerald),
                        ) {
                            Text(if (passkeyRequired) "Sign with Passkey" else "Approve", color = VoidBg, fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(onClick = { onReject(a) }) { Text("Reject") }
                    }
                }
            }
        }
    }
}

@Composable
private fun WatchAndAuthTab(
    container: PhoneContainer,
    connectedWatches: List<ConnectedWatchNode>,
    profile: BrainProfile?,
    brainUrl: String,
    watchHost: String,
    hasVoiceToken: Boolean,
    onStatus: (String) -> Unit,
    onRefresh: () -> Unit,
    onOpenPasskeySignIn: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var pairingCode by remember { mutableStateOf<String?>(null) }
    var busyPair by remember { mutableStateOf(false) }

    var editBrainUrl by remember(brainUrl) { mutableStateOf(brainUrl) }
    var editBrainToken by remember { mutableStateOf("") }
    var editWatchHost by remember(watchHost) { mutableStateOf(watchHost) }
    var manualWatchCode by remember { mutableStateOf("") }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF082F49))) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Wear OS Watch Pairing", color = Cyan, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Spacer(modifier = Modifier.height(4.dp))
                    val watchSummary = if (connectedWatches.isEmpty()) {
                        "No watch detected yet (code fallback still works)"
                    } else {
                        "Connected: ${connectedWatches.joinToString { it.displayName }}"
                    }
                    Text(watchSummary, fontSize = 12.sp, color = Color(0xFFBAE6FD))
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        enabled = !busyPair && profile != null,
                        onClick = {
                            busyPair = true
                            scope.launch {
                                runCatching {
                                    val tok = container.settings.brainToken.value
                                    val issued = container.brainApi.issueWatchPairingCode(editBrainUrl, tok, "Pixel Watch 2")
                                    pairingCode = issued.code
                                    val targetHost = issued.tunnelUrl ?: issued.tailnetUrl ?: editWatchHost
                                    val push = container.watchPairer.pushPairingToWatches(targetHost, issued.code)
                                    push.fold(
                                        onSuccess = { n -> onStatus("Sent pairing code ${PhoneWireProtocol.formatPairingCode(issued.code)} to $n watch(es)!") },
                                        onFailure = { onStatus("Code generated — enter ${PhoneWireProtocol.formatPairingCode(issued.code)} on watch.") },
                                    )
                                }.onFailure { err ->
                                    onStatus("Pair mint failed: ${err.message}")
                                }
                                busyPair = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (busyPair) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = VoidBg)
                        } else {
                            Text("1-Tap Pair Pixel Watch", fontWeight = FontWeight.Bold)
                        }
                    }
                    pairingCode?.let { code ->
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = PhoneWireProtocol.formatPairingCode(code),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 32.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White,
                            modifier = Modifier.align(Alignment.CenterHorizontally),
                        )
                    }
                }
            }
        }

        item {
            Card(colors = CardDefaults.cardColors(containerColor = CardBg)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Eluvix Brain Auth", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Button(onClick = onOpenPasskeySignIn, modifier = Modifier.fillMaxWidth()) {
                        Text("Sign in with Passkey (Browser)")
                    }
                    OutlinedTextField(
                        value = editBrainUrl,
                        onValueChange = { editBrainUrl = it },
                        label = { Text("Brain URL") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = editBrainToken,
                        onValueChange = { editBrainToken = it },
                        label = { Text("Bearer Token (optional)") },
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            container.settings.saveBrainAuth(editBrainUrl, editBrainToken.ifBlank { null })
                            editBrainToken = ""
                            onStatus("Saved Brain config.")
                            onRefresh()
                        }) { Text("Save") }
                        OutlinedButton(onClick = {
                            container.settings.clearAllAuth()
                            onStatus("Signed out.")
                            onRefresh()
                        }) { Text("Sign Out") }
                    }
                }
            }
        }

        item {
            Card(colors = CardDefaults.cardColors(containerColor = CardBg)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (hasVoiceToken) "WatchTalk Voice: Paired" else "WatchTalk Voice: Auto-provisions on call",
                        fontWeight = FontWeight.Bold,
                        color = if (hasVoiceToken) Emerald else Subtle,
                        fontSize = 13.sp,
                    )
                    OutlinedTextField(
                        value = editWatchHost,
                        onValueChange = { editWatchHost = it },
                        label = { Text("WatchTalk Gateway Host") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = manualWatchCode,
                        onValueChange = { manualWatchCode = it.uppercase() },
                        label = { Text("Manual 6-char WatchTalk Code") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = {
                            scope.launch {
                                container.settings.saveWatchGatewayHost(editWatchHost)
                                if (manualWatchCode.isBlank()) {
                                    onStatus("Saved WatchTalk gateway host.")
                                    return@launch
                                }
                                runCatching {
                                    val resp = container.watchRest.redeemPairing(editWatchHost, manualWatchCode)
                                    container.settings.saveWatchVoiceToken(resp.token)
                                    manualWatchCode = ""
                                }.onSuccess {
                                    onStatus("Phone WatchTalk voice token paired!")
                                }.onFailure { err ->
                                    onStatus("WatchTalk pairing failed: ${err.message}")
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Save / Pair Phone Voice") }
                }
            }
        }
    }
}
