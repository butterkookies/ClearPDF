package com.clearpdf.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseUpdateTest {

    @Test
    fun parseValidVersions() {
        assertEquals(AppVersion(1, 0, 0), AppVersion.parse("v1.0.0"))
        assertEquals(AppVersion(1, 2, 3), AppVersion.parse("1.2.3"))
        assertEquals(AppVersion(2, 1, 0), AppVersion.parse("V2.1"))
        assertEquals(AppVersion(3, 0, 0), AppVersion.parse("v3"))
        assertEquals(AppVersion(1, 0, 1), AppVersion.parse("v1.0.1-rc1"))
        assertEquals(AppVersion(1, 4, 2), AppVersion.parse(" 1.4.2+build.9 "))
    }

    @Test
    fun parseInvalidVersionsReturnsNull() {
        assertNull(AppVersion.parse(null))
        assertNull(AppVersion.parse(""))
        assertNull(AppVersion.parse("latest"))
        assertNull(AppVersion.parse("v1.2.x"))
        assertNull(AppVersion.parse("1.2.3.4"))
    }

    @Test
    fun versionComparisonOrdersCorrectly() {
        assertTrue(AppVersion(2, 0, 0) > AppVersion(1, 9, 9))
        assertTrue(AppVersion(1, 2, 0) > AppVersion(1, 1, 9))
        assertTrue(AppVersion(1, 1, 1) > AppVersion(1, 1, 0))
        assertEquals(0, AppVersion(1, 1, 0).compareTo(AppVersion(1, 1, 0)))
    }

    @Test
    fun parseLatestReleaseExtractsApkAsset() {
        val json = """
            {
              "tag_name": "v1.2.0",
              "draft": false,
              "prerelease": false,
              "html_url": "https://github.com/butterkookies/ClearPDF/releases/tag/v1.2.0",
              "body": "Bug fixes and faster rendering.",
              "assets": [
                {
                  "name": "checksums.txt",
                  "browser_download_url": "https://github.com/butterkookies/ClearPDF/releases/download/v1.2.0/checksums.txt"
                },
                {
                  "name": "ClearPDF-v1.2.0.apk",
                  "browser_download_url": "https://github.com/butterkookies/ClearPDF/releases/download/v1.2.0/ClearPDF-v1.2.0.apk"
                }
              ]
            }
        """.trimIndent()

        val release = GitHubReleaseParser.parseLatestRelease(json)
        assertNotNull(release)
        assertEquals("v1.2.0", release!!.tagName)
        assertEquals(AppVersion(1, 2, 0), release.version)
        assertEquals("Bug fixes and faster rendering.", release.releaseNotes)
        assertEquals(
            "https://github.com/butterkookies/ClearPDF/releases/download/v1.2.0/ClearPDF-v1.2.0.apk",
            release.apkDownloadUrl
        )
    }

    @Test
    fun parseLatestReleaseFallsBackToHtmlUrlWhenNoApkAsset() {
        val json = """
            {
              "tag_name": "v1.3.0",
              "html_url": "https://github.com/butterkookies/ClearPDF/releases/tag/v1.3.0",
              "assets": []
            }
        """.trimIndent()

        val release = GitHubReleaseParser.parseLatestRelease(json)
        assertNotNull(release)
        assertEquals(
            "https://github.com/butterkookies/ClearPDF/releases/tag/v1.3.0",
            release!!.apkDownloadUrl
        )
    }

    @Test
    fun parseLatestReleaseIgnoresDraftsAndPrereleases() {
        val draft = """{"tag_name":"v2.0.0","draft":true,"html_url":"https://github.com/butterkookies/ClearPDF/releases/tag/v2.0.0"}"""
        val pre = """{"tag_name":"v2.0.0","prerelease":true,"html_url":"https://github.com/butterkookies/ClearPDF/releases/tag/v2.0.0"}"""
        assertNull(GitHubReleaseParser.parseLatestRelease(draft))
        assertNull(GitHubReleaseParser.parseLatestRelease(pre))
    }

    @Test
    fun parseLatestReleaseRejectsUntrustedUrlsAndMalformedJson() {
        val badHost = """{"tag_name":"v2.0.0","html_url":"https://evil.example/ClearPDF.apk"}"""
        val httpOnly = """{"tag_name":"v2.0.0","html_url":"http://github.com/butterkookies/ClearPDF/releases/tag/v2.0.0"}"""
        assertNull(GitHubReleaseParser.parseLatestRelease(badHost))
        assertNull(GitHubReleaseParser.parseLatestRelease(httpOnly))
        assertNull(GitHubReleaseParser.parseLatestRelease("not json"))
    }

    @Test
    fun parseLatestReleaseIgnoresUntrustedApkAssetUrl() {
        val json = """
            {
              "tag_name": "v1.4.0",
              "html_url": "https://github.com/butterkookies/ClearPDF/releases/tag/v1.4.0",
              "assets": [
                {
                  "name": "ClearPDF.apk",
                  "browser_download_url": "https://evil.example/ClearPDF.apk"
                }
              ]
            }
        """.trimIndent()

        val release = GitHubReleaseParser.parseLatestRelease(json)
        assertNotNull(release)
        assertEquals(release!!.releasePageUrl, release.apkDownloadUrl)
    }

    @Test
    fun isUpdateAvailableRespectsVersionAndSkippedTag() {
        val v120 = ReleaseInfo(
            tagName = "v1.2.0",
            version = AppVersion(1, 2, 0),
            releaseNotes = "",
            apkDownloadUrl = "https://github.com/butterkookies/ClearPDF/releases/download/v1.2.0/ClearPDF-v1.2.0.apk",
            releasePageUrl = "https://github.com/butterkookies/ClearPDF/releases/tag/v1.2.0"
        )

        assertTrue(GitHubReleaseParser.isUpdateAvailable("1.1.0", v120, skippedTag = null))
        assertFalse(GitHubReleaseParser.isUpdateAvailable("1.2.0", v120, skippedTag = null))
        assertFalse(GitHubReleaseParser.isUpdateAvailable("1.3.0", v120, skippedTag = null))
        assertFalse(GitHubReleaseParser.isUpdateAvailable("1.1.0", v120, skippedTag = "v1.2.0"))
        assertTrue(GitHubReleaseParser.isUpdateAvailable("1.1.0", v120, skippedTag = "v1.1.5"))
    }

    @Test
    fun isTrustedGitHubUrlAllowsSubdomainsAndRejectsSpoofs() {
        assertTrue(GitHubReleaseParser.isTrustedGitHubUrl("https://github.com/butterkookies/ClearPDF"))
        assertTrue(GitHubReleaseParser.isTrustedGitHubUrl("https://github-releases.githubusercontent.com/file.apk"))
        assertTrue(GitHubReleaseParser.isTrustedGitHubUrl("https://release-assets.githubusercontent.com/file.apk"))
        assertFalse(GitHubReleaseParser.isTrustedGitHubUrl("https://evilgithubusercontent.com/file.apk"))
        assertFalse(GitHubReleaseParser.isTrustedGitHubUrl("https://github.com.evil.org/file.apk"))
        assertFalse(GitHubReleaseParser.isTrustedGitHubUrl("http://github.com/file.apk"))
    }

    @Test
    fun formatDownloadSizeFormatsCleanly() {
        assertEquals("512 B", GitHubReleaseParser.formatDownloadSize(512L))
        assertEquals("450 KB", GitHubReleaseParser.formatDownloadSize(450L * 1024L))
        assertEquals("1.3 MB", GitHubReleaseParser.formatDownloadSize((1.3 * 1024 * 1024).toLong()))
    }
}
