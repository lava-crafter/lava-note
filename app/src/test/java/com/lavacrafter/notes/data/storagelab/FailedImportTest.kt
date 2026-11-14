package com.lavacrafter.notes.data.storagelab

import android.content.Context
import android.net.Uri
import com.lavacrafter.notes.data.ImageImportAssetPolicy
import java.io.ByteArrayInputStream
import java.util.UUID
import java.util.function.Supplier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** I2: an import that fails or is cancelled writes nothing to the page store. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FailedImportTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var lab: StorageLab
    private lateinit var state: ModelState

    @Before
    fun setUp() {
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        lab.initializeNote()
        lab.activatePageStore()
        val repository = lab.newRepository()
        state = ModelState(lab.observe().pages, emptyMap())
        runBlocking {
            listOf(AddPage(null), AddStrokes(0, listOf(1, 2)), AddStrokes(1, listOf(3)))
                .forEach { op -> state = op.expected(state, op.run(repository, lab, state)) }
        }
    }

    @After
    fun tearDown() {
        lab.close()
    }

    /** Writes into the page store: its manifest, shards or transactions. */
    private fun pageStoreWrites(stats: WriteStats): List<String> {
        val prefixes = listOf(
            lab.fileStore.branchPageManifestFile(lab.noteId, lab.branchId),
            lab.fileStore.branchPageShardsDir(lab.noteId, lab.branchId),
            lab.fileStore.branchGlobalShardDir(lab.noteId, lab.branchId),
            lab.fileStore.branchPageTransactionsDir(lab.noteId, lab.branchId),
        ).map { "/" + it.relativeTo(lab.noteDir).path }
        return stats.files.filter { file -> prefixes.any(file::startsWith) }
    }

    private fun assertUnchanged(stats: WriteStats, label: String) {
        assertEquals("$label wrote to the page store", emptyList<String>(), pageStoreWrites(stats))
        assertTrue("$label: $state vs ${lab.observe()}", state.matches(lab.observe()))
    }

    @Test
    fun anUnreadableImageWritesNothingToThePageStore() {
        val repository = lab.newRepository()
        val (result, stats) = lab.recording { runBlocking { ImportImage(1, unreadable = true).run(repository, lab, state) } }
        assertNull(result.imageId)
        assertUnchanged(stats, "unreadable image")
        lab.assertPageStoreMatchesLegacy()
    }

    @Test
    fun anUnreadablePdfWritesNothingToThePageStore() {
        val repository = lab.newRepository()
        val (result, stats) = lab.recording { runBlocking { ImportPdf(1, pageCount = 2, unreadable = true).run(repository, lab, state) } }
        assertEquals(emptyList<Long>(), result.addedPageIds)
        assertUnchanged(stats, "unreadable pdf")
        lab.assertPageStoreMatchesLegacy()
    }

    /** A file that is not a PDF fails after the asset was copied. */
    @Test
    fun aSourceThatIsNotAPdfWritesNothingToThePageStore() {
        val repository = lab.newRepository()
        val notPdf = java.io.File(lab.noteDir.parentFile, "not-a-pdf-${UUID.randomUUID()}.pdf").apply { writeText("hello") }
        try {
            val (result, stats) = lab.recording {
                runBlocking { repository.importPdf(lab.noteId, lab.branchId, Uri.fromFile(notPdf), null) }
            }
            assertNull(result)
            assertUnchanged(stats, "not a pdf")
            lab.assertPageStoreMatchesLegacy()
        } finally {
            notPdf.delete()
        }
    }

    /**
     * Cancelled while the asset is copied: the import throws, the page store is not written, and the
     * pending marker it leaves makes the next open rebuild to the same content.
     */
    @Test
    fun aCancelledImageImportWritesNothingToThePageStore() {
        val repository = lab.newRepository()
        val source = Uri.parse("content://storage-lab/cancelled.png")
        var importJob: Job? = null
        shadowOf(context.contentResolver).registerInputStreamSupplier(source, Supplier {
            importJob!!.cancel()
            ByteArrayInputStream(ByteArray(64))
        })
        val (outcome, stats) = lab.recording {
            runBlocking {
                val import = async(Dispatchers.IO, start = CoroutineStart.LAZY) {
                    repository.importImage(
                        lab.noteId, lab.branchId, source, 1, 200f, 300f, null, null, null,
                        ImageImportAssetPolicy.PRESERVE_SOURCE, null,
                    )
                }
                importJob = import
                runCatching { import.await() }
            }
        }
        assertTrue("expected a cancellation, got $outcome", outcome.exceptionOrNull() is CancellationException)
        assertUnchanged(stats, "cancelled image")
        lab.activatePageStore()
        assertTrue(state.matches(lab.observe()))
        lab.assertPageStoreMatchesLegacy()
    }
}
