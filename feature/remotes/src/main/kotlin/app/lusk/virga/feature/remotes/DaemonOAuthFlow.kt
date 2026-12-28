package app.lusk.virga.feature.remotes

import app.lusk.virga.core.common.dispatchers.DispatcherProvider
import app.lusk.virga.core.common.error.toUserMessage
import app.lusk.virga.core.data.PendingRemoteResult
import app.lusk.virga.core.data.RemoteRepository
import app.lusk.virga.core.rclone.RcloneDaemon
import app.lusk.virga.core.rclone.api.RcApiClient
import app.lusk.virga.core.rclone.oauth.DaemonOAuthOrchestrator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Parameters for starting a daemon-mediated OAuth flow. */
internal data class DaemonOAuthStartRequest(
    val type: String,
    val name: String,
    val clientId: String? = null,
    val clientSecret: String? = null,
    val isReauth: Boolean = false,
    val forcePasteToken: Boolean = false,
    val addSessionId: Long? = null,
)

/**
 * Internal abort signal thrown out of [RemoteRepository.withDaemonForOAuth] on
 * non-Complete terminals (Failed / TimedOut / Cancelled) so the engine discards
 * the working rclone config copy instead of persisting partial or cancelled
 * remote edits.
 */
private class DaemonOAuthAbort(val terminal: DaemonOAuthOrchestrator.State) : Exception()

/**
 * Drives the daemon-mediated OAuth flow for non-bundled providers on behalf of
 * [RemotesViewModel]. Extracted as a collaborator so the VM stays focused on
 * screen state; the VM's public API ([RemotesViewModel.startDaemonOAuth] etc.)
 * delegates here unchanged.
 *
 * [transient] is the VM's transient UI state, shared (not copied) so the
 * double-start guard in [start] also blocks while a bundled Custom-Tabs OAuth
 * flow has `oauthInProgress` set, exactly as before the extraction.
 */
