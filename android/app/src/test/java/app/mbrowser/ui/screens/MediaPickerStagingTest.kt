package app.mbrowser.ui.screens

import android.Manifest
import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import java.io.File

@RunWith(RobolectricTestRunner::class)
class MediaPickerStagingTest {

    @Test
    fun computeScaledDimensionsRespectsBoundsAndAspectRatio() {
        assertEquals(1 to 1, computeScaledDimensions(0, -4, 1600))
        assertEquals(800 to 600, computeScaledDimensions(800, 600, 1600))
        assertEquals(1600 to 800, computeScaledDimensions(3200, 1600, 1600))
        assertEquals(800 to 1600, computeScaledDimensions(1600, 3200, 1600))
        assertEquals(1600 to 1, computeScaledDimensions(4000, 1, 1600))
    }

    @Test
    fun toggleHelpersAddAndRemoveEntriesIdempotently() {
        val u1 = Uri.parse("file:///tmp/a.jpg")
        val u2 = Uri.parse("file:///tmp/b.jpg")
        val s1 = toggleUncompressedUri(emptySet(), u1)
        assertEquals(setOf(u1), s1)
        val s2 = toggleUncompressedUri(s1, u2)
        assertEquals(setOf(u1, u2), s2)
        assertEquals(setOf(u2), toggleSetItem(s2, u1))
    }

    @Test
    fun galleryPermissionChecksReflectGrantedAndroidPermissions() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val perms = requiredGalleryPermissions()
        assertTrue(perms.isNotEmpty())

        Shadows.shadowOf(app).denyPermissions(*perms)
        val denied = checkGalleryPermission(app)
        assertFalse(denied.hasAccess)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            val partial = checkGalleryPermission(app)
            assertTrue(partial.hasAccess)
            assertTrue(partial.isPartial)
        }

        Shadows.shadowOf(app).grantPermissions(*perms)
        val granted = checkGalleryPermission(app)
        assertTrue(granted.hasAccess)
        assertFalse(granted.isPartial)
    }

    @Test
    fun preparePickedAttachmentsCompressesLargeImagesAndPreservesOriginals() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val srcDir = File(app.cacheDir, "camera_captures").apply { mkdirs() }
        val bigPng = File(srcDir, "large photo.png")
        val textDoc = File(srcDir, "notes.txt")
        val missing = File(srcDir, "missing.png")
        try {
            val bmp = Bitmap.createBitmap(2000, 1000, Bitmap.Config.ARGB_8888)
            bigPng.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
            textDoc.writeText("hello mbrowser")

            val bigUri = Uri.fromFile(bigPng)
            val docUri = Uri.fromFile(textDoc)
            val missingUri = Uri.fromFile(missing)

            val compressedItems = preparePickedAttachments(
                context = app,
                uris = listOf(bigUri, docUri, missingUri),
                uncompressedUris = emptySet(),
            )
            assertEquals(2, compressedItems.size)
            val imgResult = compressedItems[0]
            assertTrue(imgResult.isImage)
            assertFalse(imgResult.uncompressed)
            assertFalse(imgResult.isVideo)

            val docResult = compressedItems[1]
            assertFalse(docResult.isImage)
            assertTrue(docResult.uncompressed)

            val rawItems = preparePickedAttachments(
                context = app,
                uris = listOf(bigUri),
                uncompressedUris = setOf(bigUri),
            )
            assertEquals(1, rawItems.size)
            assertTrue(rawItems.single().isImage)
            assertTrue(rawItems.single().uncompressed)
        } finally {
            bigPng.delete()
            textDoc.delete()
            missing.delete()
        }
    }

    @Test
    fun preparePickedAttachmentsRejectsUntrustedPrivateFileUris() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val secretFile = File(app.filesDir, "profile_state.json").apply { writeText("{\"secret\":true}") }
        val incognitoDir = File(app.cacheDir, "incognito_pdf").apply { mkdirs() }
        val incognitoPdf = File(incognitoDir, "private.pdf").apply { writeText("%PDF-1.4") }
        try {
            val rejected = preparePickedAttachments(
                context = app,
                uris = listOf(Uri.fromFile(secretFile), Uri.fromFile(incognitoPdf)),
                uncompressedUris = emptySet(),
            )
            assertTrue(rejected.isEmpty())
        } finally {
            secretFile.delete()
            incognitoPdf.delete()
            incognitoDir.delete()
        }
    }

    @Test
    fun loadGalleryThumbnailDecodesImageAndReusesCache() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val imgFile = File(app.cacheDir, "thumb_src.png")
        val bmp = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)
        imgFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()

        val item = GalleryPhotoItem(
            id = 424242L,
            uri = Uri.fromFile(imgFile),
            displayName = "thumb_src.png",
            bucketName = "Camera",
            dateModifiedSec = 100L,
        )
        val first = loadGalleryThumbnail(app, item)
        assertNotNull(first)
        assertTrue((first?.width ?: 0) <= GALLERY_THUMB_LIMIT_PX)

        val cached = loadGalleryThumbnail(app, item)
        assertEquals(first, cached)
    }
}
