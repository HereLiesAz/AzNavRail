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

    @Test fun workflowCodeWins() {
        assertTrue(ReleaseVersion.newer("v1.0", "versionCode 52", "1.0.9", 51))
        assertFalse(ReleaseVersion.newer("v9.0", "versionCode 50", "1.0", 51))
        assertTrue(ReleaseVersion.newer("v1.0.0", "Automated release build — 1.0.0.42", "1.0.0.41", 41))
        assertFalse(ReleaseVersion.newer("unknown", "", "1.0", 51))
    }
}
