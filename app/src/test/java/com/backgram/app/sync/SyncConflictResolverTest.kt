package com.backgram.app.sync

import org.junit.Assert.assertEquals
import org.junit.Test

class SyncConflictResolverTest {
    @Test fun alternateNamePreservesFolderAndExtension() {
        assertEquals("Photos/holiday (device copy).jpg",
            SyncConflictResolver.alternateRelativePath("Photos/holiday.jpg", "device copy"))
    }

    @Test fun extensionlessNamesAreSupported() {
        assertEquals("Notes (cloud copy)",
            SyncConflictResolver.alternateRelativePath("Notes", "cloud copy"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun traversalIsRejected() {
        SyncConflictResolver.alternateRelativePath("../secret.txt", "cloud copy")
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidLabelIsRejected() {
        SyncConflictResolver.alternateRelativePath("a.txt", "../cloud")
    }
}
