package app.lusk.virga.feature.remotes

import android.content.Context
import app.lusk.virga.core.common.error.toUserMessage
import app.lusk.virga.core.data.PendingRemoteResult
import app.lusk.virga.core.data.RemoteRepository
import app.lusk.virga.core.datastore.OAuthKeyStore
import app.lusk.virga.core.rclone.oauth.OAuthConfig
import app.lusk.virga.core.rclone.oauth.OAuthProvider
import app.lusk.virga.core.rclone.oauth.OAuthProviders
import app.lusk.virga.core.rclone.oauth.OAuthResult
import app.lusk.virga.core.rclone.oauth.OAuthStore
import app.lusk.virga.core.rclone.oauth.OAuthTokenExchanger
import app.lusk.virga.core.rclone.oauth.Pkce
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Drives the bundled (Custom Tabs + PKCE) OAuth flow on behalf of
 * [RemotesViewModel]: builds the authorize URL, registers the pending auth,
 * and completes redirect results by exchanging the code and creating the
 * remote. Extracted as a collaborator so the VM stays focused on screen
 * state; [RemotesViewModel.startOAuth] and the redirect-result collector
 * delegate here unchanged.
 *
 * [transient] is the VM's transient UI state, shared (not copied) so
 * `oauthInProgress` / `message` updates land in the same flow the UI observes.
 */
