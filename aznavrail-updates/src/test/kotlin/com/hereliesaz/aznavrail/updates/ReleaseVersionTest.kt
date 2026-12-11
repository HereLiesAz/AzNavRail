package com.hereliesaz.aznavrail.updates

import org.junit.Assert.*
import org.junit.Test

class ReleaseVersionTest {
    @Test fun numericOrdering() {
        assertEquals(1, ReleaseVersion.compare("v1.10.0", "1.9.9"))
        assertEquals(-1, ReleaseVersion.compare("1.2", "1.2.1"))
        assertEquals(0, ReleaseVersion.compare("1.2", "1.2.0"))
        assertNull(ReleaseVersion.compare("2.0-beta", "1.0"))
    }
    @Test fun groupedReleaseIncludesTheNewestExactBuild() {
        val notes = """
            # App 1.108.13

            Latest published build in this run: **1.108.13.1** from commit abc.
            ## Immutable build tags
            - 1.108.13.10
            - 1.108.13.1
            - 9.99.99.99
        """.trimIndent()
        assertEquals("1.108.13.10", ReleaseVersion.candidate("1.108.13", notes)?.name)
        assertTrue(ReleaseVersion.newer("1.108.13", notes, "1.108.13.9", 800))
        assertFalse(ReleaseVersion.newer("1.108.13", notes, "1.108.13.10", 800))
    }

    @Test fun rollingReleaseUsesPublishedVersionCode() {
        val body = "Automated release build — 1.48.52.1 (versionCode 1001776, abc)"
        assertEquals(ReleaseVersion.Candidate("1.48.52.1", 1001776),
            ReleaseVersion.candidate("latest-release-v1.48", body))
        assertTrue(ReleaseVersion.newer("latest-release-v1.48", body, "1.48.51.1", 1001775))
        assertFalse(ReleaseVersion.newer("latest-release-v1.48", body, "1.48.51.1", 1001776))
        assertNull(ReleaseVersion.candidate("latest-debug-v1.48", body))
    }

    @Test fun publishedDebugAndPrereleaseAssetsRequireExplicitOptIn() {
        val apks = listOf("MagNom-1.3.0.144-debug.apk", "MagNom-1.3.0.152-debug.apk", "unrelated-9.9.9.999.apk", "MagNom-1.3.0.999.msi")
        assertNull(ReleaseVersion.candidate("latest-debug-v1.3", "", apks))
        val candidate = ReleaseVersion.candidate("latest-debug-v1.3", "", apks, includePrereleases = true)
        assertEquals(ReleaseVersion.Candidate("1.3.0.152", null), candidate)
        assertTrue(ReleaseVersion.newer(requireNotNull(candidate), "1.3.0.151", 200))
        assertFalse(ReleaseVersion.newer(candidate, "1.3.0.152", 200))
        assertEquals("0.4.0.264", ReleaseVersion.candidate("v0.4", "", listOf(
            "ExtrusionExtraction-v0.4.0.263-android-arm64-x86_64.apk",
            "ExtrusionExtraction-v0.4.0.264-android-arm64-x86_64.apk",
            "ExtrusionExtraction-v0.4.0.999-linux.deb",
        ), includePrereleases = true)?.name)
    }

    @Test fun onlyMatchingChannelAssetsAreExposed() {
        assertTrue(ReleaseVersion.matchesChannel("latest-debug-v0.8", "App-0.8.1.42-debug.apk", true))
        assertFalse(ReleaseVersion.matchesChannel("latest-debug-v0.8", "App-0.8.1.42-debug.apk", false))
        assertFalse(ReleaseVersion.matchesChannel("1.0.0", "App-1.0.0.1-release.apk", true))
        assertTrue(ReleaseVersion.matchesChannel("latest-v0.7", "App-0.7.1.42-release.apk", false))
        assertFalse(ReleaseVersion.matchesChannel("1.0.0", "App-1.0.0.1.msi", false))
        assertEquals("0.7.1.42", ReleaseVersion.candidate("latest-v0.7", "", listOf("App-0.7.1.42-release.apk"))?.name)
    }

    @Test fun assetMustBelongToAdvertisedBuild() {
        val older = AzUpdateAsset("App-1.2.3.9-release.apk", "https://github.com/a/b/releases/download/1.2.3/old.apk", "sha256:old", 100, null)
        val exact = AzUpdateAsset("App-1.2.3.10-release.apk", "https://github.com/a/b/releases/download/1.2.3/new.apk", "sha256:new", 120, null)
        assertEquals(exact, ReleaseVersion.exactAsset(ReleaseVersion.Candidate("1.2.3.10", null), listOf(older, exact)))
        assertNull(ReleaseVersion.exactAsset(ReleaseVersion.Candidate("1.2.3.11", null), listOf(older, exact)))
        assertNull(ReleaseVersion.exactAsset(ReleaseVersion.Candidate("1.2.3.10", null), listOf(exact, exact.copy(name = "Other-1.2.3.10-release.apk"))))
    }

    @Test fun workflowCodeWins() {
        assertTrue(ReleaseVersion.newer("v1.0", "versionCode 52", "1.0.9", 51))
        assertFalse(ReleaseVersion.newer("v9.0", "versionCode 50", "1.0", 51))
        assertTrue(ReleaseVersion.newer("v1.0.0", "Automated release build — 1.0.0.42", "1.0.0.41", 41))
        assertFalse(ReleaseVersion.newer("unknown", "", "1.0", 51))
    }
}
