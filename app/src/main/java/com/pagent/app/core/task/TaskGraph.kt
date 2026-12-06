package com.pagent.app.core.task

/**
 * 任务依赖图（纯逻辑，可 JVM 单测）。
 *
 * 依赖用「任务标题」表达（模型对账时容易写，也便于用户看懂），所以这里按标题建索引。
 * 找不到的依赖视为已满足——否则一个改名或删掉的前置任务会把后置任务永久卡住。
 */
object TaskGraph {

    data class Node(
        val id: Long,
        val title: String,
        val deps: List<String>,
        val status: String
    )

    const val DONE = "done"
    const val BLOCKED = "blocked"

    fun parseDeps(raw: String): List<String> =
        raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }

    /** 还没完成的依赖标题 */
    fun blockedBy(node: Node, all: List<Node>): List<String> {
        val byTitle = all.associateBy { it.title.trim() }
        return node.deps.map { it.trim() }.filter { it.isNotEmpty() }.mapNotNull { dep ->
            val target = byTitle[dep] ?: return@mapNotNull null
            if (target.status == DONE) null else dep
        }
    }

    fun ready(node: Node, all: List<Node>): Boolean = blockedBy(node, all).isEmpty()

    /** 依赖某个标题、且自身还没完成的任务 */
    fun dependentsOf(title: String, all: List<Node>): List<Node> {
        val key = title.trim()
        return all.filter { it.status != DONE && it.deps.any { d -> d.trim() == key } }
    }

    /** 现在就能跑的（依赖全满足、自身未完成、未被标记失败） */
    fun executable(all: List<Node>): List<Node> =
        all.filter { it.status != DONE && it.status != BLOCKED && ready(it, all) }

    /** 被依赖卡住的 */
    fun blocked(all: List<Node>): List<Node> =
        all.filter { it.status != DONE && !ready(it, all) }

    /** 依赖链深度，用于提示与排序；带环保护 */
    fun depth(node: Node, all: List<Node>): Int {
        val byTitle = all.associateBy { it.title.trim() }
        fun walk(n: Node, seen: Set<Long>): Int {
            if (n.id in seen) return 0
            return 1 + (n.deps.mapNotNull { byTitle[it.trim()] }.maxOfOrNull { walk(it, seen + n.id) } ?: 0)
        }
        return walk(node, emptySet())
    }

    /** 失败重试的等待时长：5 分钟起，每次翻倍，最长 1 小时 */
    fun backoffMillis(retryCount: Int): Long {
        val base = 5 * 60 * 1000L
        val factor = 1L shl retryCount.coerceIn(0, 4)
        return (base * factor).coerceAtMost(60 * 60 * 1000L)
    }
}
