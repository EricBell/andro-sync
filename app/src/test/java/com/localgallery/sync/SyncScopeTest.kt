package com.localgallery.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncScopeTest {
    @Test
    fun `a selected folder covers itself and its subfolders`() {
        val scope = SyncScope.of(listOf("DCIM/"))
        assertTrue(scope.contains("DCIM/"))
        assertTrue(scope.contains("DCIM/Camera/"))
        assertTrue(scope.contains("DCIM/Camera/2024/"))
    }

    @Test
    fun `a folder whose name merely starts the same is not covered`() {
        val scope = SyncScope.of(listOf("DCIM"))
        assertFalse(scope.contains("DCIM2/"))
        assertFalse(scope.contains("Pictures/DCIM/"))
    }

    @Test
    fun `nothing selected covers nothing`() {
        val scope = SyncScope.of(emptyList())
        assertTrue(scope.isEmpty)
        assertFalse(scope.contains("DCIM/Camera/"))
    }

    @Test
    fun `paths are normalised`() {
        assertEquals("DCIM/Camera/", SyncScope.normalize("/DCIM/Camera"))
        assertTrue(SyncScope.of(listOf("DCIM/Camera")).contains("DCIM/Camera/"))
    }

    @Test
    fun `blank entries never select everything`() {
        assertFalse(SyncScope.of(listOf("", "  ", "/")).contains("DCIM/Camera/"))
    }

    @Test
    fun `roots are the selected folders, or the whole share when everything is in scope`() {
        assertEquals(listOf("DCIM/Camera/", "Pictures/"), SyncScope.of(listOf("Pictures", "DCIM/Camera")).roots())
        assertEquals(listOf(""), SyncScope.all().roots())
        assertEquals(emptyList<String>(), SyncScope.of(emptyList()).roots())
    }
}
