package com.watchtalk.phone.wear

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.wear.remote.interactions.RemoteActivityHelper
import com.google.android.gms.tasks.Task
import com.google.android.gms.wearable.Wearable
import com.watchtalk.phone.protocol.PhoneWireProtocol
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.suspendCancellableCoroutine

data class ConnectedWatchNode(
    val id: String,
    val displayName: String,
    val isNearby: Boolean,
)

class WearWatchPairer(context: Context) {
    private val appContext = context.applicationContext
    private val remoteActivityHelper = RemoteActivityHelper(appContext)

    suspend fun listConnectedWatches(): List<ConnectedWatchNode> = runCatching {
        Wearable.getNodeClient(appContext).connectedNodes.awaitTask().map { node ->
            ConnectedWatchNode(
                id = node.id,
                displayName = node.displayName,
                isNearby = node.isNearby,
            )
        }
    }.getOrDefault(emptyList())

    suspend fun pushPairingToWatches(watchHost: String, code: String): Result<Int> = runCatching {
        val nodes = listConnectedWatches()
        if (nodes.isEmpty()) {
            error("No paired Wear OS watch detected")
        }
        val uriString = PhoneWireProtocol.buildWatchPairUriString(watchHost, code)
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uriString))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        var pushed = 0
        for (node in nodes) {
            remoteActivityHelper.startRemoteActivity(intent, node.id).await()
            pushed += 1
        }
        pushed
    }

    private suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { result ->
            if (cont.isActive) cont.resume(result)
        }
        addOnFailureListener { err ->
            if (cont.isActive) cont.resumeWithException(err)
        }
        addOnCanceledListener {
            cont.cancel()
        }
    }
}
