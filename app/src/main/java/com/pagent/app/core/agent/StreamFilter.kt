package com.pagent.app.core.agent

/**
 * 流式输出过滤器。
 *
 * 模型有时不把工具调用放在 tool_calls 字段，而是在正文里直接吐
 * `{"tool":"shell","args":{...}}`，这类内容不该展示给用户。
 * 做法是始终压住末尾一小段（[TAIL] 个字符）不立即发出，检测到工具调用标记就整段丢弃，
 * 没有标记的部分照常透传，所以正文到工具 JSON 的过渡也能切干净。
 */
class StreamFilter(private val sink: (String) -> Unit) {

    private val hold = StringBuilder()
    private var dropping = false

    private companion object {
        /** 压住的尾巴长度，够覆盖被拆到两块的标记 */
        const val TAIL = 24
        val MARKS = listOf("{\"tool\"", "{ \"tool\"", "{\"function\"", "{\"action\"", "<tool", "```")
    }

    fun feed(piece: String) {
        if (piece.isEmpty() || dropping) return
        hold.append(piece)
        val s = hold.toString()
        val hit = firstMark(s)
        if (hit >= 0) {
            if (hit > 0) sink(s.substring(0, hit).trimEnd())
            hold.setLength(0)
            dropping = true
            return
        }
        if (hold.length > TAIL) {
            val cut = hold.length - TAIL
            val out = hold.substring(0, cut)
            hold.delete(0, cut)
            if (out.isNotEmpty()) sink(out)
        }
    }

    /** 结束时把压住的尾巴吐出去（工具调用已整段丢弃） */
    fun finish() {
        if (dropping) return
        val out = hold.toString()
        hold.setLength(0)
        dropping = true
        if (out.isNotBlank()) sink(out)
    }

    private fun firstMark(s: String): Int =
        MARKS.map { s.indexOf(it) }.filter { it >= 0 }.minOrNull() ?: -1
}
