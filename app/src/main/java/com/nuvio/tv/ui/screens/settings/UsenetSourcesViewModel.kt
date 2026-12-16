package com.nuvio.tv.ui.screens.settings

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.R
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.qr.QrCodeGenerator
import com.nuvio.tv.core.server.DeviceIpAddress
import com.nuvio.tv.core.server.UsenetPhoneBackupSession
import com.nuvio.tv.core.server.UsenetPhoneSetup
import com.nuvio.tv.core.server.UsenetSourcesConfigServer
import com.nuvio.tv.core.server.UsenetSourcesWebPage
import com.nuvio.tv.core.usenet.IndexerCounts
import com.nuvio.tv.core.usenet.IndexerStatus
import com.nuvio.tv.core.usenet.NewznabClient
import com.nuvio.tv.core.usenet.ProviderCounts
import com.nuvio.tv.core.usenet.StatsContent
import com.nuvio.tv.core.usenet.StatsPeriod
import com.nuvio.tv.core.usenet.UsenetSourceStats
import com.nuvio.tv.core.usenet.NntpProviderTester
import com.nuvio.tv.core.usenet.NntpProviderTuner
import com.nuvio.tv.core.usenet.TuneOutcome
import com.nuvio.tv.core.usenet.TuneProgress
import com.nuvio.tv.core.usenet.ProviderTestResult
import com.nuvio.tv.core.usenet.UsenetBackup
import com.nuvio.tv.core.usenet.UsenetIndexer
import com.nuvio.tv.core.usenet.UsenetProvider
import com.nuvio.tv.core.usenet.UsenetSettings
import com.nuvio.tv.core.usenet.UsenetSourceConfiguration
import com.nuvio.tv.core.usenet.UsenetSourceSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

data class UsenetSourcesUiState(
    val profileId: Int = 0,
    val configuration: UsenetSourceConfiguration = UsenetSourceConfiguration(),
    val loaded: Boolean = false,
    val error: Boolean = false
)

/** The QR code shown while a phone can edit sources; [lastSaved] names the source it saved last. */
internal data class UsenetPhoneSetupUiState(
    val qrCode: Bitmap,
    val backups: UsenetPhoneBackupSession,
    val lastSaved: String? = null
)

/**
 * The tuning dialog of one provider: before [running] starts, while it measures ([progress]), and
 * with its [outcome].
 */
data class ProviderTuneUi(
    val providerId: String,
    val providerName: String,
    val running: Boolean = false,
    /** The user stopped a run before it finished; nothing was measured to apply. */
    val stopped: Boolean = false,
    val progress: TuneProgress? = null,
    val outcome: TuneOutcome? = null
)

/** An indexer's counts for the chosen period and content; null where it has none. */
data class IndexerStatsUi(val counts: IndexerCounts? = null, val today: IndexerCounts? = null, val since: Long? = null)

/** A provider's counts for the chosen period and content; null where it has none. */
data class ProviderStatsUi(val counts: ProviderCounts? = null, val since: Long? = null)

data class UsenetStatsUi(
    val period: StatsPeriod = StatsPeriod.LAST_30_DAYS,
    val content: StatsContent = StatsContent.ALL,
    /** By indexer id. */
    val indexers: Map<String, IndexerStatsUi> = emptyMap(),
    /** By provider id. */
    val providers: Map<String, ProviderStatsUi> = emptyMap()
)

