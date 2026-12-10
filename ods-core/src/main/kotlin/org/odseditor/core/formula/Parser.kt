package org.odseditor.core.formula

/** Parsed formula. */
sealed class Node {
    data class Num(val v: Double) : Node()
    data class Str(val s: String) : Node()
    data class Err(val code: String) : Node()
    data class Ref(val ref: RefData) : Node()
    data class Name(val name: String) : Node()
    data class Call(val name: String, val args: List<Node>) : Node()
    data class Unary(val op: String, val e: Node) : Node()
    data class Percent(val e: Node) : Node()
    data class Binary(val op: String, val l: Node, val r: Node) : Node()
    /** An argument left empty, as in ROUND(A1;). */
    object Missing : Node()
}

/**
 * Precedence, loosest first: comparison, &, + -, * /, ^, unary minus, %.
 * Like LibreOffice and Excel, -2^2 is 4.
 */
class Parser(private val tokens: List<Token>) {
    private var i = 0

    fun parseAll(): Node {
        if (tokens.isEmpty()) throw FormulaException("The formula is empty")
        val n = comparison()
        if (i < tokens.size) throw FormulaException("Unexpected ${describe(tokens[i])}")
        return n
    }

    private fun peek(): Token? = tokens.getOrNull(i)
    private fun isOp(vararg ops: String): String? {
        val t = peek()
        return if (t is Token.Op && t.op in ops) t.op else null
    }

    private fun comparison(): Node {
        var l = concat()
        while (true) {
            val op = isOp("=", "<>", "<", ">", "<=", ">=") ?: return l
            i++
            l = Node.Binary(op, l, concat())
        }
    }

    private fun concat(): Node {
        var l = additive()
        while (isOp("&") != null) { i++; l = Node.Binary("&", l, additive()) }
        return l
    }

    private fun additive(): Node {
        var l = multiplicative()
        while (true) {
            val op = isOp("+", "-") ?: return l
            i++
            l = Node.Binary(op, l, multiplicative())
        }
    }

    private fun multiplicative(): Node {
        var l = power()
        while (true) {
            val op = isOp("*", "/") ?: return l
            i++
            l = Node.Binary(op, l, power())
        }
    }

    private fun power(): Node {
        var l = unary()
        while (isOp("^") != null) { i++; l = Node.Binary("^", l, unary()) }
        return l
    }

    private fun unary(): Node {
        val op = isOp("-", "+")
        if (op != null) { i++; return Node.Unary(op, unary()) }
        return postfix()
    }

    private fun postfix(): Node {
        var n = primary()
        while (isOp("%") != null) { i++; n = Node.Percent(n) }
        return n
    }

    private fun primary(): Node {
        val t = peek() ?: throw FormulaException("The formula ends too early")
        i++
        return when (t) {
            is Token.Num -> Node.Num(t.v)
            is Token.Str -> Node.Str(t.s)
            is Token.Err -> Node.Err(t.code)
            is Token.Ref -> Node.Ref(t.ref)
            is Token.Name -> when (t.name.uppercase()) {
                "TRUE" -> Node.Call("TRUE", emptyList())
                "FALSE" -> Node.Call("FALSE", emptyList())
                else -> Node.Name(t.name)
            }
            is Token.Func -> {
                val args = ArrayList<Node>()
                if (peek() == Token.RParen) { i++; return Node.Call(Syntax.plainFunctionName(t.name), args) }
                while (true) {
                    val p = peek()
                    if (p == Token.Sep || p == Token.RParen) args.add(Node.Missing) else args.add(comparison())
                    when (peek()) {
                        Token.Sep -> i++
                        Token.RParen -> { i++; break }
                        null -> throw FormulaException("Missing ) after ${t.name}(")
                        else -> throw FormulaException("Unexpected ${describe(peek()!!)} in ${t.name}(")
                    }
                }
                Node.Call(Syntax.plainFunctionName(t.name), args)
            }
            Token.LParen -> {
                val n = comparison()
                if (peek() != Token.RParen) throw FormulaException("Missing )")
                i++
                n
            }
            else -> throw FormulaException("Unexpected ${describe(t)}")
        }
    }

    private fun describe(t: Token): String = when (t) {
        is Token.Op -> "'${t.op}'"
        Token.RParen -> "')'"
        Token.LParen -> "'('"
        Token.Sep -> "','"
        else -> t.toString()
    }
}
