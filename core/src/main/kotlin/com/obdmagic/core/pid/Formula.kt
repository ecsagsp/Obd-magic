package com.obdmagic.core.pid

/**
 * Tiny expression language for converting response bytes to values.
 *
 * Variables: A, B, C, ... = data bytes after the echoed request (A = first data byte).
 * Operators: + - * / % & | << >> and parentheses; numbers may be decimal or 0x-hex.
 * Functions: bit(x, n)    -> 1 if bit n of x is set
 *            s8(x)        -> signed 8-bit
 *            s16(hi, lo)  -> signed 16-bit
 *            u16(hi, lo)  -> unsigned 16-bit
 *            u32(a,b,c,d) -> unsigned 32-bit
 *            min/max/abs
 *
 * Examples: "(A*256+B)/4" (RPM), "u16(B,C)/10-40" (DPF temperature), "bit(B,0)" (regen active).
 */
class Formula private constructor(private val root: Node, val source: String) {

    fun evaluate(bytes: ByteArray): Double = root.eval(bytes)

    /** Largest byte index referenced (A=0), used to detect short responses. */
    val maxByteIndex: Int = root.maxIndex()

    companion object {
        fun compile(source: String): Formula = Formula(Parser(source).parseAll(), source)

        fun validate(source: String): String? = try {
            compile(source); null
        } catch (e: IllegalArgumentException) {
            e.message
        }
    }

    private sealed interface Node {
        fun eval(b: ByteArray): Double
        fun maxIndex(): Int
    }

    private class Num(val v: Double) : Node {
        override fun eval(b: ByteArray) = v
        override fun maxIndex() = -1
    }

    private class Var(val index: Int) : Node {
        override fun eval(b: ByteArray): Double {
            if (index >= b.size) throw ShortResponseException(index, b.size)
            return (b[index].toInt() and 0xFF).toDouble()
        }
        override fun maxIndex() = index
    }

    private class Unary(val op: Char, val a: Node) : Node {
        override fun eval(b: ByteArray) = if (op == '-') -a.eval(b) else a.eval(b)
        override fun maxIndex() = a.maxIndex()
    }

    private class Bin(val op: String, val a: Node, val c: Node) : Node {
        override fun eval(b: ByteArray): Double {
            val x = a.eval(b); val y = c.eval(b)
            return when (op) {
                "+" -> x + y
                "-" -> x - y
                "*" -> x * y
                "/" -> if (y == 0.0) Double.NaN else x / y
                "%" -> x % y
                "&" -> (x.toLong() and y.toLong()).toDouble()
                "|" -> (x.toLong() or y.toLong()).toDouble()
                "<<" -> (x.toLong() shl y.toInt()).toDouble()
                ">>" -> (x.toLong() shr y.toInt()).toDouble()
                else -> error("op $op")
            }
        }
        override fun maxIndex() = maxOf(a.maxIndex(), c.maxIndex())
    }

    private class Call(val name: String, val args: List<Node>) : Node {
        override fun eval(b: ByteArray): Double {
            val v = args.map { it.eval(b) }
            return when (name) {
                "bit" -> if ((v[0].toLong() shr v[1].toInt()) and 1L == 1L) 1.0 else 0.0
                "s8" -> v[0].toInt().toByte().toDouble()
                "s16" -> ((v[0].toInt() shl 8) or v[1].toInt()).toShort().toDouble()
                "u16" -> ((v[0].toLong() shl 8) or v[1].toLong()).toDouble()
                "u32" -> ((v[0].toLong() shl 24) or (v[1].toLong() shl 16) or (v[2].toLong() shl 8) or v[3].toLong()).toDouble()
                "min" -> v.min()
                "max" -> v.max()
                "abs" -> kotlin.math.abs(v[0])
                else -> error("fn $name")
            }
        }
        override fun maxIndex() = args.maxOfOrNull { it.maxIndex() } ?: -1
    }

    private class Parser(val s: String) {
        var p = 0
        private val arity = mapOf("bit" to 2, "s8" to 1, "s16" to 2, "u16" to 2, "u32" to 4, "abs" to 1)