internal class SystemOAuthFlow(
    private val context: Context,
    private val repository: RemoteRepository,
    private val oauthConfig: OAuthConfig,
    private val oauthStore: OAuthStore,
    private val tokenExchanger: OAuthTokenExchanger,
    private val oauthKeyStore: OAuthKeyStore,
    private val pendingRemoteResult: PendingRemoteResult,
    private val transient: MutableStateFlow<RemotesTransientState>,
    private val onLaunchUrl: (String) -> Unit,
    /** Called when a re-auth flow completes. [success] is true on token exchange OK. */
    private val onReauthComplete: (remoteName: String, success: Boolean) -> Unit = { _, _ -> },
    /**
     * Called when a BYO-Google-with-secret flow is detected; hands off to the
     * daemon OAuth path instead of Custom Tabs. See [ByoGoogleDaemonCallback].
     */
    private val onDaemonOAuth: ByoGoogleDaemonCallback = {},
    /** Called when a non-reauth OAuth flow successfully adds a new remote. */
    private val onAccountAdded: (remoteName: String, sessionId: Long) -> Unit = { _, _ -> },
    /** Unique owner tag so only the originating ViewModel claims its redirect result. */
    private val ownerId: String? = null,
    /** Supplies the active Add-sheet session ID when [start] registers a pending auth. */
    private val currentAddSessionId: () -> Long = { 0L },
) {
    /** Add-sheet session active when [start] registered the pending OAuth flow. */
    private var pendingAddSessionId: Long = 0L

    /** Monotonic epoch bumped by [cancel] to invalidate any in-flight [onResult] exchange. */
    private var cancelEpoch: Long = 0L

    /** Active coroutine processing a redirect result; cancelled on [cancel]. */
    private var activeResultJob: Job? = null

    /**
     * Starts the OAuth flow for [provider]; the authorize URL surfaces via [onLaunchUrl].
     * Set [isReauth] = true when re-authenticating an existing remote so the result
     * handler clears needsReauth on success instead of reporting it as a new addition.
     *
     * When the user has set BOTH a BYO Google client ID and a BYO client secret, the flow
     * is routed through [onDaemonOAuth] instead of the PKCE Custom-Tabs path, because a
     * BYO Google client's reverse-domain redirect can't be registered in the manifest at
     * runtime (UI-M1). With a secret, the rclone daemon flow can complete the authorization
     * without the app redirect scheme. The unsupported-BYO message fires only when the
     * override client ID is present but NO secret is provided (PKCE BYO-Google can't work).
     */
    suspend fun start(
        provider: OAuthProvider,
        remoteName: String,
        isReauth: Boolean = false,
    ) {
        val addSessionId = currentAddSessionId()
        // A blank name would dead-end after sign-in with a misleading "state mismatch".
        if (remoteName.isBlank()) {
            failStart(remoteName, isReauth, context.getString(R.string.remotes_msg_enter_name_first))
            return
        }
        // Prefer the user's own client ID over the shared built-in one.
        val override = oauthKeyStore.clientId(provider.id)
        val clientId = override ?: oauthConfig.clientId(provider.id)
        if (clientId.isBlank()) {
            failStart(
                remoteName,
                isReauth,
                context.getString(R.string.remotes_msg_oauth_not_configured, provider.displayName),
            )
            return
        }
        val byoSecret = if (override != null) oauthKeyStore.clientSecret(provider.id) else null
        if (shouldUseDaemonForByoGoogle(provider.id, override, byoSecret)) {
            val req = DaemonOAuthStartRequest(provider.type, remoteName, override, byoSecret, isReauth)
            onDaemonOAuth(req.copy(addSessionId = addSessionId))
            return
        }
        // Resolve the redirect URI (recomputed for a BYO Google client) and reject the
        // runtime-unregisterable BYO-Google scheme; a null result means the flow was
        // refused and the user-facing message is already set.
        val redirectUri = resolveRedirectUri(provider, clientId, override)
            ?: return failStart(remoteName, isReauth)
        val pending = OAuthTokenExchanger.PendingAuth(
            provider = provider,
            // Opaque CSRF nonce from the same SecureRandom generator as the verifier.
            state = Pkce.newVerifier(),
            verifier = Pkce.newVerifier(),
            clientId = clientId,
            redirectUri = redirectUri,
            remoteName = remoteName,
            isReauth = isReauth,
        )
        pendingAddSessionId = addSessionId
        oauthStore.startPending(pending, ownerId)
        transient.update {
            it.copy(
                oauthInProgress = true,
                activeOAuthOwner = SYSTEM_OAUTH_OWNER,
                message = null,
            )
        }
        onLaunchUrl(tokenExchanger.authorizeUrl(pending))
    }

    private fun failStart(remoteName: String, isReauth: Boolean, message: String? = null) {
        if (isReauth) onReauthComplete(remoteName, false)
        if (message != null) transient.value = transient.value.copy(message = message)
    }

    /**
     * Aborts an in-flight Custom-Tabs OAuth flow when the user dismisses the browser
     * without completing sign-in. No redirect is delivered in that case, so [onResult]
     * never fires and the progress spinner would otherwise hang indefinitely. Drops the
     * pending authorization and clears the in-progress flags, leaving any [Remote.needsReauth]
     * badge intact so a re-auth can be retried.
     */
    fun cancel() {
        cancelEpoch++
        activeResultJob?.cancel()
        activeResultJob = null
        oauthStore.clear()
        transient.update {
            it.copy(
                oauthInProgress = false,
                activeOAuthOwner = null,
                reauthInProgress = emptySet(),
                message = context.getString(R.string.remotes_msg_sign_in_canceled),
            )
        }
    }

    /**
     * Resolves the redirect URI for [provider] given the resolved [clientId] and whether
     * a BYO [override] client is in use. Google derives its redirect from the client ID,
     * so a BYO Google client needs its redirect recomputed from the user's ID.
     *
     * UI-M1: a BYO Google client derives a reverse-domain redirect scheme from the user's
     * client ID, but the manifest intent-filter only advertises the scheme baked from the
     * BUILT-IN client ID — so the OS routes the redirect to no activity and the flow
     * dead-ends after sign-in. The manifest scheme cannot be registered at runtime, so
     * returns null (and sets the user-facing message) when the BYO Google redirect differs
     * from the built-in one. This branch is only reached when NO BYO secret is set (i.e.
     * the daemon-routing guard in [start] has already returned for the with-secret case).
     */
    private fun resolveRedirectUri(provider: OAuthProvider, clientId: String, override: String?): String? {
        val isByoGoogle = provider.id == OAuthProviders.GoogleDrive.id && override != null
        val builtInRedirect = oauthConfig.redirectUri(provider.id)
        val redirectUri = if (isByoGoogle) {
            OAuthConfig.googleAndroidRedirect(clientId, builtInRedirect)
        } else {
            builtInRedirect
        }
        if (isByoGoogle && redirectUri != builtInRedirect) {
            transient.value = transient.value.copy(
                message = context.getString(R.string.remotes_msg_byo_google_unsupported),
            )
            return null
        }
        return redirectUri
    }

    /**
     * Validates [result] against the pending OAuth state BEFORE touching any
     * in-flight [activeResultJob], so an unrelated or duplicate redirect from
     * another app cannot cancel a valid token exchange (CWE-20).
     */
    fun launchResult(scope: CoroutineScope, result: OAuthResult) {
        if (result is OAuthResult.Error) {
            handleErrorResult(result)
            return
        }
        val success = result as OAuthResult.Success
        val pending = oauthStore.consume(success.state)
        if (pending == null || pending.remoteName.isBlank()) {
            // Ignore unrelated/duplicate redirects while a valid exchange is active.
            if (activeResultJob?.isActive != true) {
                val msg = context.getString(R.string.remotes_msg_state_mismatch)
                transient.clearSystemProgress(msg)
            }
            return
        }
        activeResultJob?.cancel()
        val job = scope.launch { exchangeAndSave(pending, success.code) }
        activeResultJob = job
        job.invokeOnCompletion { if (activeResultJob === job) activeResultJob = null }
    }

    private fun handleErrorResult(err: OAuthResult.Error) {
        val consumed = err.state?.let { oauthStore.consume(it) }
        if (consumed != null) {
            if (consumed.isReauth) onReauthComplete(consumed.remoteName, false)
            val msg = context.getString(
                R.string.remotes_msg_sign_in_failed,
                friendlyOAuthError(context, err.message),
            )
            transient.clearSystemProgress(msg)
        } else if (activeResultJob?.isActive != true) {
            transient.clearSystemProgress()
        }
    }

    private suspend fun exchangeAndSave(
        pending: OAuthTokenExchanger.PendingAuth,
        code: String,
    ) {
        val completedSessionId = pendingAddSessionId
        val epoch = cancelEpoch
        val paramsResult = tokenExchanger.exchange(pending, code).fold(
            onSuccess = { tokenJson ->
                if (epoch != cancelEpoch) return
                tokenExchanger.providerConfigExtras(pending.provider, tokenJson)
                    .map { extras -> mapOf("token" to tokenJson, "client_id" to pending.clientId) + extras }
            },
            onFailure = { Result.failure(it) },
        )
        if (epoch != cancelEpoch) return
        val params = paramsResult.getOrElse { error ->
            if (pending.isReauth) onReauthComplete(pending.remoteName, false)
            transient.clearSystemProgress(error.toUserMessage())
            return
        }
        val createResult = if (pending.isReauth) {
            // config/create replaces the whole section and would drop the account's other
            // settings (root folder, scope, ...). config/update keeps them. The built-in
            // sign-in is a public client, so blank any client_secret left over from a
            // different key: it would make the token refresh fail.
            // Non-cancellable so Cancel during the post-write refresh cannot report a saved
            // token as a failure and leave the warning set.
            withContext(NonCancellable) {
                repository.updateRemote(pending.remoteName, params + ("client_secret" to ""))
            }
        } else {
            repository.addRemote(pending.remoteName, pending.provider.type, params)
        }
        finalizeRemoteSave(pending, createResult, completedSessionId, epoch)
    }

    private suspend fun finalizeRemoteSave(
        pending: OAuthTokenExchanger.PendingAuth,
        createResult: Result<Unit>,
        completedSessionId: Long,
        epoch: Long,
    ) {
        val remoteName = pending.remoteName
        if (createResult.isSuccess) {
            // Remote is already committed on disk; finish reauth / completion
            // bookkeeping even if Cancel raced with post-commit refresh.
            recordCommittedSave(pending, completedSessionId)
        } else if (epoch == cancelEpoch && pending.isReauth) {
            onReauthComplete(remoteName, false)
        }
        if (epoch != cancelEpoch) return
        val connectivityWarning = createResult.isSuccess && repository.testConnectivity(remoteName).isFailure
        if (epoch != cancelEpoch) return
        val msg = saveOutcomeMessage(context, pending, createResult, connectivityWarning)
        transient.clearSystemProgress(msg)
    }

    private suspend fun recordCommittedSave(
        pending: OAuthTokenExchanger.PendingAuth,
        completedSessionId: Long,
    ) {
        val remoteName = pending.remoteName
        withContext(NonCancellable) {
            if (pending.isReauth) {
                runCatching { repository.setNeedsReauth(remoteName, false) }
                onReauthComplete(remoteName, true)
            } else {
                pendingRemoteResult.created(remoteName)
                onAccountAdded(remoteName, completedSessionId)
            }
        }
    }
}

