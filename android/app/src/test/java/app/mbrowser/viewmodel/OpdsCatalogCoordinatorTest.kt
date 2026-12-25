package app.mbrowser.viewmodel

import android.net.Uri
import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.LibraryBookEntry
import app.mbrowser.data.OpdsCatalogEntry
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.engine.HttpFileTransfer
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.ProxyHttpGetResponse
import app.mbrowser.engine.book.ImportBookResult
import app.mbrowser.engine.book.OpdsEntry
import app.mbrowser.engine.book.OpdsLink
import app.mbrowser.rust.NativeBookmarkDto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.concurrent.ConcurrentHashMap

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class OpdsCatalogCoordinatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakePersistence : ProfilePersistencePort {
        override var suppressPersistenceForPendingRestart: Boolean = false
        override fun persistActiveProfile(immediate: Boolean) = Unit
        override fun cancelPendingPersist() = Unit
        override fun saveProfiles(profiles: List<BrowserProfile>, activeProfileId: String) = Unit
        override fun loadLatestProfileState(profile: BrowserProfile): PersistedProfileState = PersistedProfileState()
        override fun loadPasswords(profileId: String): List<PasswordVaultEntry> = emptyList()
        override fun deleteProfileFiles(profileId: String) = Unit
        override fun pruneTabSessionStates(profileId: String, activeTabIds: Set<String>) = Unit
        override fun cacheDirectoryPath(profileId: String): String = ""
    }

    private class ScriptedProxyPort : ProxyResolutionPort {
        val deferred = ConcurrentHashMap<String, CompletableDeferred<ProxyHttpGetResponse>>()
        val immediate = ConcurrentHashMap<String, ProxyHttpGetResponse>()

        override fun resolveEffectiveProxyForUrl(
            url: String,
            incognito: Boolean,
            documentUrl: String?,
            privateProxyEnabled: Boolean,
            state: MBrowserUiState,
        ): ProxyProfile? = null
        override fun modelTransferOptions(url: String, state: MBrowserUiState): HttpFileTransfer.Options = HttpFileTransfer.Options()
        override fun fetchBytesWithProxy(
            url: String,
            incognito: Boolean,
            imageDocumentUrl: String?,
            imageReferrerPolicy: String,
            maxBytes: Int,
            bypassCache: Boolean,
        ): Pair<ByteArray, String>? = null

        override fun fetchHttpGetWithProxy(
            url: String,
            headers: Map<String, String>,
            incognito: Boolean,
            maxBytes: Int,
        ): ProxyHttpGetResponse {
            deferred[url]?.let { gate -> return runBlocking { gate.await() } }
            return immediate[url] ?: error("Unexpected URL: $url")
        }
    }

    private fun fakeGateway(root: File, alreadyExistedBook: LibraryBookEntry? = null): LibraryPlatformGateway =
        object : LibraryPlatformGateway {
            override val filesDir: File = root
            override val cacheDir: File = root
            override val downloadsDir: File = root
            override val archivesDir: File = File(root, "archives").apply { mkdirs() }
            override fun queryUriNameAndMime(uri: Uri): Pair<String, String> = "book.epub" to "application/epub+zip"
            override fun importBookToLibrary(source: LocalDocumentSource, existingBooks: List<LibraryBookEntry>): ImportBookResult {
                if (alreadyExistedBook != null) return ImportBookResult(alreadyExistedBook, alreadyExisted = true)
                val dest = File(filesDir, "lib_${source.name}").apply {
                    writeBytes(File(source.path!!).readBytes())
                }
                return ImportBookResult(
                    LibraryBookEntry(
                        id = "lib-imported",
                        title = source.name.substringBeforeLast('.'),
                        filename = source.name,
                        format = source.name.substringAfterLast('.').uppercase(),
                        localPath = dest.absolutePath,
                    ),
                    alreadyExisted = false,
                )
            }
            override fun deleteBookFiles(entry: LibraryBookEntry) = Unit
            override fun exportReadingZipToUri(item: ReadingListEntry, destUri: Uri): Result<Unit> = Result.success(Unit)
            override fun buildReadingShareZip(item: ReadingListEntry): File? = null
            override fun updatePasswords(
                profileId: String,
                transform: (List<PasswordVaultEntry>) -> List<PasswordVaultEntry>,
            ): List<PasswordVaultEntry> = emptyList()
            override fun exportBookmarksHtml(bookmarks: List<NativeBookmarkDto>): String = ""
            override fun importBookmarksHtml(html: String): List<NativeBookmarkDto> = emptyList()
            override fun openLocalFile(path: String, mime: String) = Unit
            override fun shareLocalFile(file: File, mime: String, title: String) = Unit
            override fun shareLink(title: String, text: String) = Unit
            override fun sendAutofill(tabId: String, username: String, password: String, expectedHost: String) = Unit
            override fun saveActivePdfToFile(tabId: String, outFile: File, onDone: (Result<File>) -> Unit) = Unit
            override fun saveBytesToPublicGallery(filename: String, mimeType: String, bytes: ByteArray): Uri? = null
        }

    private fun atomFeedXml(title: String, nextHref: String = ""): ByteArray = """<?xml version="1.0" encoding="utf-8"?>
        <feed xmlns="http://www.w3.org/2005/Atom">
          <title>$title</title>
          ${if (nextHref.isNotBlank()) """<link rel="next" href="$nextHref"/>""" else ""}
          <link rel="search" href="https://cat.example/search?q={searchTerms}"/>
        </feed>
    """.trimIndent().toByteArray()

    @Test
    fun cancelsStaleNavigationIsolatesCatalogSearchCleansTempAndPreservesDjvuExtension() = runTest {
        val root = tempFolder.newFolder("opds_root")
        val proxy = ScriptedProxyPort()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val catA = OpdsCatalogEntry(id = "cat-a", title = "Catalog A", url = "https://cat.example/a")
        val catB = OpdsCatalogEntry(id = "cat-b", title = "Catalog B", url = "https://cat.example/b")

        val state = UiStateHolder(MBrowserUiState())
        val existingEpub = File(root, "existing.epub").apply { writeText("existing-book") }
        val dupTarget = LibraryBookEntry(
            id = "lib-exact",
            title = "DifferentCatalogName",
            filename = "existing.epub",
            format = "EPUB",
            localPath = existingEpub.absolutePath,
        )
        val sameTitleDecoy = LibraryBookEntry(
            id = "lib-decoy",
            title = "Same Title",
            filename = "decoy.epub",
            format = "EPUB",
            localPath = File(root, "decoy.epub").apply { writeText("decoy") }.absolutePath,
        )
        state.update { it.copy(libraryBooks = listOf(sameTitleDecoy, dupTarget)) }

        val gw = fakeGateway(root, alreadyExistedBook = dupTarget)
        val docs = LocalLibraryDocumentsCoordinator(
            state = state,
            persistence = FakePersistence(),
            proxyPort = proxy,
            gateway = gw,
            upsertDownload = {},
            scope = TestScope(dispatcher),
            isReady = { true },
            onQueueStartupDocument = {},
            ioDispatcher = dispatcher,
        )
        val opds = OpdsCatalogCoordinator(
            cacheDir = root,
            state = state,
            persistence = FakePersistence(),
            proxyPort = proxy,
            docs = docs,
            scope = TestScope(dispatcher),
            ioDispatcher = dispatcher,
        )

        // BUG-096 & BUG-097: stale slow feed & search in A must NOT corrupt B
        val gateA = CompletableDeferred<ProxyHttpGetResponse>()
        proxy.deferred[catA.url] = gateA
        proxy.immediate[catB.url] = ProxyHttpGetResponse(200, catB.url, emptyMap(), atomFeedXml("Feed B"))
        opds.openCatalog(catA)
        opds.openCatalog(catB)
        advanceUntilIdle()
        gateA.complete(ProxyHttpGetResponse(200, catA.url, emptyMap(), atomFeedXml("Feed A")))
        advanceUntilIdle()
        assertEquals("Feed B", opds.uiState.value.currentFeed?.title)
        assertEquals(1, opds.uiState.value.feedStack.size)

        // BUG-102 & BUG-103: duplicate OPDS import opens exact dupTarget and cleans cacheDir/opds_dl
        proxy.immediate["https://cat.example/dl/book"] = ProxyHttpGetResponse(
            200,
            "https://cat.example/dl/book",
            mapOf("content-type" to "application/epub+zip"),
            byteArrayOf(1, 2, 3),
        )
        opds.downloadAcquisition(
            entry = OpdsEntry(id = "e1", title = "Same Title"),
            link = OpdsLink(href = "https://cat.example/dl/book", type = "application/epub+zip"),
            openImmediately = true,
        )
        advanceUntilIdle()
        assertEquals(dupTarget.localPath, state.value.localDocument?.path)
        assertTrue(File(root, "opds_dl").listFiles().orEmpty().isEmpty())

        // BUG-104: DjVu acquisition keeps .djvu (never .epub) & reports unsupported viewer clearly
        docs.closeLocalDocument()
        val djvuGw = fakeGateway(root, alreadyExistedBook = null)
        val djvuDocs = LocalLibraryDocumentsCoordinator(
            state = state,
            persistence = FakePersistence(),
            proxyPort = proxy,
            gateway = djvuGw,
            upsertDownload = {},
            scope = TestScope(dispatcher),
            isReady = { true },
            onQueueStartupDocument = {},
            ioDispatcher = dispatcher,
        )
        val djvuOpds = OpdsCatalogCoordinator(
            cacheDir = root,
            state = state,
            persistence = FakePersistence(),
            proxyPort = proxy,
            docs = djvuDocs,
            scope = TestScope(dispatcher),
            ioDispatcher = dispatcher,
        )
        djvuOpds.openCatalog(catB)
        advanceUntilIdle()
        proxy.immediate["https://cat.example/dl/scan.djvu"] = ProxyHttpGetResponse(
            200,
            "https://cat.example/dl/scan.djvu",
            mapOf("content-type" to "image/vnd.djvu"),
            "AT&TFORM".toByteArray(),
        )
        djvuOpds.downloadAcquisition(
            entry = OpdsEntry(id = "e2", title = "Old Scan"),
            link = OpdsLink(href = "https://cat.example/dl/scan.djvu", type = "image/vnd.djvu"),
            openImmediately = true,
        )
        advanceUntilIdle()
        val savedDjvu = state.value.libraryBooks.first { it.id == "lib-imported" }
        assertTrue(savedDjvu.filename.endsWith(".djvu"))
        assertFalse(savedDjvu.filename.endsWith(".epub"))
        assertNull(state.value.localDocument)
        assertNotNull(djvuOpds.uiState.value.errorMessage)
        assertTrue(File(root, "opds_dl").listFiles().orEmpty().isEmpty())
    }
}
