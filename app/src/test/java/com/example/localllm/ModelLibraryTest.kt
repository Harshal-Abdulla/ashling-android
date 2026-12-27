package com.example.localllm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelLibraryTest {

    // What phones sold as 4, 8 and so on really report.
    private fun phone(gb: Int) = (gb * 0.93 * 1024 * 1024 * 1024).toLong()

    @Test fun everyModelCanBeDownloadedOneWayOnly() = ModelLibrary.models.forEach {
        assertTrue(it.displayName, (it.directUrl == null) != (it.kagglePath == null))
        assertTrue(it.displayName, it.fileName.endsWith(".task") || it.fileName.endsWith(".bin"))
    }

    @Test fun fileNamesAreUnique() =
        assertEquals(ModelLibrary.models.size, ModelLibrary.models.map { it.fileName }.toSet().size)

    @Test fun recommendationFollowsTheMemory() {
        assertEquals("Qwen 2.5 1.5B", ModelLibrary.recommended(phone(8)).displayName)
        assertEquals("Qwen 2.5 1.5B", ModelLibrary.recommended(phone(4)).displayName)
        assertEquals("Qwen 2.5 0.5B", ModelLibrary.recommended(phone(3)).displayName)
        assertEquals("SmolLM 135M", ModelLibrary.recommended(phone(1)).displayName)
    }

    @Test fun phiNeedsAFlagship() {
        val phi = ModelLibrary.models.first { it.displayName.startsWith("Phi") }
        assertEquals(Fit.GOOD, ModelLibrary.fit(phi, phone(8)))
        assertEquals(Fit.TIGHT, ModelLibrary.fit(phi, phone(7)))
        assertEquals(Fit.TOO_BIG, ModelLibrary.fit(phi, phone(4)))
    }
}
