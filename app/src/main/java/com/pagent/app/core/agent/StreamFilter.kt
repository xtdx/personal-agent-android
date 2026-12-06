package com.pagent.app.core.agent

/**
 * 流式输出过滤器：把增量文本转给 UI，但先判断这一段是不是工具调用 JSON。
 *
 * 模型可能边流边吐 `{"tool":"web_search","args":{...}}`，这种内容不该展示给用户。
 * 做法是攒到一定长度（或遇到明显非工具特征）再决定是否放行，之后逐字透传。
 */
class StreamFilter(private val sink: (String) -> Unit) {

    private val buf = StringBuilder()
    private var decided = false
    /** 判定为工具调用后，后续增量全部丢弃，不再透传 */
    private var dropping = false

    fun feed(piece: String) {
        if (decided) {
            if (!dropping) sink(piece)
            return
        }
        buf.append(piece)
        val probe = buf.toString().trimStart()
        if (probe.isEmpty()) return
        // 一望即知的工具调用开头，直接判为工具噪声
        if (probe.startsWith("{") || probe.startsWith("<") || probe.startsWith("```")) {
            decided = true
            dropping = true
            buf.setLength(0)
            return
        }
        // 攒够长度且不是工具格式，放行已攒内容
        if (buf.length >= 16) {
            decided = true
            val out = buf.toString()
            buf.setLength(0)
            sink(out)
        }
    }

    /** 结束时把还没放行的短文本吐出去（长句工具调用已在 feed 里被判掉） */
    fun finish() {
        if (dropping) return
        if (!decided) {
            val out = buf.toString()
            buf.setLength(0)
            val t = out.trimStart()
            if (out.isNotBlank() && !t.startsWith("{") && !t.startsWith("<")) sink(out)
            decided = true
        }
    }
}
