package dev.welles.notes.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AppReleasesTest {
    @Test
    fun parsesServerAnswer() {
        assertEquals(
            AppRelease(42, "a1b2c3d", "https://notes.example/api/app/stickies/stickies.apk?v=abcdef01", 12345, "abcdef01"),
            AppReleases.parse("""{"versionCode": 42, "versionName": "a1b2c3d", "size": 12345, "sha256": "ABCDEF01"}""", "https://notes.example/", AppChannel("stickies", "stickies.apk")),
        )
    }

    @Test
    fun eachAppHasItsOwnChannel() {
        val release = AppReleases.parse("""{"versionCode": 3, "versionName": "a1b2c3d"}""", "https://notes.example", AppChannel("shopping", "shopping.apk"))
        assertEquals("https://notes.example/api/app/shopping/shopping.apk", release?.apkUrl)
    }

    @Test
    fun ignoresAnswersThatAreNoApp() {
        assertNull(AppReleases.parse("<html>Cloudflare Access</html>", "https://notes.example", AppChannel("stickies", "stickies.apk")))
        assertNull(AppReleases.parse("""{"versionCode": 0, "versionName": "x"}""", "https://notes.example", AppChannel("stickies", "stickies.apk")))
    }

    @Test
    fun digestIsOptional() {
        val release = AppReleases.parse("""{"versionCode": 7, "versionName": "a1b2c3d", "size": 1}""", "https://notes.example", AppChannel("stickies", "stickies.apk"))
        assertNull(release?.sha256)
        assertEquals(7, release?.versionCode)
    }

    @Test
    fun anUnusableDigestCountsAsNone() {
        val release = AppReleases.parse("""{"versionCode": 7, "versionName": "a1b2c3d", "size": 1, "sha256": ""}""", "https://notes.example", AppChannel("stickies", "stickies.apk"))
        assertNull(release?.sha256)
        assertEquals("https://notes.example/api/app/stickies/stickies.apk", release?.apkUrl)
    }
}
