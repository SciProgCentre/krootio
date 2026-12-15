package space.kscience.krootio.event

sealed class Column {
    abstract val size: Int

    class Bools(val v: BooleanArray) : Column() {
        override val size get() = v.size
    }

    class Bytes(val v: ByteArray, val unsigned: Boolean = false) : Column() {
        override val size get() = v.size
    }

    class Shorts(val v: ShortArray, val unsigned: Boolean = false) : Column() {
        override val size get() = v.size
    }

    class Ints(val v: IntArray, val unsigned: Boolean = false) : Column() {
        override val size get() = v.size
    }

    class Longs(val v: LongArray) : Column() {
        override val size get() = v.size
    }

    class Floats(val v: FloatArray) : Column() {
        override val size get() = v.size
    }

    class Doubles(val v: DoubleArray) : Column() {
        override val size get() = v.size
    }

    class Jagged(val offsets: IntArray, val content: Column) : Column() {
        override val size get() = maxOf(offsets.size - 1, 0)
    }

    /** One string per entry (TLeafC, "char*"). */
    class Strings(val v: Array<String>) : Column() {
        override val size get() = v.size
    }

    operator fun get(i: Int): Any = when (this) {
        is Bools -> v[i]
        is Bytes -> if (unsigned) v[i].toInt() and 0xFF else v[i]
        is Shorts -> if (unsigned) v[i].toInt() and 0xFFFF else v[i]
        is Ints -> if (unsigned) v[i].toLong() and 0xFFFFFFFFL else v[i]
        is Longs -> v[i]
        is Floats -> v[i]
        is Doubles -> v[i]
        is Jagged -> (offsets[i] until offsets[i + 1]).map { content[it] }
        is Strings -> v[i]
    }

    fun toDoubleArray(): DoubleArray = when (this) {
        is Bools -> DoubleArray(v.size) { if (v[it]) 1.0 else 0.0 }
        is Bytes -> DoubleArray(v.size) { (if (unsigned) v[it].toInt() and 0xFF else v[it].toInt()).toDouble() }
        is Shorts -> DoubleArray(v.size) { (if (unsigned) v[it].toInt() and 0xFFFF else v[it].toInt()).toDouble() }
        is Ints -> DoubleArray(v.size) { (if (unsigned) v[it].toLong() and 0xFFFFFFFFL else v[it].toLong()).toDouble() }
        is Longs -> DoubleArray(v.size) { v[it].toDouble() }
        is Floats -> DoubleArray(v.size) { v[it].toDouble() }
        is Doubles -> v
        is Jagged -> content.toDoubleArray()
        is Strings -> error("string column cannot be converted to doubles")
    }

    override fun toString(): String = "${this::class.simpleName}(size=$size)"

    companion object {

        fun concat(parts: List<Column>): Column {
            if (parts.isEmpty()) return Floats(FloatArray(0))
            if (parts.size == 1) return parts[0]

            val total = parts.sumOf { it.size }
            return when (val first = parts[0]) {
                is Bools -> Bools(BooleanArray(total).also { copyBools(parts, it) })
                is Bytes -> Bytes(ByteArray(total).also { copyBytes(parts, it) }, first.unsigned)
                is Shorts -> Shorts(ShortArray(total).also { copyShorts(parts, it) }, first.unsigned)
                is Ints -> Ints(IntArray(total).also { copyInts(parts, it) }, first.unsigned)
                is Longs -> Longs(LongArray(total).also { copyLongs(parts, it) })
                is Floats -> Floats(FloatArray(total).also { copyFloats(parts, it) })
                is Doubles -> Doubles(DoubleArray(total).also { copyDoubles(parts, it) })
                is Jagged -> concatJagged(parts.map { it as Jagged })
                is Strings -> Strings(parts.flatMap { (it as Strings).v.asList() }.toTypedArray())
            }
        }

        private fun copyBools(parts: List<Column>, out: BooleanArray) {
            var o = 0
            parts.forEach { val a = (it as Bools).v; a.copyInto(out, o); o += a.size }
        }

        private fun copyBytes(parts: List<Column>, out: ByteArray) {
            var o = 0
            parts.forEach { val a = (it as Bytes).v; a.copyInto(out, o); o += a.size }
        }

        private fun copyShorts(parts: List<Column>, out: ShortArray) {
            var o = 0
            parts.forEach { val a = (it as Shorts).v; a.copyInto(out, o); o += a.size }
        }

        private fun copyInts(parts: List<Column>, out: IntArray) {
            var o = 0
            parts.forEach { val a = (it as Ints).v; a.copyInto(out, o); o += a.size }
        }

        private fun copyLongs(parts: List<Column>, out: LongArray) {
            var o = 0
            parts.forEach { val a = (it as Longs).v; a.copyInto(out, o); o += a.size }
        }

        private fun copyFloats(parts: List<Column>, out: FloatArray) {
            var o = 0
            parts.forEach { val a = (it as Floats).v; a.copyInto(out, o); o += a.size }
        }

        private fun copyDoubles(parts: List<Column>, out: DoubleArray) {
            var o = 0
            parts.forEach { val a = (it as Doubles).v; a.copyInto(out, o); o += a.size }
        }

        private fun concatJagged(parts: List<Jagged>): Jagged {
            val content = concat(parts.map { it.content })
            val entries = parts.sumOf { it.size }
            val offsets = IntArray(entries + 1)
            var idx = 0
            var base = 0
            for (part in parts) {
                for (i in 0 until part.size) {
                    offsets[idx++] = base + part.offsets[i]
                }
                base += part.content.size
            }
            offsets[idx] = base
            return Jagged(offsets, content)
        }
    }
}

fun Column.slice(from: Int, to: Int): Column {
    if (from == 0 && to == size) return this
    return when (this) {
        is Column.Bools -> Column.Bools(v.copyOfRange(from, to))
        is Column.Bytes -> Column.Bytes(v.copyOfRange(from, to), unsigned)
        is Column.Shorts -> Column.Shorts(v.copyOfRange(from, to), unsigned)
        is Column.Ints -> Column.Ints(v.copyOfRange(from, to), unsigned)
        is Column.Longs -> Column.Longs(v.copyOfRange(from, to))
        is Column.Floats -> Column.Floats(v.copyOfRange(from, to))
        is Column.Doubles -> Column.Doubles(v.copyOfRange(from, to))
        is Column.Strings -> Column.Strings(v.copyOfRange(from, to))
        is Column.Jagged -> {
            val start = offsets[from]
            val end = offsets[to]
            Column.Jagged(
                IntArray(to - from + 1) { offsets[from + it] - start },
                content.slice(start, end),
            )
        }
    }
}
