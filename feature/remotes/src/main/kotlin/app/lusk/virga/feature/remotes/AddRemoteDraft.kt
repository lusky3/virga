package app.lusk.virga.feature.remotes

import app.lusk.virga.core.common.model.Remote
import app.lusk.virga.core.common.model.RemoteOption
import app.lusk.virga.core.common.model.RemoteProvider
import app.lusk.virga.core.rclone.PickerEntry
import app.lusk.virga.core.rclone.ProviderCatalog
import app.lusk.virga.core.rclone.SetupKind
import app.lusk.virga.core.rclone.oauth.OAuthConfig
import app.lusk.virga.core.rclone.oauth.OAuthProvider
import app.lusk.virga.core.rclone.oauth.OAuthProviders

/**
 * Step in the Add Remote sheet state machine. Kept in [RemotesViewModel] memory
 * only (never in saved instance state).
 */
sealed interface AddStep {
    data object Picker : AddStep
    data class CredentialForm(
        val type: String,
        val description: String,
        val isOAuthByok: Boolean = false,
    ) : AddStep
    data class WrapperPlaceholder(val type: String) : AddStep
}

/**
 * In-memory draft for the "Use your own keys" expandable section. Held in
 * [RemotesViewModel] so edits survive rotation without writing keys to saved state.
 */
data class ByoKeysDraft(
    val expanded: Boolean = false,
    val selectedProviderId: String = "",
    val clientId: String = "",
    val clientKey: String = "",
)

/**
 * In-memory draft for [DaemonOAuthForm]. Held in [RemotesViewModel] so client
 * credentials, pasted tokens, and field answers survive rotation without ever
 * entering saved instance state.
 */
data class DaemonOAuthDraft(
    val clientId: String = "",
    val clientKey: String = "",
    val token: String = "",
    val fieldAnswer: String = "",
)

/**
 * In-memory draft for the Add Remote sheet, held in [RemotesViewModel] so it
 * survives configuration changes (rotation) without ever writing passwords,
 * keys, or tokens into Android's saved instance state Bundle.
 */
data class AddRemoteDraft(
    val step: AddStep = AddStep.Picker,
    val name: String = "",
    val type: String = "",
    val pickerQuery: String = "",
    val params: String = "",
    val typedValues: Map<String, String> = emptyMap(),
    val showAdvanced: Boolean = false,
    val cryptBaseRemote: String = "",
    val cryptBasePath: String = "",
    val cryptPass: String = "",
    val cryptSalt: String = "",
    val wrapperSelectedRemote: String = "",
    val wrapperSelectedRemotes: Set<String> = emptySet(),
    val wrapperTypedValues: Map<String, String> = emptyMap(),
    val wrapperShowAdvanced: Boolean = false,
    val daemon: DaemonOAuthDraft = DaemonOAuthDraft(),
    val byo: ByoKeysDraft = ByoKeysDraft(),
    val error: String? = null,
) {
    /**
     * Updates [type], resetting type-specific typed fields when the backend
     * changes and clearing crypt fields when switching away from `crypt`.
     */
    fun withType(newType: String): AddRemoteDraft {
        val typeChanged = newType != type
        val isCrypt = newType.trim().equals("crypt", ignoreCase = true)
        return copy(
            type = newType,
            typedValues = if (typeChanged) emptyMap() else typedValues,
            showAdvanced = if (typeChanged) false else showAdvanced,
            cryptBaseRemote = if (isCrypt) cryptBaseRemote else "",
            cryptBasePath = if (isCrypt) cryptBasePath else "",
            cryptPass = if (isCrypt) cryptPass else "",
            cryptSalt = if (isCrypt) cryptSalt else "",
        )
    }

    /**
     * Updates [step], clearing wrapper draft fields when leaving a wrapper step
     * and clearing type/daemon/error fields when returning to [AddStep.Picker].
     */
    fun withStep(newStep: AddStep): AddRemoteDraft {
        val keepWrapper = newStep is AddStep.WrapperPlaceholder
        val backToPicker = newStep == AddStep.Picker
        val base = if (backToPicker) withType("") else this
        return base.copy(
            step = newStep,
            wrapperSelectedRemote = if (keepWrapper) base.wrapperSelectedRemote else "",
            wrapperSelectedRemotes = if (keepWrapper) base.wrapperSelectedRemotes else emptySet(),
            wrapperTypedValues = if (keepWrapper) base.wrapperTypedValues else emptyMap(),
            wrapperShowAdvanced = if (keepWrapper) base.wrapperShowAdvanced else false,
            daemon = if (backToPicker) DaemonOAuthDraft() else base.daemon,
            error = if (backToPicker) null else base.error,
        )
    }
}

