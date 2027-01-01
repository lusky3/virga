package app.lusk.virga.core.rclone

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class BisyncBaselineTest {
    @TempDir lateinit var tmp: File

    private val base get() = File(tmp, "bisync")
    private val legacy get() = File(tmp, ".cache/rclone/bisync")
    private fun baseline() = BisyncBaseline(base, legacy)

    private fun writeListings(dir: File, session: String) {
        dir.mkdirs()
        File(dir, session + BisyncBaseline.SUFFIX_1).writeText("x")
        File(dir, session + BisyncBaseline.SUFFIX_2).writeText("x")
    }

    @Test fun `a pair with no listings has no baseline`() {
        assertThat(baseline().exists("/sdcard/DCIM", "gdrive:Backup")).isFalse()
    }

    @Test fun `listings in the pair directory are a baseline`() {
        val b = baseline()
        writeListings(b.workDir("/sdcard/DCIM", "gdrive:Backup"), "any")
        assertThat(b.exists("/sdcard/DCIM", "gdrive:Backup")).isTrue()
    }

    @Test fun `one listing alone is not a baseline`() {
        val b = baseline()
        val dir = b.workDir("/a", "r:b").apply { mkdirs() }
        File(dir, "s" + BisyncBaseline.SUFFIX_1).writeText("x")
        assertThat(b.exists("/a", "r:b")).isFalse()
    }

    @Test fun `listings left by a failed run are not a baseline`() {
        val b = baseline()
        val dir = b.workDir("/a", "r:b").apply { mkdirs() }
        File(dir, "s.path1.lst-err").writeText("x")
        File(dir, "s.path2.lst-new").writeText("x")
        assertThat(b.exists("/a", "r:b")).isFalse()
    }

    @Test fun `a different folder or account does not reuse another pair's listings`() {
        val b = baseline()
        writeListings(b.workDir("/a", "r:b"), "s")
        assertThat(b.exists("/a", "r:c")).isFalse()
        assertThat(b.exists("/other", "r:b")).isFalse()
        assertThat(b.exists("/a", "other:b")).isFalse()
    }

    @Test fun `listings written by an earlier version are kept and moved`() {
        // File names as rclone 1.76.1 wrote them for these paths.
        writeListings(legacy, "storage_emulated_0_DCIM_My_Pics..gd_Backup_dir_a_b")
        val b = baseline()
        assertThat(b.exists("/storage/emulated/0/DCIM/My Pics", "gd:Backup dir/a:b")).isTrue()
        assertThat(legacy.list()).isEmpty()
        assertThat(b.exists("/storage/emulated/0/DCIM/My Pics", "gd:Backup dir/a:b")).isTrue()
    }

    @Test fun `an earlier version's listings for other paths are ignored`() {
        writeListings(legacy, "storage_emulated_0_DCIM..gd_Backup")
        assertThat(baseline().exists("/storage/emulated/0/Pictures", "gd:Backup")).isFalse()
        assertThat(legacy.list()).hasLength(2)
    }

    @Test fun `session names match rclone`() {
        // Observed from rclone 1.76.1 sync/bisync listing file names.
        assertThat(BisyncBaseline.sessionName("/tmp/bt/phone", "gd:Backup dir/é x/a:b?*"))
            .isEqualTo("tmp_bt_phone..gd_Backup_dir_é_x_a_b__")
        assertThat(BisyncBaseline.sessionName("/tmp/bt/phone", "gd:/tmp/bt/rem/My-Docs.v2"))
            .isEqualTo("tmp_bt_phone..gd__tmp_bt_rem_My-Docs.v2")
    }

    @Test fun `trailing slashes do not change the adopted session`() {
        writeListings(legacy, "tmp_ph..gd_Backup")
        assertThat(baseline().exists("/tmp/ph/", "gd:Backup//")).isTrue()
    }

    @Test fun `workDir adopts earlier listings so a preview sees them`() {
        writeListings(legacy, "tmp_ph..gd_Backup")
        val b = baseline()
        val dir = b.workDir("/tmp/ph", "gd:Backup")
        assertThat(File(dir, "tmp_ph..gd_Backup" + BisyncBaseline.SUFFIX_1).isFile).isTrue()
    }

    @Test fun `forgetting a remote drops its listings so a new account starts clean`() {
        val b = baseline()
        b.remember("/a", "old:x")
        writeListings(b.workDir("/a", "old:x"), "s")
        b.remember("/b", "keep:y")
        writeListings(b.workDir("/b", "keep:y"), "s")
        writeListings(legacy, "a..old_x")

        b.forgetRemote("old")

        assertThat(b.exists("/a", "old:x")).isFalse()
        assertThat(b.exists("/b", "keep:y")).isTrue()
        assertThat(legacy.list()).isEmpty()
    }
}
