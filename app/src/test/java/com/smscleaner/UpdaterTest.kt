package com.smscleaner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdaterTest {
    private val repo = "https://github.com/notashock/sms-cleaner/releases"

    @Test fun readsTheVersionFromTheLatestReleaseRedirect() {
        assertEquals(12, releaseCode("$repo/tag/v1.0.12"))
        assertNull(releaseCode(repo)) // no release published yet
        assertNull(releaseCode("$repo/tag/pr-3"))
        assertNull(releaseCode("$repo/tag/v1.0.12-beta"))
        assertNull(releaseCode(null))
    }
}
