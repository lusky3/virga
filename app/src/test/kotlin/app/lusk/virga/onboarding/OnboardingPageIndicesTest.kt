package app.lusk.virga.onboarding

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class OnboardingPageIndicesTest {

    @Test fun `with all-files access and notifications every permission page is present`() {
        val i = computePageIndices(storagePresent = true, notifPresent = true)
        assertThat(i).isEqualTo(PageIndices(storage = 1, battery = 2, notif = 3))
    }

    @Test fun `without all-files access (Play) there is no storage page`() {
        val i = computePageIndices(storagePresent = false, notifPresent = true)
        assertThat(i).isEqualTo(PageIndices(storage = -1, battery = 1, notif = 2))
        assertThat(i.isPermissionPage(0)).isFalse()
        assertThat(i.isPermissionPage(1)).isTrue()
        assertThat(i.isPermissionPage(-1)).isFalse()
    }

    @Test fun `without notifications the notification page is absent`() {
        val i = computePageIndices(storagePresent = true, notifPresent = false)
        assertThat(i).isEqualTo(PageIndices(storage = 1, battery = 2, notif = -1))
    }

    @Test fun `Play without notifications has only the battery page`() {
        val i = computePageIndices(storagePresent = false, notifPresent = false)
        assertThat(i).isEqualTo(PageIndices(storage = -1, battery = 1, notif = -1))
    }

    @Test fun `an absent storage page never makes another page look unsatisfied`() {
        val i = computePageIndices(storagePresent = false, notifPresent = true)
        // storageGranted=false must not matter when there is no storage page.
        assertThat(pageIsSatisfied(0, i, false, true, true)).isTrue()
        assertThat(pageIsSatisfied(1, i, false, true, true)).isTrue()
        assertThat(pageIsSatisfied(1, i, false, false, true)).isFalse()
        assertThat(pageIsSatisfied(2, i, true, true, false)).isFalse()
    }

    @Test fun `with all-files access the storage page needs the grant`() {
        val i = computePageIndices(storagePresent = true, notifPresent = true)
        assertThat(pageIsSatisfied(1, i, false, true, true)).isFalse()
        assertThat(pageIsSatisfied(1, i, true, false, false)).isTrue()
    }
}