private const val SYSTEM_OAUTH_OWNER = "system"

private fun MutableStateFlow<RemotesTransientState>.clearSystemProgress(message: String? = null) {
    update { state ->
        val ownsProgress = state.activeOAuthOwner == null || state.activeOAuthOwner == SYSTEM_OAUTH_OWNER
        val next = if (ownsProgress) {
            state.copy(oauthInProgress = false, activeOAuthOwner = null)
        } else {
            state
        }
        if (message != null) next.copy(message = message) else next
    }
}

/**
 * Maps a provider-supplied OAuth2 `error` code (RFC 6749 §4.1.2.1) to a friendly,
 * localized message. Unknown values are surfaced whitespace-collapsed and length-
 * capped rather than echoing arbitrary provider text verbatim into the UI.
 */
private fun friendlyOAuthError(context: Context, raw: String): String = when (raw.trim().lowercase()) {
    "access_denied" -> context.getString(R.string.remotes_oauth_err_access_denied)
    "invalid_scope" -> context.getString(R.string.remotes_oauth_err_invalid_scope)
    "server_error" -> context.getString(R.string.remotes_oauth_err_server_error)
    "temporarily_unavailable" -> context.getString(R.string.remotes_oauth_err_temporarily_unavailable)
    else -> raw.replace(Regex("\\s+"), " ").trim().take(120)
}

