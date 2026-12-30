package app.lusk.virga.feature.remotes

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class SupportsReauthTest {
    @Test fun `oauth account types offer signing in again`() {
        assertThat(supportsReauth("drive")).isTrue()
        assertThat(supportsReauth("Drive")).isTrue()
        assertThat(supportsReauth("onedrive")).isTrue()
        assertThat(supportsReauth("dropbox")).isTrue()
    }

    @Test fun `accounts without an oauth sign-in do not`() {
        assertThat(supportsReauth("sftp")).isFalse()
        assertThat(supportsReauth("s3")).isFalse()
        assertThat(supportsReauth("crypt")).isFalse()
    }
}