@HiltViewModel
class UsenetSourcesViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val settings: UsenetSourceSettings,
    private val profiles: ProfileManager,
    private val client: NewznabClient,
    private val providerTester: NntpProviderTester,
    private val providerTuner: NntpProviderTuner,
    private val usenetSettings: UsenetSettings,
    private val sourceStats: UsenetSourceStats
) : ViewModel() {
    private val state = MutableStateFlow(UsenetSourcesUiState())
    val uiState = state.asStateFlow()
    private val phone = MutableStateFlow<UsenetPhoneSetupUiState?>(null)
    internal val phoneSetup = phone.asStateFlow()
    private var phoneServer: UsenetSourcesConfigServer? = null
    private var phoneEditor: PhoneSetup? = null
    private var phoneBackupExpiry: Job? = null
    private val tune = MutableStateFlow<ProviderTuneUi?>(null)
    val providerTune = tune.asStateFlow()
    private var tuneJob: Job? = null

    /** By indexer id; searches update these while settings are open. */
    val indexerStatuses: StateFlow<Map<String, IndexerStatus>> =
        combine(uiState, client.statusChanges) { ui, _ ->
            ui.configuration.indexers.associate { it.id to client.status(it) }
        }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /** Statistics of the configured sources; searches and playback update them while settings are open. */
    val stats: StateFlow<UsenetStatsUi> = flow {
        // Loaded here, off the main thread, with the chosen filters; counts held back are saved too.
        sourceStats.load()
        sourceStats.flush()
        emitAll(combine(uiState, sourceStats.revision, sourceStats.period, sourceStats.content) { ui, _, period, content ->
            UsenetStatsUi(period, content,
                indexers = ui.configuration.indexers.associate { indexer ->
                    indexer.id to IndexerStatsUi(sourceStats.indexer(indexer.id, period, content),
                        sourceStats.indexerToday(indexer.id, content), sourceStats.indexerSince(indexer.id))
                },
                providers = ui.configuration.providers.associate { provider ->
                    provider.id to ProviderStatsUi(sourceStats.provider(provider.id, period, content),
                        sourceStats.providerSince(provider.id))
                })
        })
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UsenetStatsUi())

    fun setStatsPeriod(period: StatsPeriod) {
        viewModelScope.launch(Dispatchers.IO) { sourceStats.setPeriod(period) }
    }

    fun setStatsContent(content: StatsContent) {
        viewModelScope.launch(Dispatchers.IO) { sourceStats.setContent(content) }
    }

    fun resetStats() {
        viewModelScope.launch(Dispatchers.IO) { sourceStats.reset() }
    }

    init {
        viewModelScope.launch {
            profiles.activeProfileId.collectLatest { id ->
                if (phoneEditor?.profileId?.let { it != id } == true) stopPhoneSetup()
            }
        }
        viewModelScope.launch {
            settings.snapshots.flowOn(Dispatchers.IO).collectLatest { (profileId, result) ->
                state.value = result.fold(
                    onSuccess = { UsenetSourcesUiState(profileId, it, loaded = true) },
                    onFailure = { UsenetSourcesUiState(profileId, error = true) }
                )
            }
        }
    }

    private fun canAccessProfile(profileId: Int): Boolean =
        state.value.let { it.loaded && it.profileId == profileId } && profiles.activeProfileReady.value &&
            profiles.activeProfileId.value == profileId && profiles.resolvedActiveProfileId.value == profileId &&
            !profiles.isProfileDeleted(profileId)

    private fun canTransfer(profileId: Int): Boolean = phone.value == null && canAccessProfile(profileId)

    internal fun exportBackup(profileId: Int, passphrase: CharArray?): ByteArray {
        check(canTransfer(profileId))
        val bytes = UsenetBackup.export(usenetSettings.settings.value, settings.read(profileId), passphrase)
        check(canTransfer(profileId))
        return bytes
    }

    internal fun previewBackup(profileId: Int, bytes: ByteArray, passphrase: CharArray?): UsenetBackup.Plan {
        check(canTransfer(profileId))
        return UsenetBackup.prepare(bytes, passphrase, usenetSettings.settings.value, settings.read(profileId))
    }

    internal fun restoreBackup(profileId: Int, plan: UsenetBackup.Plan, allowNewPrivateAccess: Boolean) {
        settings.restore(plan, profileId, usenetSettings, allowNewPrivateAccess) { canTransfer(profileId) }
    }

    private fun phoneBackupContext(request: UsenetPhoneBackupSession.Request): Pair<Int, UsenetPhoneBackupSession> {
        val session = checkNotNull(phone.value?.backups)
        val profileId = state.value.profileId
        check(canAccessProfile(profileId) && session.isAwaitingApproval(request))
        return profileId to session
    }

    internal fun exportPhoneBackup(request: UsenetPhoneBackupSession.Request, passphrase: CharArray?): ByteArray {
        check(if (passphrase == null) request.kind == UsenetPhoneBackupSession.Kind.SETTINGS_EXPORT
            else request.kind == UsenetPhoneBackupSession.Kind.CREDENTIALS_EXPORT)
        val (profileId, _) = phoneBackupContext(request)
        return UsenetBackup.export(usenetSettings.settings.value, settings.read(profileId), passphrase)
    }

    internal fun isPhoneBackupEncrypted(request: UsenetPhoneBackupSession.Request): Boolean {
        val (_, session) = phoneBackupContext(request)
        val bytes = session.copyImport(request)
        return try { UsenetBackup.isEncrypted(bytes) } finally { bytes.fill(0) }
    }

    internal fun previewPhoneBackup(
        request: UsenetPhoneBackupSession.Request, passphrase: CharArray?
    ): UsenetBackup.Plan {
        val (profileId, session) = phoneBackupContext(request)
        val bytes = session.copyImport(request)
        return try {
            UsenetBackup.prepare(bytes, passphrase, usenetSettings.settings.value, settings.read(profileId))
        } finally { bytes.fill(0) }
    }

    internal fun restorePhoneBackup(
        request: UsenetPhoneBackupSession.Request, plan: UsenetBackup.Plan, allowNewPrivateAccess: Boolean
    ) {
        check(request.kind == UsenetPhoneBackupSession.Kind.IMPORT)
        val (profileId, session) = phoneBackupContext(request)
        check(session.beginImport(request))
        settings.restore(plan, profileId, usenetSettings, allowNewPrivateAccess) {
            phone.value?.backups === session && canAccessProfile(profileId) && session.isAwaitingApproval(request)
        }
    }

    internal fun finishPhoneExport(request: UsenetPhoneBackupSession.Request, bytes: ByteArray) {
        phone.value?.backups?.prepareDownload(request, bytes) ?: bytes.fill(0)
    }

    internal fun finishPhoneImport(request: UsenetPhoneBackupSession.Request) {
        phone.value?.backups?.imported(request)
    }

    internal fun cancelPhoneBackup(request: UsenetPhoneBackupSession.Request) {
        phone.value?.backups?.cancel(request)
    }

    internal fun failPhoneBackup(request: UsenetPhoneBackupSession.Request) {
        phone.value?.backups?.fail(request)
    }

    fun update(configuration: UsenetSourceConfiguration, profileId: Int) {
        save(configuration, profileId)
    }

    private fun save(configuration: UsenetSourceConfiguration, profileId: Int): Boolean {
        if (!state.value.loaded || profiles.activeProfileId.value != profileId) return false
        // Synchronous so that quick successive edits never build on a stale configuration.
        val normalized = configuration.normalized()
        return try {
            settings.update(normalized, profileId)
            state.value = UsenetSourcesUiState(profileId, normalized, loaded = true)
            true
        } catch (_: Exception) { state.value = state.value.copy(error = true); false }
    }

    suspend fun test(indexer: UsenetIndexer): Boolean = withContext(Dispatchers.IO) {
        try { indexer.validate(); client.verify(indexer); true }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { false }
    }

    /** Null when the entered settings are invalid. */
    suspend fun testProvider(provider: UsenetProvider): ProviderTestResult? {
        if (runCatching { provider.validate() }.isFailure) return null
        return providerTester.test(provider, usenetSettings.settings.value.allowPrivateNetwork)
    }

    fun openTune(provider: UsenetProvider) {
        stopTune()
        tune.value = ProviderTuneUi(provider.id, provider.name)
    }

    /** Measures the saved provider; nothing is saved until [applyTune]. */
    fun startTune() {
        val current = tune.value ?: return
        val provider = state.value.configuration.providers.find { it.id == current.providerId } ?: return closeTune()
        val settings = usenetSettings.settings.value
        // The engine's pipeline for the chosen profile, so the measurement matches playback.
        val pipeline = if (settings.profile == "low-memory") 2 else 4
        tuneJob?.cancel()
        tune.value = current.copy(running = true, stopped = false, progress = null, outcome = null)
        tuneJob = viewModelScope.launch {
            val outcome = providerTuner.tune(provider, settings.allowPrivateNetwork, pipeline) { progress ->
                tune.update { it?.takeIf { ui -> ui.running && ui.providerId == provider.id }?.copy(progress = progress) ?: it }
            }
            tune.update { it?.takeIf { ui -> ui.providerId == provider.id }?.copy(running = false, outcome = outcome) ?: it }
        }
    }

    fun stopTune() {
        tuneJob?.cancel()
        tuneJob = null
        tune.update { it?.copy(running = false, stopped = it.stopped || it.running) }
    }

    fun closeTune() {
        stopTune()
        tune.value = null
    }

    /** Saves the measured port and connection allowance to the provider. */
    fun applyTune() {
        val ui = tune.value ?: return
        val result = (ui.outcome as? TuneOutcome.Success)?.result ?: return
        val current = state.value
        save(current.configuration.copy(providers = current.configuration.providers.map {
            if (it.id == ui.providerId) it.copy(port = result.port, tls = result.tls, connections = result.connections) else it
        }), current.profileId)
        closeTune()
    }

    fun startPhoneSetup(add: String? = null) {
        val current = state.value
        if (!canAccessProfile(current.profileId)) return
        val ip = DeviceIpAddress.get(context) ?: return toast(R.string.error_network_required)
        stopPhoneSetup()
        val localized = UsenetSourcesWebPage.localized(context)
        val logo by lazy { runCatching { context.resources.openRawResource(R.drawable.app_logo_wordmark).use { it.readBytes() } }.getOrNull() }
        val editor = PhoneSetup(current.profileId)
        val server = UsenetSourcesConfigServer.startOnAvailablePort(
            setup = editor,
            page = { UsenetSourcesWebPage.html(localized) },
            text = localized::getString,
            logo = { logo },
            backups = editor.backups
        ) ?: return toast(R.string.error_server_ports_unavailable)
        phoneServer = server
        phoneEditor = editor
        // Fragments are not sent in a URL request or referrer. Only the authenticated header needs the token.
        val link = "http://$ip:${server.listeningPort}/#t=${server.token}" +
            (add?.let { "&${UsenetSourcesConfigServer.ADD_PARAM}=$it" } ?: "")
        phone.value = UsenetPhoneSetupUiState(QrCodeGenerator.generate(link, 512), editor.backups)
        phoneBackupExpiry = viewModelScope.launch {
            editor.backups.ui.collectLatest { backup ->
                val deadline = backup.expiresAtMillis ?: return@collectLatest
                delay((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                editor.backups.expire()
            }
        }
    }

    fun stopPhoneSetup() {
        phoneEditor?.close()
        phoneEditor = null
        phoneBackupExpiry?.cancel()
        phoneBackupExpiry = null
        phone.value = null
        phoneServer?.stop()
        phoneServer = null
    }

    override fun onCleared() {
        stopPhoneSetup()
        tuneJob?.cancel()
        super.onCleared()
    }

    private fun toast(message: Int) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()

    /** Runs on the server's threads; changes go through the main thread like edits made with the remote. */
    private inner class PhoneSetup(val profileId: Int) : UsenetPhoneSetup {
        @Volatile private var open = true
        val backups = UsenetPhoneBackupSession(SystemClock::elapsedRealtime, ::currentProfile)

        fun close() {
            open = false
            backups.close()
        }

        override fun configuration() = runBlocking(Dispatchers.Main.immediate) { current() }

        override fun save(name: String, change: (UsenetSourceConfiguration) -> UsenetSourceConfiguration) =
            runBlocking(Dispatchers.Main.immediate) {
                val saved = current()?.let { save(change(it), profileId) } == true
                if (saved) phone.update { it?.let { ui -> if (ui.backups === backups) ui.copy(lastSaved = name) else ui } }
                saved
            }

        override fun testProvider(provider: UsenetProvider) = runBlocking {
            if (currentProfile()) this@UsenetSourcesViewModel.testProvider(provider) else null
        }

        override fun testIndexer(indexer: UsenetIndexer) = runBlocking { currentProfile() && test(indexer) }

        /** This session is valid only on its original profile and visit. */
        private fun currentProfile() = open && canAccessProfile(profileId)
        // The phone may refresh immediately after a restore, before the UI snapshot has caught up.
        private fun current() = if (currentProfile()) settings.read(profileId) else null
    }
}