private fun saveOutcomeMessage(
    context: Context,
    pending: OAuthTokenExchanger.PendingAuth,
    createResult: Result<Unit>,
    connectivityWarning: Boolean,
): String = when {
    createResult.isFailure ->
        createResult.exceptionOrNull()?.toUserMessage()
            ?: context.getString(R.string.remotes_msg_could_not_save)
    pending.isReauth -> context.getString(R.string.remotes_msg_reauth_success, pending.remoteName)
    connectivityWarning -> context.getString(R.string.remotes_msg_connectivity_warning, pending.remoteName)
    else -> context.getString(R.string.remotes_msg_added_remote, pending.provider.displayName, pending.remoteName)
}

/**
 * Callback invoked when a BYO-Google-with-secret flow must be handed off to the
 * rclone daemon path instead of Custom Tabs, preserving the originating
 * [DaemonOAuthStartRequest.addSessionId] and [DaemonOAuthStartRequest.isReauth].
 */
internal typealias ByoGoogleDaemonCallback = (DaemonOAuthStartRequest) -> Unit

/**
 * True when the OAuth flow for a Google Drive provider should be routed through the
 * rclone daemon instead of the Custom-Tabs PKCE path.
 *
 * Routing condition: the provider is Google Drive, the user has set a BYO client ID
 * ([override] is non-null), AND a BYO client secret ([secret] is non-null/blank).
 * With both credentials present the daemon flow can complete without the app-registered
 * redirect scheme, making BYO-Google viable. Without a secret the PKCE path would be
 * attempted — but its redirect scheme can't be registered at runtime (UI-M1), so the
 * caller keeps the existing unsupported message for that sub-case.
 *
 * Extracted as a pure top-level function so it can be unit-tested without instantiating
 * the full flow.
 */
internal fun shouldUseDaemonForByoGoogle(
    providerId: String,
    override: String?,
    secret: String?,
): Boolean = providerId == OAuthProviders.GoogleDrive.id &&
    !override.isNullOrBlank() &&
    !secret.isNullOrBlank()
