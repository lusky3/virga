package app.lusk.virga.core.rclone

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Test

class PartialSuccessGateTest {
    private fun stats(errors: Int, transfers: Int, checks: Int, fatal: Boolean = false) = buildJsonObject {
        put("errors", errors); put("transfers", transfers); put("checks", checks); put("fatalError", fatal)
    }

    @Test fun `errors with transfers is partial success`() =
        assertThat(isPartialSuccess(stats(1, 2, 0), requireWork = true)).isTrue()

    @Test fun `errors with checks only is partial success`() =
        assertThat(isPartialSuccess(stats(1, 0, 1), requireWork = true)).isTrue()

    @Test fun `errors with no work is not partial success`() =
        assertThat(isPartialSuccess(stats(1, 0, 0), requireWork = true)).isFalse()

    @Test fun `no errors is not partial success`() =
        assertThat(isPartialSuccess(stats(0, 3, 3), requireWork = true)).isFalse()

    @Test fun `fatal error is not partial success`() =
        assertThat(isPartialSuccess(stats(1, 3, 3, fatal = true), requireWork = true)).isFalse()

    @Test fun `work is not required when requireWork is false`() =
        assertThat(isPartialSuccess(stats(3, 0, 0), requireWork = false)).isTrue()

    @Test fun `missing fields count as zero`() =
        assertThat(isPartialSuccess(buildJsonObject {}, requireWork = false)).isFalse()
}
