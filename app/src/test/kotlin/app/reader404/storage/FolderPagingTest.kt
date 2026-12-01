package app.reader404.storage

import app.reader404.library.LibraryRepository
import app.reader404.library.LibraryStore

import android.net.Uri
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class FolderPagingTest {
    private lateinit var repository: LibraryRepository

    @Before
    fun start() {
        val context = RuntimeEnvironment.getApplication()
        context.deleteDatabase(LibraryStore.DATABASE)
        repository = LibraryRepository(LibraryStore(context))
    }

    @After
    fun stop() {
        repository.close()
    }

    @Test
    fun folderWindowsAreBoundedNaturallySortedAndMatchDecodedUnicodeUris() = runBlocking {
        for (i in 299 downTo 0) repository.addFolder(
            "content://folders/tree/" + Uri.encode("Книги/$i"),
            "Folder $i",
        )
        assertEquals(300, repository.folderCount("КНИГИ"))
        val first = repository.folderWindow("", 0, 10000)
        assertEquals(128, first.size)
        assertEquals((0..127).map { "Folder $it" }, first.map { it.name })
        val next = repository.folderWindow("", 128, 128)
        assertEquals("Folder 128", next.first().name)
        assertEquals("Folder 255", next.last().name)
        val last = repository.folderWindow("", 256, 128)
        assertEquals(44, last.size)
        assertEquals(0, repository.folderCount("%_"))
        val selected = first[2]
        repository.addFolder(selected.uri, "100%_Готово")
        assertEquals(300, repository.folderCount(""))
        assertEquals(selected.uri, repository.folderWindow("%_", 0, 64).single().uri)
        assertEquals("100%_Готово", repository.folderName(selected.uri))
        repository.removeFolder(selected.uri)
        assertEquals(299, repository.folderCount(""))
        assertNull(repository.folderName(selected.uri))
    }
}
