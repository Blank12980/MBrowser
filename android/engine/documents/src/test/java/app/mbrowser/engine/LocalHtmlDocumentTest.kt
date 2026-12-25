package app.mbrowser.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class LocalHtmlDocumentTest {

    @Test
    fun analyzeHtmlDocumentExtractsMetadataOutlineLinksAndStats() {
        val html = """
            <!DOCTYPE html>
            <html lang="ru">
            <head>
              <meta charset="UTF-8">
              <meta name="description" content="Test &amp; Demo Page">
              <title>Sample &amp; Title</title>
              <style>body { color: #000; }</style>
              <script>console.log("hi");</script>
            </head>
            <body>
              <h1 id="intro">Introduction</h1>
              <p>Hello world with a few words for reading time.</p>
              <h2>Details &amp; Specs</h2>
              <a href="https://example.org/docs">External Docs</a>
              <a href="#intro">Back to top</a>
              <a href="mailto:test@example.org">Mail</a>
              <a href="javascript:alert(1)">Evil</a>
              <img src="data:image/png;base64,AAAA" alt="pic">
              <table><tr><td>Cell</td></tr></table>
            </body>
            </html>
        """.trimIndent()

        val analysis = analyzeHtmlDocument(html)
        assertEquals("Sample & Title", analysis.title)
        assertEquals("Test & Demo Page", analysis.description)
        assertEquals("ru", analysis.language)
        assertEquals("UTF-8", analysis.charset)
        assertEquals(2, analysis.headings.size)
        assertEquals("intro", analysis.headings[0].anchorId)
        assertEquals(1, analysis.headings[0].level)
        assertEquals("mb-h-1", analysis.headings[1].anchorId)
        assertEquals("Details & Specs", analysis.headings[1].text)
        assertEquals(4, analysis.links.size)
        assertEquals(HtmlLinkKind.EXTERNAL, analysis.links[0].kind)
        assertEquals(HtmlLinkKind.ANCHOR, analysis.links[1].kind)
        assertEquals(HtmlLinkKind.MAIL_OR_TEL, analysis.links[2].kind)
        assertEquals(HtmlLinkKind.UNSAFE, analysis.links[3].kind)
        assertEquals(1, analysis.scriptCount)
        assertEquals(1, analysis.styleCount)
        assertEquals(1, analysis.imageCount)
        assertEquals(1, analysis.tableCount)
        assertTrue(analysis.wordCount >= 10)
        assertEquals(1, analysis.readingMinutes)
    }

    @Test
    fun prepareHtmlForViewerInjectsStrictCspViewportAnchorsAndThemeCss() {
        val html = "<html><head><title>Doc</title></head><body><h2>Section One</h2><p>Body</p></body></html>"

        val strict = prepareHtmlForViewer(
            html,
            HtmlRenderOptions(
                viewMode = HtmlViewMode.PREVIEW,
                theme = HtmlViewerTheme.DARK,
                viewportMode = HtmlViewportMode.DESKTOP,
                allowJavaScript = false,
            ),
        )
        assertTrue(strict.contains("script-src 'none'"))
        assertTrue(strict.contains("default-src 'none'"))
        assertTrue(strict.contains("width=1024"))
        assertTrue(strict.contains("""id="mb-h-0""""))
        assertTrue(strict.contains("mbrowser-viewer-theme"))
        assertTrue(strict.contains("#14171C"))

        val withJs = prepareHtmlForViewer(
            html,
            HtmlRenderOptions(allowJavaScript = true, viewportMode = HtmlViewportMode.MOBILE),
        )
        assertTrue(withJs.contains("script-src 'unsafe-inline'"))
        assertTrue(withJs.contains("width=device-width"))
        assertFalse(withJs.contains("mbrowser-viewer-theme"))
    }

    @Test
    fun prepareHtmlForViewerReaderModeStripsScriptsAndWrapsCleanTypography() {
        val html = """
            <html>
            <head><title>Article Title</title><script>alert(1)</script><style>.x{color:red}</style></head>
            <body><p>Clean paragraph content.</p></body>
            </html>
        """.trimIndent()

        val reader = prepareHtmlForViewer(
            html,
            HtmlRenderOptions(viewMode = HtmlViewMode.READER, theme = HtmlViewerTheme.SEPIA, fontSizeSp = 20),
        )
        assertTrue(reader.contains("Article Title"))
        assertTrue(reader.contains("Clean paragraph content."))
        assertTrue(reader.contains("#F5ECD7"))
        assertTrue(reader.contains("font-size: 20px"))
        assertFalse(reader.contains("alert(1)"))
    }

    @Test
    fun formatHtmlSourceIndentsMinifiedMarkupAndPreservesPre() {
        val minified = "<div><h1>Title</h1><p>Hello</p><pre>a  b\nc</pre></div>"
        val formatted = formatHtmlSource(minified)
        val lines = formatted.lines()
        assertEquals("<div>", lines[0])
        assertEquals("  <h1>", lines[1])
        assertTrue(formatted.contains("<pre>a  b\nc</pre>"))
    }

    @Test
    fun extractMhtmlPrimaryHtmlDecodesQuotedPrintableAndBase64() {
        val qpMhtml = listOf(
            "MIME-Version: 1.0",
            "Content-Type: multipart/related; boundary=\"BOUND123\"",
            "",
            "--BOUND123",
            "Content-Type: text/html; charset=\"utf-8\"",
            "Content-Transfer-Encoding: quoted-printable",
            "",
            "<html><body><h1>=D0=9F=D1=80=D0=B8=D0=B2=D0=B5=D1=82</h1></body></html>",
            "--BOUND123--",
            "",
        ).joinToString("\r\n").toByteArray(Charsets.ISO_8859_1)
        assertTrue(extractMhtmlPrimaryHtml(qpMhtml).contains("Привет"))

        val b64Body = Base64.getEncoder().encodeToString("<html><body><p>Base64 OK</p></body></html>".toByteArray(Charsets.UTF_8))
        val b64Mhtml = listOf(
            "Content-Type: multipart/related; boundary=B64PART",
            "",
            "--B64PART",
            "Content-Type: text/html; charset=utf-8",
            "Content-Transfer-Encoding: base64",
            "",
            b64Body,
            "--B64PART--",
            "",
        ).joinToString("\n").toByteArray(Charsets.ISO_8859_1)
        assertTrue(extractMhtmlPrimaryHtml(b64Mhtml).contains("Base64 OK"))
    }

    @Test
    fun decodeEntitiesIsSinglePassAndMhtmlUsesHeaderBoundaryWithoutStrippingCommentDashes() {
        val html = "<html><head><title>A &amp;lt;b&amp;gt; B</title></head><body><p>ok</p></body></html>"
        assertEquals("A &lt;b&gt; B", analyzeHtmlDocument(html).title)

        val mhtml = listOf(
            "Content-Type: multipart/related; boundary=\"REALBOUND\"",
            "",
            "--REALBOUND",
            "Content-Type: text/html; charset=utf-8",
            "",
            "<html><body><p>boundary=fake</p><!-- end -->",
            "--REALBOUND--",
            "",
        ).joinToString("\r\n").toByteArray(Charsets.ISO_8859_1)
        val extracted = extractMhtmlPrimaryHtml(mhtml)
        assertTrue("Expected fake boundary text preserved, got: $extracted", extracted.contains("boundary=fake"))
        assertTrue("Expected trailing HTML comment preserved, got: $extracted", extracted.endsWith("<!-- end -->"))
    }

    @Test
    fun supportsMhtmlAndClassifiesAsHtml() {
        assertTrue(supportsLocalDocument("saved_page.mhtml"))
        assertTrue(supportsLocalDocument("archive.mht"))
        assertEquals(DocumentFormat.HTML, classifyDocumentFormat("mhtml"))
        assertEquals(DocumentFormat.HTML, classifyDocumentFormat("xhtml"))
    }

    @Test
    fun cspInjectionSkipsCommentsAndAttributesAndBlocksUnsafeSchemes() {
        val commentSpoof = "<!-- <head> --><html><head></head><body>Hi</body></html>"
        val prepared = prepareHtmlForViewer(commentSpoof, HtmlRenderOptions(viewMode = HtmlViewMode.PREVIEW))
        val commentEnd = prepared.indexOf("-->")
        val cspIdx = prepared.indexOf("Content-Security-Policy")
        assertTrue("CSP meta must not be inside comment", cspIdx > commentEnd)

        val attrSpoof = """<html data-x="<head>"><body>Hi</body></html>"""
        val preparedAttr = prepareHtmlForViewer(attrSpoof, HtmlRenderOptions(viewMode = HtmlViewMode.PREVIEW))
        val cspAttrIdx = preparedAttr.indexOf("Content-Security-Policy")
        assertTrue("CSP meta must be outside attribute", cspAttrIdx > preparedAttr.indexOf(">"))

        assertEquals(HtmlLinkKind.UNSAFE, classifyHtmlLink("&#106;avascript:alert(1)"))
        assertEquals(HtmlLinkKind.UNSAFE, classifyHtmlLink("java\tscript:alert(1)"))
        assertEquals(HtmlLinkKind.UNSAFE, classifyHtmlLink("data:text/html,<h1>x</h1>"))
        assertEquals(HtmlLinkKind.UNSAFE, classifyHtmlLink("blob:https://example.com/123"))
        assertEquals(HtmlLinkKind.UNSAFE, classifyHtmlLink("intent://scan/#Intent;end"))
        assertEquals(HtmlLinkKind.UNSAFE, classifyHtmlLink("content://app.mbrowser/secret"))

        assertEquals("x=-5&y=+1", decodeQuotedPrintable("x=-5&y=+1"))

        val lfMhtml = listOf(
            "Content-Type: multipart/related; boundary=\"part;1\"",
            "",
            "--part;1",
            "Content-Type: text/html; charset=utf-8",
            "",
            "<html><body><p>START</p>\r\n\r\n<p>END</p></body></html>",
            "--part;1--",
            "",
        ).joinToString("\n").toByteArray(Charsets.ISO_8859_1)
        val extracted = extractMhtmlPrimaryHtml(lfMhtml)
        assertTrue(extracted.contains("START"))
        assertTrue(extracted.contains("END"))
    }
}
