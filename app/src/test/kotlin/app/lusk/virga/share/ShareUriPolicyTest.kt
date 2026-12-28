package app.lusk.virga.share

import android.net.Uri
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShareUriPolicyTest {

    private val pkg = "app.lusk.virga"
    private val own = setOf("app.lusk.virga.fileprovider", "app.lusk.virga.androidx-startup")

    private fun ok(raw: String) = isShareableUri(Uri.parse(raw), own, pkg)

    @Test
    fun `should refuse file addresses`() {
        assertThat(ok("file:///data/data/app.lusk.virga/files/rclone.conf")).isFalse()
    }

    @Test
    fun `should refuse other schemes`() {
        assertThat(ok("android.resource://app.lusk.virga/raw/x")).isFalse()
        assertThat(ok("https://example.com/a.jpg")).isFalse()
    }

    @Test
    fun `should refuse an own provider`() {
        assertThat(ok("content://app.lusk.virga.fileprovider/cache/export.json")).isFalse()
    }

    @Test
    fun `should refuse an own provider with a user prefix`() {
        assertThat(ok("content://0@app.lusk.virga.fileprovider/cache/export.json")).isFalse()
        assertThat(ok("content://10@app.lusk.virga.fileprovider/cache/export.json")).isFalse()
    }

    @Test
    fun `should refuse an own provider in mixed case`() {
        assertThat(ok("content://App.Lusk.Virga.FileProvider/cache/export.json")).isFalse()
        assertThat(ok("CONTENT://app.lusk.virga.fileprovider/cache/export.json")).isFalse()
    }

    @Test
    fun `should refuse an own provider with a percent-encoded authority`() {
        assertThat(ok("content://app.lusk.virga%2Efileprovider/cache/x")).isFalse()
    }

    @Test
    fun `should refuse an unlisted authority under the app package`() {
        assertThat(ok("content://app.lusk.virga.debug.other/x")).isFalse()
    }

    @Test
    fun `should refuse a content address with no authority`() {
        assertThat(ok("content:///path")).isFalse()
    }

    @Test
    fun `should accept a normal provider`() {
        assertThat(ok("content://media/external/images/media/42")).isTrue()
        assertThat(ok("content://com.android.providers.media.documents/document/image%3A1")).isTrue()
        assertThat(ok("content://0@media/external/file/1")).isTrue()
    }

    @Test
    fun `should accept an app whose name only starts like ours`() {
        assertThat(ok("content://app.lusk.virgax.files/a")).isTrue()
    }

    @Test
    fun `should screen a mixed batch and count the refused ones`() {
        val good1 = Uri.parse("content://media/external/file/1")
        val good2 = Uri.parse("content://com.example.docs/doc/2")
        val screened = screenUris(
            listOf(
                good1,
                Uri.parse("file:///data/user/0/app.lusk.virga/files/key"),
                Uri.parse("content://0@app.lusk.virga.fileprovider/cache/a"),
                good2,
            ),
            own,
            pkg,
        )
        assertThat(screened.accepted).containsExactly(good1, good2).inOrder()
        assertThat(screened.rejectedCount).isEqualTo(2)
    }

    @Test
    fun `should read the real authorities declared by the app`() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        // Robolectric merges the app manifest; the file provider must be recognised.
        assertThat(isShareableUri(context, Uri.parse("content://${context.packageName}.fileprovider/x"))).isFalse()
        assertThat(isShareableUri(context, Uri.parse("content://media/external/file/1"))).isTrue()
    }

    @Test
    fun `should refuse to open an own provider address even when it was not screened`() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val dest = java.io.File.createTempFile("share", ".tmp")
        try {
            val uri = Uri.parse("content://0@${context.packageName}.fileprovider/cache/x")
            val failure = runCatching { copyFromSafUri(context, uri, dest) }.exceptionOrNull()
            assertThat(failure).isInstanceOf(SecurityException::class.java)
            assertThat(safDisplayName(context, uri)).isEqualTo("upload")
            assertThat(stageUri(context, uri, dest.parentFile!!)).isNull()
        } finally {
            dest.delete()
        }
    }
}
