package app.lusk.virga.core.common.util

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class RedactionTest {

    @Test fun `secrets collapses token assignments with = or colon`() {
        // Fixtures are obviously-fake placeholders (no real token shapes) so secret
        // scanners don't flag the test source.
        assertThat(Redaction.secrets("access_token=FAKE-TOKEN-VALUE end"))
            .isEqualTo("access_token=<redacted> end")
        assertThat(Redaction.secrets("client_secret: FAKE-SECRET")).isEqualTo("client_secret=<redacted>")
        assertThat(Redaction.secrets("password = FAKE-PW")).isEqualTo("password=<redacted>")
    }

    @Test fun `secrets collapses JSON-quoted secret keys`() {
        // rclone stores tokens as JSON; the closing quote sits between keyword and `:`.
        val out = Redaction.secrets("""{"access_token":"FAKE-JSON-TOKEN","expiry":"x"}""")
        assertThat(out).doesNotContain("FAKE-JSON-TOKEN")
        assertThat(out).contains("access_token=<redacted>")
    }

    @Test fun `secrets redacts a whole braced token value with and without spaces`() {
        val spaced = Redaction.secrets("""token = {"access_token": "EXAMPLE_AT", "expiry": "EXAMPLE_EXP"} after""")
        assertThat(spaced).isEqualTo("token=<redacted> after")
        val tight = Redaction.secrets("""token={"access_token":"EXAMPLE_AT","expiry":"EXAMPLE_EXP"} after""")
        assertThat(tight).isEqualTo("token=<redacted> after")
    }

    @Test fun `secrets redacts nested braces and a value cut off before its closing brace`() {
        val nested = Redaction.secrets("""token: {"a": {"access_token": "EXAMPLE_AT"}, "b": "}EXAMPLE_B"} tail""")
        assertThat(nested).isEqualTo("token=<redacted> tail")
        val cut = Redaction.secrets("""failed token = {"access_token": "EXAMPLE_AT", "refresh_tok""")
        assertThat(cut).isEqualTo("failed token=<redacted>")
    }

    @Test fun `secrets is case-insensitive and does not leak the value`() {
        val out = Redaction.secrets("Refresh_Token=FAKE-PLACEHOLDER-XYZ")
        assertThat(out).doesNotContain("FAKE-PLACEHOLDER-XYZ")
        assertThat(out).contains("<redacted>")
    }

    @Test fun `secrets leaves ordinary text untouched`() {
        assertThat(Redaction.secrets("Synced 3 files in 2s")).isEqualTo("Synced 3 files in 2s")
    }

    @Test fun `secretsAndPaths strips filesystem and SAF paths`() {
        assertThat(Redaction.secretsAndPaths("failed at /storage/emulated/0/Secret/file.txt"))
            .isEqualTo("failed at <path>")
        assertThat(Redaction.secretsAndPaths("uri content://com.android.providers/tree/primary%3ADocs"))
            .isEqualTo("uri <path>")
        assertThat(Redaction.secretsAndPaths("/data/user/0/app.lusk.virga/files/x"))
            .isEqualTo("<path>")
    }

    @Test fun `secretsAndPaths applies both secret and path redaction`() {
        val out = Redaction.secretsAndPaths("token=abc syncing /sdcard/MyFolder")
        assertThat(out).doesNotContain("abc")
        assertThat(out).doesNotContain("MyFolder")
        assertThat(out).contains("token=<redacted>")
        assertThat(out).contains("<path>")
    }

    @Test fun `secrets covers every rclone credential key`() {
        listOf(
            "pass", "password2", "secret_access_key", "access_key_id", "sas_url", "connection_string",
        ).forEach { key ->
            val out = Redaction.secrets("config $key = EXAMPLE_VALUE_1 done")
            assertThat(out).doesNotContain("EXAMPLE_VALUE_1")
            assertThat(out).contains("$key=<redacted>")
        }
    }

    @Test fun `secrets handles quoted values that contain spaces`() {
        val out = Redaction.secrets("""connection_string="EXAMPLE_A=1; EXAMPLE_B=2" next""")
        assertThat(out).doesNotContain("EXAMPLE_A")
        assertThat(out).doesNotContain("EXAMPLE_B")
        assertThat(out).endsWith("next")
    }

    @Test fun `secrets redacts Authorization headers and bare bearer tokens`() {
        val basic = Redaction.secrets("Authorization: Basic EXAMPLE_CREDENTIAL")
        assertThat(basic).doesNotContain("EXAMPLE_CREDENTIAL")
        val bearer = Redaction.secrets("authorization=Bearer EXAMPLE_BEARER_VALUE")
        assertThat(bearer).doesNotContain("EXAMPLE_BEARER_VALUE")
        val bare = Redaction.secrets("request failed with Bearer EXAMPLE_BEARER_VALUE here")
        assertThat(bare).isEqualTo("request failed with Bearer <redacted> here")
    }

    @Test fun `secrets does not touch words that merely contain a key`() {
        assertThat(Redaction.secrets("bypass: enabled, compass: north"))
            .isEqualTo("bypass: enabled, compass: north")
    }

    @Test fun `secretsAndPaths strips paths that contain spaces`() {
        assertThat(Redaction.secretsAndPaths("failed at /storage/emulated/0/My Photos/Trip 1/a b.jpg"))
            .isEqualTo("failed at <path>")
        assertThat(Redaction.secretsAndPaths("open /sdcard/My Docs/x.txt: permission denied"))
            .isEqualTo("open <path>: permission denied")
        assertThat(Redaction.secretsAndPaths("""copy "/data/user/0/My App/f" failed"""))
            .isEqualTo("""copy "<path>" failed""")
    }

    @Test fun `secretsAndPaths keeps apostrophes and inner colons inside the path`() {
        assertThat(Redaction.secretsAndPaths("failed at /sdcard/O'Brien/private.txt"))
            .isEqualTo("failed at <path>")
        assertThat(Redaction.secretsAndPaths("failed at /data/user/0/app.lusk.virga/files/a:b"))
            .isEqualTo("failed at <path>")
    }

    @Test fun `secrets removes a quoted value that contains escaped quotes`() {
        val out = Redaction.secrets("""token="{\"access_token\":\"EXAMPLE_NESTED\"}" next""")
        assertThat(out).doesNotContain("EXAMPLE_NESTED")
        assertThat(out).endsWith("next")
    }

    @Test fun `secrets removes a basic credential inside a quoted authorization header`() {
        val out = Redaction.secrets("""{"Authorization":"Basic EXAMPLE_CREDENTIAL"}""")
        assertThat(out).doesNotContain("EXAMPLE_CREDENTIAL")
    }
}
