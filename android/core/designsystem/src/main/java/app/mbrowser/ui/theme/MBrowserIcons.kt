package app.mbrowser.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/**
 * 1:1 port of the 43 geometric stroke icons from dev/design/prototype.js (`iconPaths`).
 * Every icon uses a 24x24 viewport, uniform 1.65 stroke width, and round caps/joins.
 */
object MBrowserIcons {
    private val strokeBrush = SolidColor(Color.Black)

    private fun strokeVector(
        name: String,
        vararg paths: String,
    ): ImageVector {
        val builder = ImageVector.Builder(
            name = name,
            defaultWidth = 21.dp,
            defaultHeight = 21.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        )
        for (d in paths) {
            val nodes: List<PathNode> = PathParser().parsePathString(d).toNodes()
            builder.addPath(
                pathData = nodes,
                pathFillType = PathFillType.NonZero,
                fill = null,
                stroke = strokeBrush,
                strokeLineWidth = 1.65f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
        return builder.build()
    }

    private fun circlePath(cx: Float, cy: Float, r: Float): String =
        "M ${cx - r} $cy a $r $r 0 1 0 ${r * 2f} 0 a $r $r 0 1 0 -${r * 2f} 0 Z"

    private fun rectPath(x: Float, y: Float, w: Float, h: Float, rx: Float = 0f): String {
        if (rx <= 0f) {
            return "M $x $y h $w v $h h -$w Z"
        }
        val r = rx.coerceAtMost(minOf(w, h) / 2f)
        val innerW = w - 2f * r
        val innerH = h - 2f * r
        return "M ${x + r} $y h $innerW a $r $r 0 0 1 $r $r v $innerH a $r $r 0 0 1 -$r $r " +
            "h -$innerW a $r $r 0 0 1 -$r -$r v -$innerH a $r $r 0 0 1 $r -$r Z"
    }

    val Back: ImageVector by lazy {
        strokeVector("Back", "m14 6-6 6 6 6M8 12h12")
    }

    val Forward: ImageVector by lazy {
        strokeVector("Forward", "m10 6 6 6-6 6m6-6H4")
    }

    val Next: ImageVector by lazy {
        strokeVector("Next", "m9 6 6 6-6 6")
    }

    val Refresh: ImageVector by lazy {
        strokeVector("Refresh", "M20 8a8 8 0 1 0 .3 7M20 3v6h-6")
    }

    val Close: ImageVector by lazy {
        strokeVector("Close", "m6 6 12 12M6 18 18 6")
    }

    val Collapse: ImageVector by lazy {
        strokeVector("Collapse", "m6 9 6 6 6-6")
    }

    val Expand: ImageVector by lazy {
        strokeVector("Expand", "m6 15 6-6 6 6")
    }

    val Stop: ImageVector by lazy {
        strokeVector("Stop", rectPath(7f, 7f, 10f, 10f, 1f))
    }

    val More: ImageVector by lazy {
        strokeVector("More", circlePath(5f, 12f, 1f), circlePath(12f, 12f, 1f), circlePath(19f, 12f, 1f))
    }

    val Tabs: ImageVector by lazy {
        strokeVector("Tabs", rectPath(4f, 7f, 13f, 13f, 2f), "M8 4h10a2 2 0 0 1 2 2v10")
    }

    val Search: ImageVector by lazy {
        strokeVector("Search", circlePath(10.4f, 10.4f, 5.6f), "m15 15 4.5 4.5")
    }

    val Site: ImageVector by lazy {
        strokeVector("Site", rectPath(5f, 10f, 14f, 11f, 2f), "M8 10V7a4 4 0 0 1 8 0v3m-4 5v2")
    }

    val Agent: ImageVector by lazy {
        strokeVector(
            "Agent",
            "M12 2.7c.7 5.7 3.6 8.6 9.3 9.3-5.7.7-8.6 3.6-9.3 9.3C11.3 15.6 8.4 12.7 2.7 12 8.4 11.3 11.3 8.4 12 2.7Z"
        )
    }

    val Book: ImageVector by lazy {
        strokeVector("Book", "M4 4h6a3 3 0 0 1 3 3v14a4 4 0 0 0-3-2H4zm16 0h-4a3 3 0 0 0-3 3v14a4 4 0 0 1 3-2h4z")
    }

    val Bookmark: ImageVector by lazy {
        strokeVector("Bookmark", "M6 4h12v16l-6-4-6 4z")
    }

    val Globe: ImageVector by lazy {
        strokeVector(
            "Globe",
            circlePath(12f, 12f, 8f),
            "M4 12h16m-8-8c4 4 4 12 0 16m0-16c-4 4-4 12 0 16"
        )
    }

    val Archive: ImageVector by lazy {
        strokeVector("Archive", "M5 9v11h14V9m-9 4h4", rectPath(4f, 4f, 16f, 5f, 1f))
    }

    val Download: ImageVector by lazy {
        strokeVector("Download", "M12 3v12m-4-4 4 4 4-4M5 17v4h14v-4")
    }

    val Settings: ImageVector by lazy {
        strokeVector(
            "Settings",
            "M4 6h16M4 12h16M4 18h16",
            circlePath(8f, 6f, 2f),
            circlePath(15f, 12f, 2f),
            circlePath(10f, 18f, 2f),
        )
    }

    val Pencil: ImageVector by lazy {
        strokeVector("Pencil", "m15 5 4 4M5 19l4.5-1L20 7.5a2.1 2.1 0 0 0-3-3L6 15z")
    }

    val Text: ImageVector by lazy {
        strokeVector("Text", "M5 6h14M5 10h14M5 14h10M5 18h7")
    }

    val Layout: ImageVector by lazy {
        strokeVector("Layout", rectPath(4f, 5f, 16f, 14f, 2f), "M4 10h16m-6 0v9")
    }

    val Image: ImageVector by lazy {
        strokeVector("Image", rectPath(4f, 5f, 16f, 14f, 2f), "m5 16 4-4 3 3 4-5 4 4m-9-5h.1")
    }

    val User: ImageVector by lazy {
        strokeVector("User", circlePath(12f, 8f, 3f), "M5 20v-1a7 5 0 0 1 14 0v1")
    }

    val Shield: ImageVector by lazy {
        strokeVector("Shield", "M12 3 5 6v5c0 5 3 8 7 10 4-2 7-5 7-10V6zm-3 9 2 2 4-4")
    }

    val Route: ImageVector by lazy {
        strokeVector(
            "Route",
            circlePath(5f, 18f, 2f),
            circlePath(19f, 6f, 2f),
            "M7 18h8a3 3 0 0 0 0-6H9a3 3 0 0 1 0-6h8"
        )
    }

    val Warning: ImageVector by lazy {
        strokeVector("Warning", "m12 3 9 16H3zm0 6v4m0 3v.1")
    }

    val Plus: ImageVector by lazy {
        strokeVector("Plus", "M12 5v14M5 12h14")
    }

    val File: ImageVector by lazy {
        strokeVector("File", "M6 3h8l4 4v14H6z", "M14 3v4h4")
    }

    val Layers: ImageVector by lazy {
        strokeVector("Layers", "m12 3 9 5-9 5-9-5z", "m3 13 9 5 9-5")
    }

    val Mic: ImageVector by lazy {
        strokeVector("Mic", rectPath(9f, 3f, 6f, 11f, 3f), "M5 11a7 7 0 0 0 14 0M12 18v3")
    }

    val Check: ImageVector by lazy {
        strokeVector("Check", "m5 12 4 4L19 6")
    }

    val Home: ImageVector by lazy {
        strokeVector("Home", "m3 11 9-8 9 8m-3-2v11H6V9m4 11v-6h4v6")
    }

    val History: ImageVector by lazy {
        strokeVector("History", circlePath(12f, 12f, 8f), "M12 7v5l3 2")
    }

    val Speed: ImageVector by lazy {
        strokeVector("Speed", "M5 19a9 9 0 1 1 14 0M8 15l-1-1m5-4v1m5 2-3 3m-2 3h.1")
    }

    val Lang: ImageVector by lazy {
        strokeVector("Lang", "M3 7h11M8.5 4v3m3 0c-1 5-4 8-8 10m3-8c1 3 3 5 6 6m1 5 4-9 4 9m-6-3h4")
    }

    val Share: ImageVector by lazy {
        strokeVector("Share", "M12 14V3m-4 4 4-4 4 4M6 10H4v10h16V10h-2")
    }

    val Key: ImageVector by lazy {
        strokeVector("Key", circlePath(8f, 10f, 4f), "m11 13 8 8m-2-2 2-2m-5-1 2-2")
    }

    val Help: ImageVector by lazy {
        strokeVector("Help", circlePath(12f, 12f, 9f), "M9 9a3 3 0 1 1 4.5 2.6c-1 .6-1.5 1.4-1.5 2.4m0 3v.1")
    }

    val Send: ImageVector by lazy {
        strokeVector("Send", "M12 20V4m-6 6 6-6 6 6")
    }

    val Private: ImageVector by lazy {
        strokeVector(
            "Private",
            "M3 13h18M7 13l2-7h6l2 7m-6 3h2",
            circlePath(8f, 17f, 3f),
            circlePath(16f, 17f, 3f),
        )
    }

    val Copy: ImageVector by lazy {
        strokeVector("Copy", rectPath(8f, 8f, 12f, 12f, 2f), "M16 5H5v11")
    }

    val Device: ImageVector by lazy {
        strokeVector("Device", rectPath(3f, 4f, 18f, 13f, 2f), "M8 21h8m-4-4v4")
    }

    val Palette: ImageVector by lazy {
        strokeVector(
            "Palette",
            "M12 4a8 8 0 0 0 0 16h2a2 2 0 0 0 2-2c0-1-1-1.8-1-2.5S16 14 17 14h1a2 2 0 0 0 2-2 8 8 0 0 0-8-8Z",
            "M7 11h.1M10 8h.1m4 0h.1"
        )
    }

    val QrCode: ImageVector by lazy {
        strokeVector(
            "QrCode",
            rectPath(4f, 4f, 6f, 6f, 1f),
            rectPath(14f, 4f, 6f, 6f, 1f),
            rectPath(4f, 14f, 6f, 6f, 1f),
            "M14 14h2v2h-2zm4 0h2v2h-2zm-4 4h2v2h-2zm4 0h2v2h-2zM7 7h.1M17 7h.1M7 17h.1"
        )
    }

    val Camera: ImageVector by lazy {
        strokeVector(
            "Camera",
            rectPath(3f, 7f, 18f, 13f, 2f),
            "M8 7l1.5-2.5h5L16 7",
            circlePath(12f, 13.5f, 3.5f),
        )
    }

    val FlashOn: ImageVector by lazy {
        strokeVector("FlashOn", "M13 3L5 14h6l-1 7 9-11h-6z")
    }

    val FlashOff: ImageVector by lazy {
        strokeVector("FlashOff", "M13 3L5 14h6l-1 7 9-11h-6z", "M4 4l16 16")
    }

    val FlashAuto: ImageVector by lazy {
        strokeVector(
            "FlashAuto",
            "M11 3L4 14h5l-1 7 8-11h-5z",
            "M17 19l2-5 2 5M17.6 17.5h2.8",
        )
    }

    val SwitchCamera: ImageVector by lazy {
        strokeVector(
            "SwitchCamera",
            "M17 4l3 3-3 3",
            "M20 7H9a4 4 0 0 0-4 4v1",
            "M7 20l-3-3 3-3",
            "M4 17h11a4 4 0 0 0 4-4v-1",
        )
    }

    val ChevronLeft: ImageVector by lazy {
        strokeVector("ChevronLeft", "m15 6-6 6 6 6")
    }

    val Crop: ImageVector by lazy {
        strokeVector("Crop", "M6 3v12a2 2 0 0 0 2 2h13", "M3 6h12a2 2 0 0 1 2 2v13")
    }

    val RotateLeft: ImageVector by lazy {
        strokeVector("RotateLeft", "M9 14 4 9l5-5", "M4 9h10a6 6 0 1 1-6 6")
    }

    val RotateRight: ImageVector by lazy {
        strokeVector("RotateRight", "m15 14 5-5-5-5", "M20 9H10a6 6 0 1 0 6 6")
    }

    val FlipH: ImageVector by lazy {
        strokeVector("FlipH", "M12 4v16", "M8 7 4 12l4 5Z", "M16 7l4 5-4 5Z")
    }

    val FlipV: ImageVector by lazy {
        strokeVector("FlipV", "M4 12h16", "M7 8 12 4l5 4Z", "M7 16l5 4 5-4Z")
    }

    val Tune: ImageVector by lazy {
        strokeVector("Tune", "M4 21v-7m0-4V3m8 18v-9m0-4V3m8 18v-5m0-4V3", "M2 14h4M10 8h4M18 16h4")
    }

    val Brush: ImageVector by lazy {
        strokeVector(
            "Brush",
            "M9.5 14.5 19 5a2 2 0 0 1 2.8 2.8l-9.5 9.5",
            "M9.5 14.5c-2.5.3-4.5 2-4.5 4.5 0 .7-.5 1.5-1.5 2 2.5.4 5-.3 6.5-2 .6-.7.8-1.6.5-2.5",
        )
    }

    val Highlight: ImageVector by lazy {
        strokeVector("Highlight", "m9 11-6 6v3h3l6-6", "m22 12-4.6 4.6a2 2 0 0 1-2.8 0l-5.2-5.2a2 2 0 0 1 0-2.8L14 4")
    }

    val Blur: ImageVector by lazy {
        strokeVector("Blur", rectPath(4f, 4f, 16f, 16f, 2f), "M10 4v16M14 4v16M4 10h16M4 14h16")
    }

    val TextScan: ImageVector by lazy {
        strokeVector(
            "TextScan",
            "M4 8V5a1 1 0 0 1 1-1h3M16 4h3a1 1 0 0 1 1 1v3M20 16v3a1 1 0 0 1-1 1h-3M8 20H5a1 1 0 0 1-1-1v-3",
            "M7 9h10M7 12h8M7 15h6",
        )
    }

    val Undo: ImageVector by lazy {
        strokeVector("Undo", "M9 14 4 9l5-5", "M4 9h10.5a5.5 5.5 0 0 1 0 11H11")
    }

    val Redo: ImageVector by lazy {
        strokeVector("Redo", "m15 14 5-5-5-5", "M20 9H9.5a5.5 5.5 0 0 0 0 11H13")
    }

    val Table: ImageVector by lazy {
        strokeVector("Table", rectPath(3f, 4f, 18f, 16f, 2f), "M3 10h18M3 15h18M9 4v16M15 4v16")
    }

    val Code: ImageVector by lazy {
        strokeVector("Code", "m8 8-4 4 4 4", "m16 8 4 4-4 4", "m13.5 6-3 12")
    }

    val ZoomIn: ImageVector by lazy {
        strokeVector("ZoomIn", circlePath(10.5f, 10.5f, 6f), "m15 15 5 5", "M10.5 8v5M8 10.5h5")
    }

    val ZoomOut: ImageVector by lazy {
        strokeVector("ZoomOut", circlePath(10.5f, 10.5f, 6f), "m15 15 5 5", "M8 10.5h5")
    }

    val DarkInvert: ImageVector by lazy {
        strokeVector("DarkInvert", "M20 14.5A8.5 8.5 0 1 1 9.5 4a6.5 6.5 0 0 0 10.5 10.5Z")
    }

    val ArrowShape: ImageVector by lazy {
        strokeVector("ArrowShape", "M5 19 19 5M11 5h8v8")
    }

    val CircleShapeIcon: ImageVector by lazy {
        strokeVector("CircleShapeIcon", circlePath(12f, 12f, 8f))
    }

    val RectShapeIcon: ImageVector by lazy {
        strokeVector("RectShapeIcon", rectPath(4f, 6f, 16f, 12f, 1.5f))
    }

    val Print: ImageVector by lazy {
        strokeVector("Print", "M6 9V4h12v5", rectPath(4f, 9f, 16f, 8f, 2f), "M7 14h10v6H7z")
    }

    val Video: ImageVector by lazy {
        strokeVector("Video", rectPath(3f, 6f, 13f, 12f, 2f), "m16 10 5-3v10l-5-3z")
    }

    val Audio: ImageVector by lazy {
        strokeVector("Audio", "M9 18V6l10-2v12", circlePath(7f, 18f, 2.5f), circlePath(17f, 16f, 2.5f))
    }

    val ExclamationCircle: ImageVector by lazy {
        strokeVector("ExclamationCircle", circlePath(12f, 12f, 9f), "M12 7v6", "M12 16.5v.1")
    }

    val Fullscreen: ImageVector by lazy {
        strokeVector("Fullscreen", "M4 9V5a1 1 0 0 1 1-1h4M15 4h4a1 1 0 0 1 1 1v4M20 15v4a1 1 0 0 1-1 1h-4M9 20H5a1 1 0 0 1-1-1v-4")
    }

    val FullscreenExit: ImageVector by lazy {
        strokeVector("FullscreenExit", "M9 4v4a1 1 0 0 1-1 1H4M20 9h-4a1 1 0 0 1-1-1V4M15 20v-4a1 1 0 0 1 1-1h4M4 15h4a1 1 0 0 1 1 1v4")
    }

    val Filter: ImageVector by lazy {
        strokeVector("Filter", "M4 5h16l-6 7v6l-4 2v-8z")
    }

    val Trash: ImageVector by lazy {
        strokeVector("Trash", "M4 7h16M9 7V4h6v3M7 7l1 13h8l1-13M10 11v6M14 11v6")
    }

    val Location: ImageVector by lazy {
        strokeVector(
            "Location",
            "M12 21s-6-5.6-6-10a6 6 0 1 1 12 0c0 4.4-6 10-6 10Z",
            circlePath(12f, 11f, 2.2f),
        )
    }

    val Play: ImageVector by lazy {
        strokeVector("Play", "M7 5l12 7-12 7z")
    }

    val Pause: ImageVector by lazy {
        strokeVector("Pause", "M8 5v14M16 5v14")
    }

    val SkipNext: ImageVector by lazy {
        strokeVector("SkipNext", "M6 6l8 6-8 6z", "M18 6v12")
    }

    val SkipPrev: ImageVector by lazy {
        strokeVector("SkipPrev", "M18 6l-8 6 8 6z", "M6 6v12")
    }

    val Headphones: ImageVector by lazy {
        strokeVector(
            "Headphones",
            "M4 14v-2a8 8 0 0 1 16 0v2",
            rectPath(3f, 13f, 4f, 6f, 1.5f),
            rectPath(17f, 13f, 4f, 6f, 1.5f),
        )
    }

    val Note: ImageVector by lazy {
        strokeVector(
            "Note",
            "M5 4h14v11l-5 5H5z",
            "M14 15v5M14 15h5",
            "M8 9h8M8 12.5h5",
        )
    }
}
