package app.lusk.virga.sync

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SignInErrorTest {
    @Test fun `expired token is a sign-in error`() =
        assertThat(isSignInError("oauth2: cannot fetch token: 401 Unauthorized")).isTrue()

    @Test fun `unreadable local file is not a sign-in error`() =
        assertThat(isSignInError("failed to open source object: permission denied")).isFalse()

    @Test fun `per-file access denied is not a sign-in error`() {
        assertThat(isSignInError("Access Denied on file")).isFalse()
        assertThat(isSignInError("AccessDenied: unauthorized")).isFalse()
    }

    @Test fun `unrelated error is not a sign-in error`() =
        assertThat(isSignInError("directory not found")).isFalse()
}