        fun parseAll(): Node {
            if (s.isBlank()) throw IllegalArgumentException("Formula is empty")
            val n = parseOr()
            skipWs()
            if (p != s.length) throw IllegalArgumentException("Unexpected '${s[p]}' at position ${p + 1}")
            return n
        }

        private fun skipWs() { while (p < s.length && s[p].isWhitespace()) p++ }
        private fun peek(tok: String): Boolean { skipWs(); return s.startsWith(tok, p) }
        private fun eat(tok: String): Boolean = if (peek(tok)) { p += tok.length; true } else false

        private fun parseOr(): Node {
            var n = parseAnd()
            while (eat("|")) n = Bin("|", n, parseAnd())
            return n
        }

        private fun parseAnd(): Node {
            var n = parseShift()
            while (eat("&")) n = Bin("&", n, parseShift())
            return n
        }

        private fun parseShift(): Node {
            var n = parseAdd()
            while (true) n = when {
                eat("<<") -> Bin("<<", n, parseAdd())
                eat(">>") -> Bin(">>", n, parseAdd())
                else -> return n
            }
        }

        private fun parseAdd(): Node {
            var n = parseMul()
            while (true) n = when {
                eat("+") -> Bin("+", n, parseMul())
                eat("-") -> Bin("-", n, parseMul())
                else -> return n
            }
        }

        private fun parseMul(): Node {
            var n = parseUnary()
            while (true) n = when {
                eat("*") -> Bin("*", n, parseUnary())
                eat("/") -> Bin("/", n, parseUnary())
                eat("%") -> Bin("%", n, parseUnary())
                else -> return n
            }
        }

        private fun parseUnary(): Node = when {
            eat("-") -> Unary('-', parseUnary())
            eat("+") -> parseUnary()
            else -> parsePrimary()
        }

        private fun parsePrimary(): Node {
            skipWs()
            if (p >= s.length) throw IllegalArgumentException("Unexpected end of formula")
            val c = s[p]
            if (c == '(') {
                p++
                val n = parseOr()
                if (!eat(")")) throw IllegalArgumentException("Missing ')'")
                return n
            }
            if (c.isDigit() || c == '.') {
                if (s.startsWith("0x", p) || s.startsWith("0X", p)) {
                    val start = p + 2; p = start
                    while (p < s.length && s[p].isLetterOrDigit()) p++
                    return Num(s.substring(start, p).toLongOrNull(16)?.toDouble()
                        ?: throw IllegalArgumentException("Bad hex number"))
                }
                val start = p
                while (p < s.length && (s[p].isDigit() || s[p] == '.')) p++
                return Num(s.substring(start, p).toDoubleOrNull() ?: throw IllegalArgumentException("Bad number"))
            }
            if (c.isLetter()) {
                val start = p
                while (p < s.length && s[p].isLetterOrDigit()) p++
                val name = s.substring(start, p)
                if (eat("(")) {
                    val fn = name.lowercase()
                    val args = mutableListOf<Node>()
                    if (!eat(")")) {
                        do { args += parseOr() } while (eat(","))
                        if (!eat(")")) throw IllegalArgumentException("Missing ')' after $fn arguments")
                    }
                    val expected = arity[fn]
                    if (fn !in arity && fn != "min" && fn != "max") throw IllegalArgumentException("Unknown function '$name'")
                    if (expected != null && args.size != expected) throw IllegalArgumentException("$fn() takes $expected argument(s)")
                    if ((fn == "min" || fn == "max") && args.isEmpty()) throw IllegalArgumentException("$fn() needs arguments")
                    return Call(fn, args)
                }
                if (name.length == 1 && name[0].uppercaseChar() in 'A'..'Z') return Var(name[0].uppercaseChar() - 'A')
                throw IllegalArgumentException("Unknown variable '$name' (use A, B, C …)")
            }
            throw IllegalArgumentException("Unexpected '$c' at position ${p + 1}")
        }
    }
}

class ShortResponseException(val index: Int, val size: Int) :
    RuntimeException("Response too short: byte ${'A' + index} requested, only $size data byte(s)")
