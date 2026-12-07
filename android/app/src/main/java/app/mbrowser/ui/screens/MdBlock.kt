package app.mbrowser.ui.screens

internal sealed interface MdBlock {
    data class Heading(val level: Int, val text: String, val lineIndex: Int) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class Quote(val text: String) : MdBlock
    data class CodeBlock(val language: String, val code: String) : MdBlock
    data class BulletItem(val indent: Int, val marker: String, val text: String) : MdBlock
    data class TaskItem(val indent: Int, val checked: Boolean, val text: String, val lineIndex: Int) : MdBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MdBlock
    data object Divider : MdBlock
}