internal class DaemonOAuthFlow(
    private val scope: CoroutineScope,
    private val repository: RemoteRepository,
    private val apiClient: RcApiClient,
    private val dispatchers: DispatcherProvider,
    private val pendingRemoteResult: PendingRemoteResult,
    private val transient: MutableStateFlow<RemotesTransientState>,
    private val strings: Strings,
    private val onLaunchUrl: (String) -> Unit,
    /**
     * Called when a daemon OAuth flow that was started with [isReauth]=true
     * completes (success or failure). Mirrors [SystemOAuthFlow]'s onReauthComplete
     * so [RemotesViewModel.clearReauthInProgress] is invoked on both paths.
     */
    private val onReauthComplete: (remoteName: String, success: Boolean) -> Unit = { _, _ -> },
    /** Called when a non-reauth daemon OAuth flow adds a new remote. */
    private val onAccountAdded: (remoteName: String, sessionId: Long) -> Unit = { _, _ -> },
    /** Supplies the active Add-sheet session ID when [start] begins. */
    private val currentAddSessionId: () -> Long = { 0L },
) {

    /** String resolution stays with the VM, which owns the Android Context. */
    interface Strings {
        fun connectivityWarning(remoteName: String): String
        fun oauthTimedOut(): String
        fun addedRemote(remoteName: String): String
        fun reauthSuccess(remoteName: String): String
        fun enterNameFirst(): String
    }

    private var orchestrator: DaemonOAuthOrchestrator? = null
    private var latestRunId: Long = 0L

    /**
     * Test seam: unit tests substitute a scripted orchestrator here because
     * driving the real one needs kotlinx-serialization-json responses, which
     * the feature test compile classpath doesn't expose. Production code
     * always uses this default factory.
     */
    internal var orchestratorFactory: () -> DaemonOAuthOrchestrator = {
        // 600s overrides the orchestrator's 180s default: the paste-token fallback
        // has the user run `rclone authorize` on ANOTHER machine and paste the
        // result back, which routinely takes several minutes. The on-device path
        // is faster (browser redirect) but the same cap applies as a safety net.
        DaemonOAuthOrchestrator(apiClient, dispatchers, timeoutMs = DAEMON_OAUTH_TIMEOUT_MS)
    }

    /**
     * Starts daemon-mediated OAuth for [request]. The auth URL surfaces via [onLaunchUrl].
     *
     * When [DaemonOAuthStartRequest.isReauth] is true, the orchestrator runs `config/update`
     * so existing non-auth options are preserved, and non-Complete terminals abort out of
     * `withDaemonForOAuth` so the engine discards any working-config edits.
     */
    fun start(request: DaemonOAuthStartRequest) {
        val addSessionId = request.addSessionId ?: currentAddSessionId()
        if (!acceptStart(request)) return
        val runId = ++latestRunId
        transient.update { it.copy(oauthInProgress = true, message = null) }
        scope.launch {
            try {
                val terminal = runOAuthBlock(request, this)
                when (terminal) {
                    is DaemonOAuthOrchestrator.State.Complete ->
                        handleComplete(terminal.remoteName, request.isReauth, addSessionId, runId)
                    is DaemonOAuthOrchestrator.State.Failed,
                    DaemonOAuthOrchestrator.State.TimedOut,
                    DaemonOAuthOrchestrator.State.Cancelled,
                    -> handleNonComplete(terminal, request, runId)
                    else -> Unit
                }
            } catch (e: Throwable) {
                if (request.isReauth) onReauthComplete(request.name.trim(), false)
                if (e is CancellationException) throw e
                if (runId == latestRunId) {
                    transient.update { it.copy(oauthInProgress = false, message = e.toUserMessage()) }
                }
            } finally {
                if (runId == latestRunId) {
                    transient.update {
                        it.copy(
                            oauthInProgress = false,
                            daemonOAuthTokenPrompt = null,
                            daemonOAuthFieldPrompt = null,
                            addDraft = it.addDraft.copy(
                                daemon = it.addDraft.daemon.copy(token = "", fieldAnswer = ""),
                            ),
                        )
                    }
                    orchestrator = null
                }
            }
        }
    }

    private fun acceptStart(request: DaemonOAuthStartRequest): Boolean {
        if (request.name.isBlank()) {
            if (request.isReauth) onReauthComplete(request.name.trim(), false)
            transient.update { it.copy(message = strings.enterNameFirst()) }
            return false
        }
        if (transient.value.oauthInProgress) {
            if (request.isReauth) onReauthComplete(request.name.trim(), false)
            return false
        }
        return true
    }

    private suspend fun runOAuthBlock(
        request: DaemonOAuthStartRequest,
        runScope: CoroutineScope,
    ): DaemonOAuthOrchestrator.State = try {
        repository.withDaemonForOAuth { daemon ->
            val active = orchestratorFactory()
            orchestrator = active
            active.start(
                DaemonOAuthOrchestrator.StartRequest(
                    name = request.name.trim(),
                    type = request.type,
                    clientId = request.clientId,
                    clientSecret = request.clientSecret,
                    forcePasteToken = request.forcePasteToken,
                    isReauth = request.isReauth,
                ),
                daemon,
                runScope,
            )
            val result = active.state.first { s -> handleProgressState(s) }
            if (result !is DaemonOAuthOrchestrator.State.Complete) {
                throw DaemonOAuthAbort(result)
            }
            result
        }
    } catch (abort: DaemonOAuthAbort) {
        abort.terminal
    }

    private fun handleProgressState(state: DaemonOAuthOrchestrator.State): Boolean = when (state) {
        is DaemonOAuthOrchestrator.State.AwaitingAuth -> {
            onLaunchUrl(state.url)
            false
        }
        is DaemonOAuthOrchestrator.State.AwaitingTokenPaste -> {
            transient.update { t -> t.copy(daemonOAuthTokenPrompt = state.instructions) }
            false
        }
        is DaemonOAuthOrchestrator.State.AwaitingFieldInput -> {
            val prompt = DaemonOAuthFieldPrompt(
                optionName = state.optionName,
                label = state.label,
                help = state.help,
                examples = state.examples,
                isPassword = state.isPassword,
            )
            transient.update { t -> t.copy(daemonOAuthFieldPrompt = prompt) }
            false
        }
        is DaemonOAuthOrchestrator.State.Complete,
        is DaemonOAuthOrchestrator.State.Failed,
        DaemonOAuthOrchestrator.State.TimedOut,
        DaemonOAuthOrchestrator.State.Cancelled,
        -> true
        else -> false
    }

    private suspend fun handleComplete(
        remoteName: String,
        isReauth: Boolean,
        addSessionId: Long,
        runId: Long,
    ) {
        val connResult = repository.testConnectivity(remoteName)
        runCatching { repository.refresh() }
        if (isReauth) {
            runCatching { repository.setNeedsReauth(remoteName, false) }
            onReauthComplete(remoteName, true)
        } else {
            pendingRemoteResult.created(remoteName)
            onAccountAdded(remoteName, addSessionId)
        }
        val msg = when {
            isReauth -> strings.reauthSuccess(remoteName)
            connResult.isFailure -> strings.connectivityWarning(remoteName)
            else -> strings.addedRemote(remoteName)
        }
        if (runId == latestRunId) {
            transient.update {
                it.copy(
                    oauthInProgress = false,
                    daemonOAuthTokenPrompt = null,
                    daemonOAuthFieldPrompt = null,
                    message = msg,
                )
            }
        }
    }

    private suspend fun handleNonComplete(
        terminal: DaemonOAuthOrchestrator.State,
        request: DaemonOAuthStartRequest,
        runId: Long,
    ) {
        if (!request.isReauth) runCatching { repository.deleteRemote(request.name.trim()) }
        if (request.isReauth) onReauthComplete(request.name.trim(), false)
        val msg = when (terminal) {
            is DaemonOAuthOrchestrator.State.Failed -> terminal.message
            DaemonOAuthOrchestrator.State.TimedOut -> strings.oauthTimedOut()
            else -> null
        }
        if (runId == latestRunId) {
            transient.update {
                it.copy(
                    oauthInProgress = false,
                    daemonOAuthTokenPrompt = null,
                    daemonOAuthFieldPrompt = null,
                    message = msg ?: it.message,
                )
            }
        }
    }

    /**
     * Forwards the token the user pasted (output of `rclone authorize` run on
     * another machine) to the in-flight daemon OAuth flow and dismisses the
     * prompt. No-op when no flow is awaiting a token.
     */
    fun submitToken(token: String) {
        orchestrator?.submitToken(token)
        transient.update { it.copy(daemonOAuthTokenPrompt = null) }
    }

    /**
     * Forwards the field answer the user supplied to the in-flight daemon OAuth
     * flow and dismisses the prompt. No-op when no flow is awaiting a field answer.
     */
    fun submitFieldAnswer(answer: String) {
        orchestrator?.submitFieldAnswer(answer)
        transient.update { it.copy(daemonOAuthFieldPrompt = null) }
    }

    fun cancel() {
        orchestrator?.cancel()
    }

    private companion object {
        /** Daemon OAuth flow cap — generous because the paste-token flow has the
         *  user run `rclone authorize` on another machine and paste the result. */
        const val DAEMON_OAUTH_TIMEOUT_MS = 600_000L
    }
}
