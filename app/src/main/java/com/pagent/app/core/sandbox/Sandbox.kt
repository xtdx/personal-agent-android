package com.pagent.app.core.sandbox

import java.io.File
import java.util.concurrent.TimeUnit

class Sandbox(baseDir: File, var strict: Boolean = false) {
    val workDir: File = File(baseDir, "sandbox").apply { mkdirs() }

    private val allowed = setOf("ls", "cat", "pwd", "mkdir", "touch", "echo", "date", "wc", "head", "tail", "grep", "cp", "mv", "du", "find")

    fun resolve(path: String): File {
        val f = File(workDir, path)
        val canonical = f.canonicalFile
        require(canonical.path.startsWith(workDir.canonicalFile.path)) { "路径越界：$path" }
        return canonical
    }

    fun read(path: String, max: Int = 6000): String {
        val f = resolve(path)
        if (!f.exists()) return "文件不存在：$path"
        val text = f.readText()
        return if (text.length > max) text.take(max) + "\n...(已截断)" else text
    }

    fun write(path: String, content: String): String {
        val f = resolve(path)
        f.parentFile?.mkdirs()
        f.writeText(content)
        return "已写入 ${f.relativeTo(workDir).path}（${content.length} 字符）"
    }

    fun list(path: String = "."): String {
        val f = resolve(path)
        if (!f.exists()) return "目录不存在：$path"
        return f.listFiles()?.joinToString("\n") { (if (it.isDirectory) "[D] " else "[F] ") + it.name + if (it.isFile) " (${it.length()}B)" else "" }.orEmpty()
    }

    fun exec(cmd: String): String {
        if (strict) return "沙箱处于严格模式，命令执行已关闭"
        val first = cmd.trim().split(Regex("\\s+")).firstOrNull().orEmpty()
        if (first.isEmpty()) return "空命令"
        if (first !in allowed) return "命令不在白名单：$first"
        if (cmd.contains("..")) return "禁止使用上级路径"
        return try {
            val p = ProcessBuilder("/system/bin/sh", "-c", cmd)
                .directory(workDir)
                .redirectErrorStream(true)
                .start()
            val done = p.waitFor(15, TimeUnit.SECONDS)
            if (!done) { p.destroyForcibly(); return "执行超时（15s）" }
            val out = p.inputStream.bufferedReader().readText()
            if (out.length > 4000) out.take(4000) + "\n...(已截断)" else out.ifBlank { "（无输出，退出码 ${p.exitValue()}）" }
        } catch (e: Exception) {
            "执行失败：${e.message}"
        }
    }
}
