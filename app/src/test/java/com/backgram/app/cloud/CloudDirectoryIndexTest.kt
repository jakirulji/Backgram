package com.backgram.app.cloud

import com.backgram.app.manifest.CloudFile
import com.backgram.app.manifest.CloudFolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CloudDirectoryIndexTest {
    private val folders = listOf(
        CloudFolder("a", null, "Photos", 1, 1),
        CloudFolder("b", "a", "2026", 1, 1),
        CloudFolder("c", null, "Documents", 1, 1)
    )
    private val files = listOf(
        CloudFile("f1", "b", "trip.jpg", "image/jpeg", 10, "a".repeat(64), 1, emptyList()),
        CloudFile("f2", null, "readme.txt", "text/plain", 20, "b".repeat(64), 1, emptyList())
    )

    @Test fun listsOnlyDirectChildren() {
        val root = CloudDirectoryIndex.contents(null, folders, files)
        assertEquals(listOf("Documents", "Photos"), root.folders.map { it.name })
        assertEquals(listOf("readme.txt"), root.files.map { it.name })
    }

    @Test fun nestedContentsAndSearchAreScoped() {
        val nested = CloudDirectoryIndex.contents("b", folders, files, "TRIP")
        assertEquals(listOf("trip.jpg"), nested.files.map { it.name })
        assertEquals(emptyList<String>(), nested.folders.map { it.name })
    }

    @Test fun breadcrumbIsRootToLeaf() {
        assertEquals(listOf("Photos", "2026"), CloudDirectoryIndex.breadcrumb("b", folders).map { it.name })
    }

    @Test fun rejectsCyclicHierarchy() {
        val cyclic = listOf(
            CloudFolder("x", "y", "X", 1, 1),
            CloudFolder("y", "x", "Y", 1, 1)
        )
        assertThrows(IllegalArgumentException::class.java) {
            CloudDirectoryIndex.breadcrumb("x", cyclic)
        }
    }

    @Test fun validatesFolderNames() {
        assertEquals("New folder", CloudDirectoryIndex.requireValidFolderName(" New folder "))
        assertThrows(IllegalArgumentException::class.java) { CloudDirectoryIndex.requireValidFolderName("../escape") }
    }
}
