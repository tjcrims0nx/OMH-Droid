package com.openmind.harness

import java.util.Collections
import java.util.Locale

/** A bounded, non-executable subset of OpenUI Lang, shared in shape with the Apple port. */
object NativeOpenUI {
    enum class Style { BODY, HEADING, CAPTION }

    sealed interface Block
    class Line(@JvmField val text: String, @JvmField val style: Style) : Block
    class Table(@JvmField val headers: List<String>, @JvmField val rows: List<List<String>>) : Block

    private enum class Kind { ID, STRING, PUNCT }
    private class Token(val type: Kind, val text: String)
    private sealed interface Node {
        class Stack(val children: List<Node>) : Node
        class Grid(val columns: List<Node>) : Node
        class Column(val heading: String, val cells: List<String>) : Node
        class Text(val lines: List<Line>) : Node
        class Ref(val name: String) : Node
    }

    /** Returns complete read-only blocks; otherwise the caller preserves the original text. */
    @JvmStatic
    fun read(response: String?): List<Block>? {
        if (response == null || response.length > 16_000) return null
        var source = response.trim { it <= ' ' }.replace("\r\n", "\n")
        if (source.startsWith("```")) {
            val newline = source.indexOf('\n')
            val closer = source.lastIndexOf('\n')
            if (newline < 0 || closer <= newline || source.substring(closer + 1) != "```") return null
            when (source.substring(0, newline).lowercase(Locale.ROOT)) {
                "```", "```openui", "```openui-lang" -> Unit
                else -> return null
            }
            source = source.substring(newline + 1, closer).trim { it <= ' ' }
        }
        if (!source.startsWith("root")) return null
        return try {
            val plan = Parser(lex(source)).program()
            val root = plan["root"] as? Node.Stack ?: return null
            val reader = Reader(plan)
            reader.walk(root, setOf("root"), 0)
            reader.used.add("root")
            expect(reader.blocks.isNotEmpty() && reader.used == plan.keys)
            Collections.unmodifiableList(reader.blocks)
        } catch (_: Invalid) {
            null
        }
    }

    private class Invalid : RuntimeException() {
        override fun fillInStackTrace(): Throwable = this
    }

    private fun expect(ok: Boolean) { if (!ok) throw Invalid() }
    private fun alpha(c: Char) = c == '_' || c in 'a'..'z' || c in 'A'..'Z'

    private fun lex(source: String): List<Token> {
        val tokens = ArrayList<Token>()
        var cursor = 0
        while (cursor < source.length) {
            val c = source[cursor++]
            if (c == ' ' || c == '\n' || c == '\r' || c == '\t') continue
            expect(tokens.size < 512)
            when {
                c in "()[]=," -> tokens.add(Token(Kind.PUNCT, c.toString()))
                alpha(c) -> {
                    val start = cursor - 1
                    while (cursor < source.length && (alpha(source[cursor]) || source[cursor] in '0'..'9')) cursor++
                    expect(cursor - start <= 64)
                    tokens.add(Token(Kind.ID, source.substring(start, cursor)))
                }
                c == '"' -> {
                    val literal = StringBuilder()
                    var closed = false
                    while (cursor < source.length) {
                        var v = source[cursor++]
                        if (v == '"') {
                            closed = true
                            break
                        }
                        expect(v >= ' ')
                        if (v == '\\') {
                            expect(cursor < source.length)
                            v = when (val escape = source[cursor++]) {
                                '"', '\\', '/' -> escape
                                'b' -> '\b'
                                'f' -> '\u000c'
                                'n' -> '\n'
                                'r' -> '\r'
                                't' -> '\t'
                                'u' -> {
                                    expect(cursor + 4 <= source.length)
                                    var unit = 0
                                    repeat(4) {
                                        val h = source[cursor++]
                                        val digit = when (h) {
                                            in '0'..'9' -> h - '0'
                                            in 'a'..'f' -> h - 'a' + 10
                                            in 'A'..'F' -> h - 'A' + 10
                                            else -> throw Invalid()
                                        }
                                        unit = unit * 16 + digit
                                    }
                                    unit.toChar()
                                }
                                else -> throw Invalid()
                            }
                        }
                        literal.append(v)
                        expect(literal.length <= 3000)
                    }
                    expect(closed)
                    var at = 0
                    while (at < literal.length) {
                        val unit = literal[at++]
                        expect(!Character.isLowSurrogate(unit))
                        if (Character.isHighSurrogate(unit)) {
                            expect(at < literal.length && Character.isLowSurrogate(literal[at]))
                            at++
                        }
                    }
                    tokens.add(Token(Kind.STRING, literal.toString()))
                }
                else -> throw Invalid()
            }
        }
        return tokens
    }

