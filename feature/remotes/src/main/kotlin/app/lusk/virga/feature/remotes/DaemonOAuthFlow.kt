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
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

    private data class RunContext(
        val request: DaemonOAuthStartRequest,
        val addSessionId: Long,
        val runId: Long,
    )

    private var orchestrator: DaemonOAuthOrchestrator? = null
    private var activeJob: Job? = null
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
        val ctx = RunContext(request, addSessionId, runId)
        transient.update {
            it.copy(
                oauthInProgress = true,
                activeOAuthOwner = daemonOwnerTag(runId),
                message = null,
            )
        }
        activeJob = scope.launch { executeRun(ctx, this) }
    }

    private suspend fun executeRun(
        ctx: RunContext,
        runScope: CoroutineScope,
    ) {
        var committed = false
        try {
            val terminal = runOAuthBlock(ctx.request, runScope)
            if (terminal is DaemonOAuthOrchestrator.State.Complete) {
                committed = true
                handleComplete(terminal.remoteName, ctx)
            } else {
                handleNonComplete(terminal, ctx)
            }
        } catch (e: Throwable) {
            if (!committed && ctx.request.isReauth) onReauthComplete(ctx.request.name.trim(), false)
            if (e is CancellationException) throw e
            transient.finishDaemonOwnerWithMessage(ctx.runId, e.toUserMessage())
        } finally {
            val isLatest = ctx.runId == latestRunId
            transient.clearDaemonRunState(ctx.runId, clearDaemonPrompts = isLatest)
            if (isLatest) {
                orchestrator = null
                activeJob = null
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
        ctx: RunContext,
    ) {
        // The remote is already committed on disk when handleComplete runs: keep
        // bounded cache refresh and reauth bookkeeping non-cancellable so Cancel
        // cannot skip clearing needsReauth or lose the completion signal.
        withContext(NonCancellable) {
            runCatching { repository.refresh() }
            if (ctx.request.isReauth) {
                runCatching { repository.setNeedsReauth(remoteName, false) }
                onReauthComplete(remoteName, true)
            } else {
                pendingRemoteResult.created(remoteName)
                if (ctx.runId == latestRunId) onAccountAdded(remoteName, ctx.addSessionId)
            }
        }
        val connResult = repository.testConnectivity(remoteName)
        val msg = when {
            ctx.request.isReauth -> strings.reauthSuccess(remoteName)
            connResult.isFailure -> strings.connectivityWarning(remoteName)
            else -> strings.addedRemote(remoteName)
        }
        transient.finishDaemonOwnerWithMessage(ctx.runId, msg, clearPrompts = ctx.runId == latestRunId)
    }

    private fun handleNonComplete(
        terminal: DaemonOAuthOrchestrator.State,
        ctx: RunContext,
    ) {
        // runOAuthBlock already threw DaemonOAuthAbort out of withDaemonForOAuth so
        // the engine discards the working config copy without touching any persisted
        // remote or its sync tasks; never call deleteRemote by name here.
        if (ctx.request.isReauth) onReauthComplete(ctx.request.name.trim(), false)
        val msg = when (terminal) {
            is DaemonOAuthOrchestrator.State.Failed -> terminal.message
            DaemonOAuthOrchestrator.State.TimedOut -> strings.oauthTimedOut()
            else -> null
        }
        transient.finishDaemonOwnerWithMessage(ctx.runId, msg, clearPrompts = ctx.runId == latestRunId)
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
        activeJob?.cancel()
    }

    private companion object {
        /** Daemon OAuth flow cap — generous because the paste-token flow has the
         *  user run `rclone authorize` on another machine and paste the result. */
        const val DAEMON_OAUTH_TIMEOUT_MS = 600_000L
    }
}

private fun daemonOwnerTag(runId: Long): String = "daemon:$runId"

private fun MutableStateFlow<RemotesTransientState>.finishDaemonOwnerWithMessage(
    runId: Long,
    message: String?,
    clearPrompts: Boolean = false,
) {
    val owner = daemonOwnerTag(runId)
    update { state ->
        var next = state
        if (next.activeOAuthOwner == owner) {
            next = next.copy(
                oauthInProgress = false,
                activeOAuthOwner = null,
                message = message ?: next.message,
            )
        }
        if (clearPrompts) {
            next = next.copy(
                daemonOAuthTokenPrompt = null,
                daemonOAuthFieldPrompt = null,
            )
        }
        next
    }
}

private fun MutableStateFlow<RemotesTransientState>.clearDaemonRunState(
    runId: Long,
    clearDaemonPrompts: Boolean,
) {
    val owner = daemonOwnerTag(runId)
    update { state ->
        var next = state
        if (next.activeOAuthOwner == owner) {
            next = next.copy(oauthInProgress = false, activeOAuthOwner = null)
        }
        if (clearDaemonPrompts) {
            next = next.copy(
                daemonOAuthTokenPrompt = null,
                daemonOAuthFieldPrompt = null,
                addDraft = next.addDraft.copy(
                    daemon = next.addDraft.daemon.copy(token = "", fieldAnswer = ""),
                ),
            )
        }
        next
    }
}
