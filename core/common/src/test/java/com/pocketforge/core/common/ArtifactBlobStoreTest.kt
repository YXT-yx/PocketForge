package com.pocketforge.core.common

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class ArtifactBlobStoreTest {

    @Test
    fun foldsSingleGiantLineWithoutContextBlowup() {
        val dir = Files.createTempDirectory("pf_art_test").toFile()
        try {
            val store = ArtifactBlobStore(dir, foldThresholdChars = 500)
            val giantSingleLine = "START_" + "a".repeat(20_000) + "_FINAL_ERROR_42"
            val folded = store.foldIfLarge("web_extract", giantSingleLine)
            assertTrue(folded.wasFolded)
            assertTrue(folded.contextRepresentation.length < 2_500)
            assertTrue(folded.contextRepresentation.contains("START_"))
            assertTrue(folded.contextRepresentation.contains("_FINAL_ERROR_42"))
            assertTrue(folded.contextRepresentation.contains("artifact_grep"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun keepsSmallOutputsUnfolded() {
        val dir = Files.createTempDirectory("pf_art_small").toFile()
        try {
            val store = ArtifactBlobStore(dir, foldThresholdChars = 500)
            val small = store.foldIfLarge("shell", "OK: exit 0")
            assertFalse(small.wasFolded)
            assertTrue(small.contextRepresentation == "OK: exit 0")
        } finally {
            dir.deleteRecursively()
        }
    }
}
