package app.mbrowser

import android.net.Uri
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MainActivityUriPolicyTest {
    @Test
    fun rejectsFileSchemeAndPrivateOwnFileProviderSegments() {
        val rejected = listOf(
            "file:///data/data/app.mbrowser/files/mbrowser_vault_v1",
            "content://app.mbrowser.fileprovider/downloads/secret.pdf",
            "content://app.mbrowser.fileprovider/archives/snap.zip",
            "content://app.mbrowser.fileprovider/agent_attachments/file.txt",
            "content://app.mbrowser.fileprovider/shared",
            "content://app.mbrowser.fileprovider/shared/../downloads/secret.pdf",
        )
        rejected.forEach { raw ->
            assertTrue("Expected rejected: $raw", isUntrustedIncomingUri(Uri.parse(raw), "app.mbrowser"))
        }
    }

    @Test
    fun allowsSharedOwnFileProviderAndExternalContentUris() {
        assertFalse(
            isUntrustedIncomingUri(
                Uri.parse("content://app.mbrowser.fileprovider/shared/e2e_sample_doc.txt"),
                "app.mbrowser",
            ),
        )
        assertFalse(
            isUntrustedIncomingUri(
                Uri.parse("content://app.mbrowser.debug.fileprovider/shared/e2e_sample_doc.txt"),
                "app.mbrowser.debug",
            ),
        )
        assertFalse(
            isUntrustedIncomingUri(
                Uri.parse("content://com.android.externalstorage.documents/document/primary:book.epub"),
                "app.mbrowser",
            ),
        )
    }
}
