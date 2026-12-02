package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class UndoRedoManagerTest {
    @Test fun pushUndoRedoAndBoundedHistoryWork() {
        val manager = UndoRedoManager(initialState = 0, maxHistorySize = 3)
        manager.pushState(1); manager.pushState(2)
        assertEquals(1, manager.undo()); assertEquals(0, manager.undo()); assertNull(manager.undo())
        assertEquals(1, manager.redo()); manager.pushState(3); assertFalse(manager.canRedo)
        for (i in 1..10) manager.pushState(i)
        var undoCount = 0; while (manager.undo() != null) undoCount++
        assertEquals(3, undoCount)
    }
}