    private class Parser(private val tokens: List<Token>) {
        private var cursor = 0

        fun program(): Map<String, Node> {
            val assignments = HashMap<String, Node>()
            while (cursor < tokens.size) {
                val name = read(Kind.ID)
                expect(assignments.size < 32 && name !in assignments && take("="))
                assignments[name] = expression(0)
            }
            return assignments
        }

        private fun take(punctuation: String): Boolean {
            if (cursor >= tokens.size) return false
            val token = tokens[cursor]
            if (token.type != Kind.PUNCT || punctuation != token.text) return false
            cursor++
            return true
        }

        private fun read(kind: Kind): String {
            expect(cursor < tokens.size && tokens[cursor].type == kind)
            return tokens[cursor++].text
        }

        private fun expression(depth: Int): Node {
            expect(depth <= 6)
            val name = read(Kind.ID)
            if (!take("(")) return Node.Ref(name)
            return when (name) {
                "Stack", "Card", "Table" -> {
                    expect(take("["))
                    val children = ArrayList<Node>()
                    if (!take("]")) {
                        do {
                            expect(children.size < 32)
                            children.add(expression(depth + 1))
                        } while (take(","))
                        expect(take("]"))
                    }
                    expect(take(")"))
                    if (name == "Table") Node.Grid(children) else Node.Stack(children)
                }
                "Col" -> {
                    val heading = read(Kind.STRING)
                    expect(heading.isNotEmpty() && take(",") && take("["))
                    val cells = ArrayList<String>()
                    if (!take("]")) {
                        do {
                            expect(cells.size < 40)
                            cells.add(read(Kind.STRING))
                        } while (take(","))
                        expect(take("]"))
                    }
                    expect(take(")"))
                    Node.Column(heading, cells)
                }
                "TextContent", "CardHeader" -> {
                    val text = read(Kind.STRING)
                    val second = if (take(",")) read(Kind.STRING) else null
                    expect(take(")"))
                    if (name == "CardHeader") {
                        val parts = ArrayList<Line>(2)
                        parts.add(Line(text, Style.HEADING))
                        if (second != null) parts.add(Line(second, Style.CAPTION))
                        Node.Text(parts)
                    } else {
                        val kind = when (second ?: "default") {
                            "large", "large-heavy", "medium-heavy" -> Style.HEADING
                            "small", "extra-small", "small-heavy" -> Style.CAPTION
                            "medium", "default" -> Style.BODY
                            else -> throw Invalid()
                        }
                        Node.Text(listOf(Line(text, kind)))
                    }
                }
                else -> throw Invalid()
            }
        }
    }

    private class Reader(private val plan: Map<String, Node>) {
        val used = HashSet<String>()
        val blocks = ArrayList<Block>()
        private var visits = 0

        private fun count(depth: Int) { expect(depth <= 8 && ++visits <= 256) }

        private fun ref(name: String, chain: Set<String>): Node {
            expect(name !in chain)
            val found = plan[name] ?: throw Invalid()
            used.add(name)
            return found
        }

        private fun column(node: Node, chain: Set<String>, depth: Int): Node.Column {
            count(depth)
            return when (node) {
                is Node.Column -> node
                is Node.Ref -> column(ref(node.name, chain), chain + node.name, depth + 1)
                else -> throw Invalid()
            }
        }

        fun walk(node: Node, chain: Set<String>, depth: Int) {
            count(depth)
            when (node) {
                is Node.Stack -> node.children.forEach { walk(it, chain, depth + 1) }
                is Node.Text -> {
                    expect(blocks.size + node.lines.size <= 32)
                    blocks.addAll(node.lines)
                }
                is Node.Grid -> {
                    expect(node.columns.size in 1..8 && blocks.size < 32)
                    val headers = ArrayList<String>()
                    val rows = ArrayList<MutableList<String>>()
                    for (entry in node.columns) {
                        val col = column(entry, chain, depth + 1)
                        if (headers.isEmpty()) repeat(col.cells.size) { rows.add(ArrayList()) }
                        expect(col.cells.size == rows.size)
                        headers.add(col.heading)
                        rows.forEachIndexed { i, row -> row.add(col.cells[i]) }
                    }
                    blocks.add(Table(headers, rows))
                }
                is Node.Ref -> walk(ref(node.name, chain), chain + node.name, depth + 1)
                is Node.Column -> throw Invalid()
            }
        }
    }
}
