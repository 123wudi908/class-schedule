package com.local.coursetable.preview

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UpdatePolicyTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun startupAndForegroundIntervals() {
        assertTrue(checkDue(null, 100L))
        assertFalse(checkDue(100L, 100L + 21_599_999L))
        assertTrue(checkDue(100L, 100L + 21_600_000L))
        assertTrue(checkDue(500L, 100L))
    }

    @Test fun laterOnlyAppliesToTheSelectedBuild() {
        val apk = ApkRelease("2.6.4", 1024212, "", 123, "")
        val then = 1_800_000_000_000L
        assertTrue(apk.snoozed(apk.identity, then, then + 86_399_999L))
        assertFalse(apk.snoozed(apk.identity, then, then + 86_400_000L))
        assertFalse(apk.copy(code = 1024213).snoozed(apk.identity, then, then + 100L))
        assertFalse(apk.snoozed(apk.identity, then, then - 1L))
    }

    @Test fun onlyExpiredUpdaterFilesAreRemoved() {
        val now = 1_800_000_000_000L
        val old = tmp.newFile("update-1.apk")
        val new = tmp.newFile("update-2.apk")
        val other = tmp.newFile("user.apk")
        assertTrue(old.setLastModified(now - 86_400_000))
        assertTrue(new.setLastModified(now - 60_000))
        assertTrue(other.setLastModified(now - 86_400_000))
        cleanOldUpdates(tmp.root, now)
        assertFalse(old.exists())
        assertTrue(new.exists())
        assertTrue(other.exists())
    }
}
