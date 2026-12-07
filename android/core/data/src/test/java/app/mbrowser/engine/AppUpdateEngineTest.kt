package app.mbrowser.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private const val RELEASE_BASE = "https://github.com/Blank12980/MBrowser/releases"

private val SAMPLE_RELEASES_JSON = """
    [
      {
        "tag_name": "translation-models-v1",
        "name": "MarianMT ONNX INT8",
        "draft": false,
        "prerelease": false,
        "published_at": "2026-12-01T02:58:08Z",
        "html_url": "$RELEASE_BASE/tag/translation-models-v1",
        "body": "Models",
        "assets": [
          {
            "name": "marian-en-ru.zip",
            "size": 1000,
            "browser_download_url": "$RELEASE_BASE/download/translation-models-v1/marian-en-ru.zip"
          }
        ]
      },
      {
        "tag_name": "v1.2.0-beta.1",
        "name": "MBrowser v1.2.0 Beta",
        "draft": false,
        "prerelease": true,
        "published_at": "2026-12-07T01:00:00Z",
        "html_url": "$RELEASE_BASE/tag/v1.2.0-beta.1",
        "body": "Beta build",
        "assets": [
          {
            "name": "MBrowser-v1.2.0-beta.1-arm64-v8a.apk",
            "size": 2000,
            "browser_download_url": "$RELEASE_BASE/download/v1.2.0-beta.1/MBrowser-v1.2.0-beta.1-arm64-v8a.apk"
          }
        ]
      },
      {
        "tag_name": "v1.0.99",
        "name": "Draft",
        "draft": true,
        "prerelease": false,
        "published_at": "2026-12-05T10:00:00Z",
        "html_url": "$RELEASE_BASE/tag/v1.0.99",
        "body": "Draft",
        "assets": [
          {
            "name": "MBrowser-v1.0.99-arm64-v8a.apk",
            "size": 2000,
            "browser_download_url": "$RELEASE_BASE/download/v1.0.99/MBrowser-v1.0.99-arm64-v8a.apk"
          }
        ]
      },
      {
        "tag_name": "v1.1.0",
        "name": "MBrowser v1.1.0",
        "draft": false,
        "prerelease": false,
        "published_at": "2026-12-06T07:00:00Z",
        "html_url": "$RELEASE_BASE/tag/v1.1.0",
        "body": "\uFEFF# MBrowser v1.1.0\nUpdate center",
        "assets": [
          {
            "name": "MBrowser-v1.1.0-x86_64.apk",
            "size": 3100,
            "browser_download_url": "$RELEASE_BASE/download/v1.1.0/MBrowser-v1.1.0-x86_64.apk"
          },
          {
            "name": "MBrowser-v1.1.0-arm64-v8a.apk",
            "size": 3000,
            "browser_download_url": "$RELEASE_BASE/download/v1.1.0/MBrowser-v1.1.0-arm64-v8a.apk"
          },
          {
            "name": "SHA256SUMS.txt",
            "size": 96,
            "browser_download_url": "$RELEASE_BASE/download/v1.1.0/SHA256SUMS.txt"
          }
        ]
      }
    ]
""".trimIndent()

class AppUpdateEngineTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun semVerParsesTagsAndComparesPrereleasesCorrectly() {
        val v110 = AppUpdateEngine.parseSemVer("v1.1.0")
        val v101 = AppUpdateEngine.parseSemVer("1.0.1")
        val rc1 = AppUpdateEngine.parseSemVer("v1.1.0-rc.1")
        val rc2 = AppUpdateEngine.parseSemVer("v1.1.0-rc.2")

        assertNotNull(v110)
        assertNotNull(v101)
        assertNotNull(rc1)
        assertNotNull(rc2)
        assertTrue(v110!! > v101!!)
        assertTrue(v110 > rc1!!)
        assertTrue(rc2!! > rc1)
        assertTrue(AppUpdateEngine.isNewerVersion("v1.1.0", "1.0.1"))
        assertFalse(AppUpdateEngine.isNewerVersion("v1.0.1", "1.0.1"))
        assertNull(AppUpdateEngine.parseSemVer("translation-models-v1"))
        assertFalse(AppUpdateEngine.isNewerVersion("translation-models-v1", "1.0.1"))
    }

    @Test
    fun gitHubReleasesParserFiltersModelsDraftsAndSelectsMatchingAbi() {
        val stableOnly = AppUpdateEngine.parseGitHubReleases(
            jsonText = SAMPLE_RELEASES_JSON,
            supportedAbis = listOf("arm64-v8a", "armeabi-v7a"),
            includePrereleases = false,
        )
        assertEquals(1, stableOnly.size)
        val release = stableOnly.single()
        assertEquals("v1.1.0", release.tagName)
        assertEquals("MBrowser-v1.1.0-arm64-v8a.apk", release.apkAsset.name)
        assertEquals("arm64-v8a", release.apkAsset.abi)
        assertTrue(release.sha256AssetUrl?.endsWith("SHA256SUMS.txt") == true)
        assertTrue(release.notes.startsWith("# MBrowser v1.1.0"))

        val withPre = AppUpdateEngine.parseGitHubReleases(
            jsonText = SAMPLE_RELEASES_JSON,
            supportedAbis = listOf("arm64-v8a"),
            includePrereleases = true,
        )
        assertEquals(listOf("v1.2.0-beta.1", "v1.1.0"), withPre.map { it.tagName })
    }

    @Test
    fun sha256ParsingAndFileVerificationWork() {
        val sampleSums = """
            ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789  MBrowser-v1.1.0-arm64-v8a.apk
            0000000000000000000000000000000000000000000000000000000000000000 *dir/other.apk
        """.trimIndent()
        assertEquals(
            "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789",
            AppUpdateEngine.parseExpectedSha256(sampleSums, "MBrowser-v1.1.0-arm64-v8a.apk"),
        )
        assertEquals(
            "0000000000000000000000000000000000000000000000000000000000000000",
            AppUpdateEngine.parseExpectedSha256(sampleSums, "other.apk"),
        )
        assertNull(AppUpdateEngine.parseExpectedSha256(sampleSums, "missing.apk"))

        val file = tempFolder.newFile("sample.bin")
        file.writeBytes("hello".toByteArray())
        assertEquals(
            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
            AppUpdateEngine.computeFileSha256(file),
        )
    }
}
