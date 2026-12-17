package app.selects.mobile.update

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UpdatesTest {
    private val sha = "a".repeat(64)

    private fun json(url: String = "https://github.com/bihanikeshav/selects/releases/download/android/selects.apk", sha256: String = sha, bytes: Long = 5) =
        """{"versionCode": 7, "versionName": "0.3.1", "url": "$url", "bytes": $bytes, "sha256": "$sha256", "notes": "Faster"}"""

    @Test
    fun readsAPublishedRelease() {
        assertEquals(Release(7, "0.3.1", "https://github.com/bihanikeshav/selects/releases/download/android/selects.apk", 5, sha, "Faster"), Updates.parse(json()))
    }

    @Test
    fun refusesAnythingButSelectsOwnReleases() {
        assertNull(Updates.parse(json(url = "https://example.com/selects.apk")))
        assertNull(Updates.parse(json(url = "http://github.com/bihanikeshav/selects/releases/download/android/selects.apk")))
        assertNull(Updates.parse(json(url = "https://github.com/someone/selects/releases/download/android/selects.apk")))
    }

    @Test
    fun refusesAReleaseThatCannotBeChecked() {
        assertNull(Updates.parse(json(sha256 = "")))
        assertNull(Updates.parse(json(bytes = 0)))
        assertNull(Updates.parse("<html>Not found</html>"))
    }
}
