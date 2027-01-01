package app.reader404.library

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

internal class WindowedTreeTest {
    private data class Item(val name: String, val children: List<Item> = emptyList())
    private class Source(val items: List<Item>, val opened: MutableList<Source>) : TreeSource<Item> {
        var closes = 0
        init { opened.add(this) }
        override fun key(row: Item) = row.name
        private fun filtered(query: String) = items.filter { it.name.contains(query) }
        override suspend fun count(query: String) = filtered(query).size
        override suspend fun window(query: String, start: Int, limit: Int) =
            filtered(query).drop(start).take(limit)
        override suspend fun placement(row: Item, query: String): TreePlacement? {
            val index = items.indexOfFirst { it.name == row.name }
            if (index < 0) return null
            return TreePlacement(items.take(index).count { it.name.contains(query) },
                row.name.contains(query), index)
        }
        override fun childrenType(row: Item) = row.children.isNotEmpty()
        override fun children(row: Item) =
            if (childrenType(row)) Source(row.children, opened) else null
        override suspend fun close() { closes++ }
    }

    private val items = listOf(Item("Root", listOf(Item("Child", listOf(Item("Leaf"))))))
    private suspend fun ready(tree: WindowedTree<Item>, count: Int) {
        withTimeout(3000) {
            while (tree.rows.changes.value.let { it.loading || it.count != count || it.row(count - 1) == null }) delay(2)
        }
    }
    private fun row(tree: WindowedTree<Item>, index: Int) = requireNotNull(tree.rows.changes.value.row(index))

    @Test fun collapsingAndReopeningTheSamePathRejectsOldChildActions() = runBlocking {
        val opened = mutableListOf<Source>()
        val tree = WindowedTree(this) { Source(items, opened) }
        try {
            tree.select(""); ready(tree, 1)
            val root = row(tree, 0)
            assertTrue(tree.toggle(root)); ready(tree, 2)
            val oldChild = row(tree, 1)
            assertTrue(tree.toggle(oldChild)); ready(tree, 3)
            val oldLeaf = row(tree, 2)
            assertTrue(tree.toggle(root))
            assertNull(tree.source(oldChild))
            assertNull(tree.source(oldLeaf))
            assertFalse(tree.expandable(oldChild))
            assertFalse(tree.toggle(oldChild))
            ready(tree, 1)
            assertTrue(tree.toggle(root)); ready(tree, 2)
            val child = row(tree, 1)
            assertEquals(oldChild.key, child.key)
            assertFalse(tree.toggle(oldChild))
            assertTrue(tree.toggle(child)); ready(tree, 3)
            assertEquals("Leaf", row(tree, 2).value.name)
        } finally { tree.close(); tree.awaitClosed() }
        assertTrue(opened.all { it.closes == 1 })
    }

    @Test fun rebuildingRejectsRootAndChildCallbacksFromTheOldSources() = runBlocking {
        val opened = mutableListOf<Source>()
        val tree = WindowedTree(this) { Source(items, opened) }
        try {
            tree.select(""); ready(tree, 1)
            val oldRoot = row(tree, 0)
            tree.toggle(oldRoot); ready(tree, 2)
            val oldChild = row(tree, 1)
            tree.refresh(rebuild = true)
            assertNull(tree.source(oldRoot))
            assertFalse(tree.toggle(oldRoot))
            assertNull(tree.source(oldChild))
            assertFalse(tree.toggle(oldChild))
            ready(tree, 2)
            assertEquals(oldRoot.key, row(tree, 0).key)
            assertTrue(tree.toggle(row(tree, 1))); ready(tree, 3)
        } finally { tree.close(); tree.awaitClosed() }
        assertTrue(opened.all { it.closes == 1 })
    }

    @Test fun refreshingTheRowsKeepsActionsForAnUnchangedBranchValid() = runBlocking {
        val opened = mutableListOf<Source>()
        val tree = WindowedTree(this) { Source(items, opened) }
        try {
            tree.select(""); ready(tree, 1)
            val root = row(tree, 0)
            tree.refresh(); ready(tree, 1)
            assertNotNull(tree.source(root))
            assertTrue(tree.toggle(root)); ready(tree, 2)
            assertEquals("Child", row(tree, 1).value.name)
        } finally { tree.close(); tree.awaitClosed() }
        assertTrue(opened.all { it.closes == 1 })
    }

    @Test fun cancellationDuringRebuildClosesBothSetsOfBranchesOnce() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        val opened = mutableListOf<Source>()
        val tree = WindowedTree(scope) { Source(items, opened) }
        try {
            tree.select("")
            ready(tree, 1)
            assertTrue(tree.toggle(row(tree, 0)))
            ready(tree, 2)
            tree.refresh(rebuild = true)
        } finally {
            scope.cancel()
            tree.close()
            tree.close()
            withTimeout(3000) { tree.awaitClosed() }
        }
        assertEquals(4, opened.size)
        assertTrue(opened.all { it.closes == 1 })
    }

    @Test fun closingTheTreeRejectsOutstandingActionsWithoutOpeningMoreSources() = runBlocking {
        val opened = mutableListOf<Source>()
        val tree = WindowedTree(this) { Source(items, opened) }
        tree.select(""); ready(tree, 1)
        val root = row(tree, 0)
        tree.close()
        assertNull(tree.source(root))
        assertFalse(tree.toggle(root))
        assertFalse(tree.expandable(root))
        tree.awaitClosed()
        assertEquals(1, opened.size)
        assertEquals(1, opened.single().closes)
    }
}
