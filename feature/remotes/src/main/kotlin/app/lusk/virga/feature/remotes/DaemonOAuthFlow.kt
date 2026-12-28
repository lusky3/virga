package app.lusk.virga.feature.remotes

import app.lusk.virga.core.common.dispatchers.DispatcherProvider
import app.lusk.virga.core.common.error.toUserMessage
import app.lusk.virga.core.data.PendingRemoteResult
import app.lusk.virga.core.data.RemoteRepository
import app.lusk.virga.core.rclone.api.RcApiClient
import app.lusk.virga.core.rclone.oauth.DaemonOAuthOrchestrator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
     * Starts daemon-mediated OAuth for [type]. The auth URL surfaces via [onLaunchUrl].
     *
     * Set [isReauth] = true when re-authenticating an existing remote so the terminal
     * handlers clear needsReauth and signal [onReauthComplete] instead of treating the
     * flow as a new-remote creation. On non-Complete terminals with [isReauth]=true the
     * pre-existing remote is NOT deleted (it already existed before this flow ran).
     *
     * Set [forcePasteToken] = true to skip on-device OAuth and use the legacy
     * paste-token path (user runs `rclone authorize` on another machine).
     */
    fun start(
        type: String,
        name: String,
        clientId: String? = null,
        clientSecret: String? = null,
        isReauth: Boolean = false,
        forcePasteToken: Boolean = false,
    ) {
        val addSessionId = currentAddSessionId()
        // UI-M2 belt-and-suspenders: a blank name would have the daemon write a
        // nameless remote and the flow dead-end. Bail with a clear message before
        // launching rather than after the user has signed in.
        if (name.isBlank()) {
            transient.update { it.copy(message = strings.enterNameFirst()) }
            return
        }
        // Double-start guard: a second tap while a flow is live must not build a
        // second orchestrator or re-enter withDaemonForOAuth. The flag is flipped
        // synchronously (before the launch) so back-to-back taps can't race it.
        if (transient.value.oauthInProgress) return
        transient.update { it.copy(oauthInProgress = true, message = null) }
        scope.launch {
            try {
                // The engine holds a refcount LEASE (not its exclusive Mutex) for
                // this block, so the minutes-long paste wait no longer stalls other
                // engine ops (quota, listing, a scheduled sync). Still, only drive the
                // orchestrator in here: the terminal state is returned out of the block
                // and ALL follow-up repository work happens afterwards, so connectivity
                // tests the PERSISTED config rather than the daemon's live working copy.
                val terminal = repository.withDaemonForOAuth { daemon ->
                    val orchestrator = orchestratorFactory()
                    this@DaemonOAuthFlow.orchestrator = orchestrator
                    orchestrator.start(name.trim(), type, clientId, clientSecret, daemon, this, forcePasteToken)
                    // Observe orchestrator state until terminal.
                    orchestrator.state.first { s ->
                        when (s) {
                            // On-device OAuth: open the loopback auth URL in a Custom Tab.
                            // rclone's redirect server catches the provider callback and
                            // unblocks the state machine; this is the normal on-device path.
                            is DaemonOAuthOrchestrator.State.AwaitingAuth -> {
                                onLaunchUrl(s.url)
                                false // keep collecting
                            }
                            // Not terminal: surface rclone's paste instructions and
                            // keep collecting; submitToken resumes the flow.
                            is DaemonOAuthOrchestrator.State.AwaitingTokenPaste -> {
                                transient.update { t -> t.copy(daemonOAuthTokenPrompt = s.instructions) }
                                false
                            }
                            // Not terminal: surface a required-no-default field prompt;
                            // submitFieldAnswer resumes the flow.
                            is DaemonOAuthOrchestrator.State.AwaitingFieldInput -> {
                                val prompt = DaemonOAuthFieldPrompt(
                                    optionName = s.optionName,
                                    label = s.label,
                                    help = s.help,
                                    examples = s.examples,
                                    isPassword = s.isPassword,
                                )
                                transient.update { t -> t.copy(daemonOAuthFieldPrompt = prompt) }
                                false
                            }
                            is DaemonOAuthOrchestrator.State.Complete,
                            is DaemonOAuthOrchestrator.State.Failed,
                            DaemonOAuthOrchestrator.State.TimedOut,
                            DaemonOAuthOrchestrator.State.Cancelled,
                            -> true // terminal
                            else -> false // Idle, Starting — keep collecting
                        }
                    }
                }
                // Lock released; the engine has persisted the daemon-written
                // config. Repository calls are safe again — and connectivity
                // now tests the PERSISTED config, not the daemon's working copy.
                when (terminal) {
                    is DaemonOAuthOrchestrator.State.Complete -> {
                        val connResult = repository.testConnectivity(terminal.remoteName)
                        runCatching { repository.refresh() }
                        if (isReauth) {
                            runCatching { repository.setNeedsReauth(terminal.remoteName, false) }
                            onReauthComplete(terminal.remoteName, true)
                        } else {
                            pendingRemoteResult.created(terminal.remoteName)
                            onAccountAdded(terminal.remoteName, addSessionId)
                        }
                        transient.update {
                            it.copy(
                                oauthInProgress = false,
                                daemonOAuthTokenPrompt = null,
                                daemonOAuthFieldPrompt = null,
                                message = if (isReauth) {
                                    strings.reauthSuccess(terminal.remoteName)
                                } else if (connResult.isFailure) {
                                    strings.connectivityWarning(terminal.remoteName)
                                } else {
                                    strings.addedRemote(terminal.remoteName)
                                },
                            )
                        }
                    }
                    is DaemonOAuthOrchestrator.State.Failed -> {
                        // Only delete a phantom for new-remote flows; re-auth targets a
                        // pre-existing remote that must not be removed on failure.
                        if (!isReauth) deletePhantomRemote(name)
                        if (isReauth) onReauthComplete(name.trim(), false)
                        transient.update {
                            it.copy(
                                oauthInProgress = false,
                                daemonOAuthTokenPrompt = null,
                                daemonOAuthFieldPrompt = null,
                                message = terminal.message,
                            )
                        }
                    }
                    DaemonOAuthOrchestrator.State.TimedOut -> {
                        if (!isReauth) deletePhantomRemote(name)
                        if (isReauth) onReauthComplete(name.trim(), false)
                        transient.update {
                            it.copy(
                                oauthInProgress = false,
                                daemonOAuthTokenPrompt = null,
                                daemonOAuthFieldPrompt = null,
                                message = strings.oauthTimedOut(),
                            )
                        }
                    }
                    DaemonOAuthOrchestrator.State.Cancelled -> {
                        if (!isReauth) deletePhantomRemote(name)
                        if (isReauth) onReauthComplete(name.trim(), false)
                        transient.update {
                            it.copy(
                                oauthInProgress = false,
                                daemonOAuthTokenPrompt = null,
                                daemonOAuthFieldPrompt = null,
                            )
                        }
                    }
                    else -> Unit // unreachable: first{} only returns terminal states
                }
            } catch (e: Throwable) {
                // Cancellation is normal flow control (e.g. VM scope tear-down), not an
                // error to surface — rethrow so the coroutine machinery unwinds cleanly.
                if (e is kotlinx.coroutines.CancellationException) throw e
                transient.update { it.copy(oauthInProgress = false, message = e.toUserMessage()) }
            } finally {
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

    /**
     * rclone-M1: the daemon persists the remote to config BEFORE the OAuth question
     * machine finishes, so a non-Complete terminal (Failed / TimedOut / Cancelled)
     * leaves a token-less phantom that shows in the list and fails syncs. Remove it
     * best-effort once the engine lock is released (this MUST run after
     * withDaemonForOAuth returns — calling deleteRemote inside the block re-acquires
     * the non-reentrant Mutex and deadlocks).
     */
    private suspend fun deletePhantomRemote(name: String) {
        runCatching { repository.deleteRemote(name.trim()) }
    }

    private companion object {
        /** Daemon OAuth flow cap — generous because the paste-token flow has the
         *  user run `rclone authorize` on another machine and paste the result. */
        const val DAEMON_OAUTH_TIMEOUT_MS = 600_000L
    }
}
