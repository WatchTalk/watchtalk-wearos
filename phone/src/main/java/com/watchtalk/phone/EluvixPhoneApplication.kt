package com.watchtalk.phone

import android.app.Application
import android.content.Context
import com.watchtalk.phone.network.EluvixBrainApi
import com.watchtalk.phone.network.PhoneCallController
import com.watchtalk.phone.network.PhoneWatchTalkRestClient
import com.watchtalk.phone.protocol.ComplicationsSnapshot
import com.watchtalk.phone.settings.PhoneSettings
import com.watchtalk.phone.wear.WearWatchPairer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class PhoneContainer(context: Context) {
    private val appContext = context.applicationContext
    val settings = PhoneSettings(appContext)
    val brainApi = EluvixBrainApi()
    val watchRest = PhoneWatchTalkRestClient()
    val watchPairer = WearWatchPairer(appContext)

    private val _complications = MutableStateFlow(ComplicationsSnapshot())
    val complications: StateFlow<ComplicationsSnapshot> = _complications.asStateFlow()

    val callController = PhoneCallController(
        context = appContext,
        settings = settings,
        brainApi = brainApi,
        restClient = watchRest,
        onComplications = { snap -> _complications.value = snap },
    )

    fun updateComplications(snapshot: ComplicationsSnapshot) {
        _complications.value = snapshot
    }
}

class EluvixPhoneApplication : Application() {
    lateinit var container: PhoneContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = PhoneContainer(this)
    }
}