/**
 * In-memory edits for the active [EditModeState], held in [RemotesViewModel] so
 * typed changes (including new sensitive values) survive rotation without
 * touching saved instance state.
 */
data class EditRemoteDraft(
    val values: Map<String, String> = emptyMap(),
    val showAdvanced: Boolean = false,
    val seededForRemote: String? = null,
    val error: String? = null,
)

/** State inputs for [AddRemoteDialog]. */
internal data class AddRemoteDialogState(
    val oauthProviders: List<OAuthProvider>,
    val error: String?,
    val customClientIds: Map<String, String>,
    val providersLoaded: List<RemoteProvider>?,
    val pickerEntries: List<PickerEntry>? = null,
    val existingRemotes: List<Remote> = emptyList(),
    val oauthInProgress: Boolean = false,
    val daemonOAuthTokenPrompt: String? = null,
    val daemonOAuthFieldPrompt: DaemonOAuthFieldPrompt? = null,
    val editMode: EditModeState? = null,
    val draft: AddRemoteDraft = AddRemoteDraft(),
    val editDraft: EditRemoteDraft = EditRemoteDraft(),
    val customClientIdsLoaded: Boolean = true,
)

/** Callbacks for [AddRemoteDialog]. */
internal data class AddRemoteDialogCallbacks(
    val onEnsureProviders: () -> Unit,
    val allOptionsForBackend: (String) -> List<RemoteOption>?,
    val setupKindFor: (String) -> SetupKind = { SetupKind.Credential },
    val onDismiss: () -> Unit,
    val onManualConfirm: (name: String, type: String, params: Map<String, String>) -> Unit,
    val onEditConfirm: (values: Map<String, String>) -> Unit = {},
    val onCryptConfirm: (name: String, baseRemote: String, basePath: String, password: String, salt: String) -> Unit = { _, _, _, _, _ -> },
    val onWrapperConfirm: (name: String, type: String, params: String) -> Unit = { _, _, _ -> },
    val onOAuth: (provider: OAuthProvider, name: String) -> Unit,
    val onDaemonOAuth: (type: String, name: String, clientId: String?, clientSecret: String?) -> Unit = { _, _, _, _ -> },
    val onDaemonOAuthDesktop: (type: String, name: String, clientId: String?, clientSecret: String?) -> Unit = { _, _, _, _ -> },
    val onSubmitDaemonOAuthToken: (String) -> Unit = {},
    val onSubmitDaemonOAuthFieldAnswer: (String) -> Unit = {},
    val onCancelDaemonOAuth: () -> Unit = {},
    val onSaveClientId: (providerId: String, clientId: String) -> Unit,
    val onClearClientId: (providerId: String) -> Unit,
    val onSaveClientSecret: (providerId: String, secret: String) -> Unit = { _, _ -> },
    val onClearClientSecret: (providerId: String) -> Unit = { _ -> },
    /** When non-null, draft updates are stored in [RemotesViewModel] memory. */
    val onUpdateDraft: (((AddRemoteDraft) -> AddRemoteDraft) -> Unit)? = null,
    /** When non-null, edit-mode updates are stored in [RemotesViewModel] memory. */
    val onUpdateEditDraft: (((EditRemoteDraft) -> EditRemoteDraft) -> Unit)? = null,
)

/**
 * Returns the option names marked either [RemoteOption.isPassword] or
 * [RemoteOption.sensitive]. Used both when seeding edit mode and when deciding
 * whether to show the "leave blank to keep current" hint.
 */
