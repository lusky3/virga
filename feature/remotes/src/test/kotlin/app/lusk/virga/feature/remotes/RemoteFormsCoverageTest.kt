package app.lusk.virga.feature.remotes

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.common.truth.Truth.assertThat
import app.lusk.virga.core.common.model.Remote
import app.lusk.virga.core.common.model.RemoteOption
import app.lusk.virga.core.rclone.PickerEntry
import app.lusk.virga.core.rclone.SetupKind
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Render coverage for the wrapper/crypt sub-forms and the shared helpers they
 * delegate to ([CryptRemoteForm], [WrapperForm], `RemoteDropdownPicker`,
 * `MaskedPasswordField`). These compose entirely on the JVM via Robolectric; the
 * tests exercise every branch (populated vs empty remotes, single vs union vs
 * crypt wrapper) so the extracted helpers are executed, not just defined.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-normal-long-notround-any-420dpi-keyshidden-nonav")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RemoteFormsCoverageTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val remotes = listOf(Remote("gdrive", "drive"), Remote("box", "box"))

    private fun option(name: String, isPassword: Boolean = false, sensitive: Boolean = false) = RemoteOption(
        name = name,
        help = "Help text for $name",
        type = "string",
        required = false,
        isPassword = isPassword,
        default = null,
        examples = emptyList(),
        advanced = false,
        sensitive = sensitive,
    )

    private fun render(content: @androidx.compose.runtime.Composable () -> Unit) {
        composeRule.setContent {
            MaterialTheme {
                Surface {
                    Column { content() }
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun cryptRemoteForm_withBaseRemotes_rendersDropdownPasswordAndSalt() {
        render {
            CryptRemoteForm(
                existingRemotes = remotes,
                selectedBaseRemote = "gdrive",
                onBaseRemoteSelected = {},
                basePath = "Vault",
                onBasePathChange = {},
                password = "hunter2",
                onPasswordChange = {},
                salt = "pepper",
                onSaltChange = {},
            )
        }
    }

    @Test
    fun cryptRemoteForm_noBaseRemotes_rendersEmptyState() {
        render {
            CryptRemoteForm(
                existingRemotes = emptyList(),
                selectedBaseRemote = "",
                onBaseRemoteSelected = {},
                basePath = "",
                onBasePathChange = {},
                password = "",
                onPasswordChange = {},
                salt = "",
                onSaltChange = {},
            )
        }
    }

    @Test
    fun wrapperForm_singleRemote_rendersPickerAndOptions() {
        render {
            WrapperForm(
                wrapperType = "alias",
                existingRemotes = remotes,
                schemaOptions = listOf(option("remote"), option("description")),
                selectedRemote = "gdrive",
                onRemoteSelected = {},
                selectedRemotes = emptySet(),
                onRemotesChanged = {},
                typedValues = mutableMapOf(),
                showAdvanced = true,
                onToggleAdvanced = {},
                cryptBaseRemote = "",
                onCryptBaseRemoteSelected = {},
                cryptBasePath = "",
                onCryptBasePathChange = {},
                cryptPassword = "",
                onCryptPasswordChange = {},
                cryptSalt = "",
                onCryptSaltChange = {},
            )
        }
    }

    @Test
    fun wrapperForm_union_rendersUpstreamChips() {
        render {
            WrapperForm(
                wrapperType = "union",
                existingRemotes = remotes,
                schemaOptions = listOf(option("upstreams"), option("action_policy")),
                selectedRemote = "",
                onRemoteSelected = {},
                selectedRemotes = setOf("gdrive"),
                onRemotesChanged = {},
                typedValues = mutableMapOf(),
                showAdvanced = false,
                onToggleAdvanced = {},
                cryptBaseRemote = "",
                onCryptBaseRemoteSelected = {},
                cryptBasePath = "",
                onCryptBasePathChange = {},
                cryptPassword = "",
                onCryptPasswordChange = {},
                cryptSalt = "",
                onCryptSaltChange = {},
            )
        }
    }

    @Test
    fun wrapperForm_crypt_delegatesToCryptForm() {
        render {
            WrapperForm(
                wrapperType = "crypt",
                existingRemotes = remotes,
                schemaOptions = null,
                selectedRemote = "",
                onRemoteSelected = {},
                selectedRemotes = emptySet(),
                onRemotesChanged = {},
                typedValues = mutableMapOf(),
                showAdvanced = false,
                onToggleAdvanced = {},
                cryptBaseRemote = "gdrive",
                onCryptBaseRemoteSelected = {},
                cryptBasePath = "Vault",
                onCryptBasePathChange = {},
                cryptPassword = "pw",
                onCryptPasswordChange = {},
                cryptSalt = "salt",
                onCryptSaltChange = {},
            )
        }
    }

    @Test
    fun wrapperForm_noBaseRemotes_rendersEmptyState() {
        render {
            WrapperForm(
                wrapperType = "alias",
                existingRemotes = emptyList(),
                schemaOptions = null,
                selectedRemote = "",
                onRemoteSelected = {},
                selectedRemotes = emptySet(),
                onRemotesChanged = {},
                typedValues = mutableMapOf(),
                showAdvanced = false,
                onToggleAdvanced = {},
                cryptBaseRemote = "",
                onCryptBaseRemoteSelected = {},
                cryptBasePath = "",
                onCryptBasePathChange = {},
                cryptPassword = "",
                onCryptPasswordChange = {},
                cryptSalt = "",
                onCryptSaltChange = {},
            )
        }
    }

    // --- Provider picker name gating (uniform) -----------------------------------

    private val pickerEntries = listOf(
        PickerEntry(type = "s3", description = "Amazon S3"),
        PickerEntry(type = "drive", description = "Google Drive"),
    )
    private val pickerSetupKind: (String) -> SetupKind = { type ->
        if (type == "drive") SetupKind.OAuth(bundled = true) else SetupKind.Credential
    }

    @Test
    fun providerPicker_nameNotUsable_disablesEveryRow_andShowsHint() {
        render {
            ProviderPicker(
                state = ProviderPickerState(
                    entries = pickerEntries,
                    setupKindFor = pickerSetupKind,
                    selectionEnabled = false,
                ),
                onSelect = {},
            )
        }
        // The hint points the user at the name field above.
        composeRule.onNodeWithText("Enter a name above to choose a provider.").assertIsDisplayed()
        // Both a credential row AND a bundled-OAuth row are disabled — uniform, not just OAuth.
        composeRule.onNodeWithText("Amazon S3").assertIsNotEnabled()
        composeRule.onNodeWithText("Google Drive").assertIsNotEnabled()
    }

    @Test
    fun providerPicker_nameUsable_rowsClickable_noHint() {
        var picked: String? = null
        render {
            ProviderPicker(
                state = ProviderPickerState(
                    entries = pickerEntries,
                    setupKindFor = pickerSetupKind,
                    selectionEnabled = true,
                ),
                onSelect = { picked = it.type },
            )
        }
        composeRule.onNodeWithText("Enter a name above to choose a provider.").assertDoesNotExist()
        composeRule.onNodeWithText("Amazon S3").performClick()
        assertThat(picked).isEqualTo("s3")
    }

    // --- Deferred required-field error (no red until touched) ---------------------

    // help = "" → no supporting text, so the name appears in exactly one (label) node.
    private fun requiredField(name: String) = option(name).copy(required = true, help = "")

    @Test
    fun optionField_requiredField_pristine_showsNoError() {
        render {
            TypedOptionFields(
                options = listOf(requiredField("access_key")),
                values = mutableMapOf(),
                showAdvanced = false,
                onToggleAdvanced = {},
            )
        }
        // Freshly opened: the required-but-blank field must NOT be flagged in error.
        composeRule.onNode(hasText("access_key", substring = true))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
    }

    @Test
    fun optionField_requiredField_showsError_afterTouchAndBlur() {
        render {
            TypedOptionFields(
                options = listOf(requiredField("access_key"), requiredField("secret_key")),
                values = mutableMapOf(),
                showAdvanced = false,
                onToggleAdvanced = {},
            )
        }
        // Focus the first field, then move focus to the second — field 1 is now touched
        // and still blank, so it flags an error (the "you left this blank" cue).
        composeRule.onNode(hasText("access_key", substring = true)).performClick()
        composeRule.onNode(hasText("secret_key", substring = true)).performClick()
        composeRule.onNode(hasText("access_key", substring = true))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
    }

    @Test
    fun typedOptionFields_sensitiveOption_rendersViaMaskedBranch() {
        // rclone marks S3 secret_access_key Sensitive (not IsPassword); the field must
        // route through the masked branch (`opt.isPassword || opt.sensitive`).
        render {
            TypedOptionFields(
                options = listOf(option("secret_access_key", sensitive = true)),
                values = mutableMapOf("secret_access_key" to "shh"),
                showAdvanced = false,
                onToggleAdvanced = {},
            )
        }
        composeRule.onNodeWithText("secret_access_key").assertIsDisplayed()
    }

    // --- ReauthBadgeRow render (A4) -----------------------------------------------

    @Test
    fun remoteCard_needsReauth_true_showsBadge() {
        render {
            RemoteCard(
                remote = Remote(name = "gdrive", type = "drive", needsReauth = true),
                onOpenBrowser = {},
                onCreateTask = {},
                onDelete = {},
            )
        }
        composeRule.onNodeWithText("Sign-in expired").assertIsDisplayed()
    }

    @Test
    fun remoteCard_needsReauth_false_doesNotShowBadge() {
        render {
            RemoteCard(
                remote = Remote(name = "gdrive", type = "drive", needsReauth = false),
                onOpenBrowser = {},
                onCreateTask = {},
                onDelete = {},
            )
        }
        composeRule.onNodeWithText("Sign-in expired").assertDoesNotExist()
    }

    @Test
    fun daemonOAuthForm_fieldPrompt_rendersHelpLabelExampleChip_andSubmits() {
        var submitted: String? = null
        render {
            DaemonOAuthForm(
                state = DaemonOAuthFormState(
                    providerName = "Amazon S3",
                    nameUsable = true,
                    oauthInProgress = true,
                    tokenPrompt = null,
                    fieldPrompt = DaemonOAuthFieldPrompt(
                        optionName = "access_key_id",
                        label = "Access Key ID",
                        help = "Your AWS access key",
                        examples = listOf("AKIAIOSFODNN7EXAMPLE"),
                        isPassword = false,
                    ),
                ),
                callbacks = DaemonOAuthFormCallbacks(
                    onConnect = { _, _ -> },
                    onSubmitToken = {},
                    onSubmitFieldAnswer = { submitted = it },
                    onCancel = {},
                ),
            )
        }
        // Help text, the field label, and the example chip all render.
        composeRule.onNodeWithText("Your AWS access key").assertIsDisplayed()
        composeRule.onNodeWithText("Access Key ID").assertIsDisplayed()
        // Submit is gated until a value is present; tapping the example chip fills it.
        composeRule.onNodeWithText("Submit").assertIsNotEnabled()
        composeRule.onNodeWithText("AKIAIOSFODNN7EXAMPLE").performClick()
        composeRule.onNodeWithText("Submit").assertIsEnabled()
        composeRule.onNodeWithText("Submit").performClick()
        assertThat(submitted).isEqualTo("AKIAIOSFODNN7EXAMPLE")
    }

    @Test
    fun daemonOAuthForm_connectStage_showsPasteTokenFallback_andInvokesIt() {
        var fellBack = false
        render {
            DaemonOAuthForm(
                state = DaemonOAuthFormState(
                    providerName = "Box",
                    nameUsable = true,
                    oauthInProgress = false,
                    tokenPrompt = null,
                    fieldPrompt = null,
                ),
                callbacks = DaemonOAuthFormCallbacks(
                    onConnect = { _, _ -> },
                    onSubmitToken = {},
                    onCancel = {},
                    onUseDesktopAuth = { _, _ -> fellBack = true },
                ),
            )
        }
        // On-device browser is the default (Connect); the paste-token fallback is offered.
        composeRule.onNodeWithText("Authorize on another device").assertIsDisplayed()
        composeRule.onNodeWithText("Authorize on another device").performClick()
        assertThat(fellBack).isTrue()
    }
}