internal fun sensitiveOptionKeys(options: List<RemoteOption>): Set<String> =
    options.filter { it.isPassword || it.sensitive }.map { it.name }.toSet()

/**
 * True when either a user-saved custom client ID or a built-in client ID is
 * configured for [providerId].
 */
internal fun hasOAuthClientId(
    providerId: String,
    oauthConfig: OAuthConfig,
    customClientIds: Map<String, String>,
): Boolean = !customClientIds[providerId].isNullOrBlank() ||
    oauthConfig.clientId(providerId).isNotBlank()

/**
 * Routes a backend [type] using [catalog], downgrading a bundled OAuth provider
 * (Google Drive, OneDrive, Dropbox) to `SetupKind.OAuth(bundled = false)` when
 * neither a built-in nor a user-saved client ID is configured (e.g. F-Droid
 * builds where baked service config is blank). That opens the rclone daemon
 * OAuth form, which signs in with rclone's own client ID or optional user keys.
 */
internal fun resolveSetupKind(
    type: String,
    catalog: ProviderCatalog?,
    oauthConfig: OAuthConfig,
    customClientIds: Map<String, String>,
): SetupKind {
    val kind = catalog?.setupKind(type) ?: SetupKind.Credential
    if (kind !is SetupKind.OAuth || !kind.bundled) return kind
    val provider = OAuthProviders.All.firstOrNull { it.type.equals(type, ignoreCase = true) }
        ?: return SetupKind.OAuth(bundled = false)
    return if (hasOAuthClientId(provider.id, oauthConfig, customClientIds)) {
        kind
    } else {
        SetupKind.OAuth(bundled = false)
    }
}

/**
 * MutableMap adapter backed by an immutable [initial] snapshot from ViewModel
 * state, forwarding incremental mutations via [onTransform] so concurrent
 * async writes (e.g. SFTP key file import) merge into the latest draft instead
 * of overwriting intervening edits to other keys.
 */
internal val DEBUG_TRACE = java.util.concurrent.CopyOnWriteArrayList<String>()

internal class DraftMutableMap(
    initial: Map<String, String>,
    private val onTransform: ((Map<String, String>) -> Map<String, String>) -> Unit,
) : AbstractMutableMap<String, String>() {

    private val backing = LinkedHashMap(initial)

    override val entries: MutableSet<MutableMap.MutableEntry<String, String>>
        get() = backing.entries

    override fun get(key: String): String? = backing[key]

    override fun containsKey(key: String): Boolean = backing.containsKey(key)

    override fun put(key: String, value: String): String? {
        val prev = backing.put(key, value)
        if (value.isEmpty() && !prev.isNullOrEmpty()) {
            DEBUG_TRACE.add(Throwable("put($key, empty) prev=$prev").stackTraceToString().lines().take(25).joinToString("\n"))
        }
        onTransform { current -> current + (key to value) }
        return prev
    }

    override fun remove(key: String): String? {
        val prev = backing.remove(key)
        if (prev != null) onTransform { current -> current - key }
        return prev
    }

    override fun clear() {
        if (backing.isNotEmpty()) {
            backing.clear()
            onTransform { emptyMap() }
        }
    }
}

/**
 * Builds the key=value parameter text for a wrapper remote.
 * Union uses `upstreams = remote1: remote2:`, others use `remote = name:`.
 */
internal fun buildWrapperParams(
    isUnion: Boolean,
    selectedRemote: String,
    selectedRemotes: Set<String>,
    typedValues: Map<String, String>,
): String {
    val baseParam = if (isUnion) {
        "upstreams=" + selectedRemotes.joinToString(" ") { "$it:" }
    } else {
        "remote=$selectedRemote:"
    }
    val extras = typedValues.entries
        .filter { (_, v) -> v.isNotBlank() }
        .joinToString("\n") { (k, v) -> "$k=$v" }
    return if (extras.isBlank()) baseParam else "$baseParam\n$extras"
}
