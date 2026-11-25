package com.pagent.app

import com.pagent.app.core.sandbox.Sandbox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SandboxTest {
    private fun fresh(): Sandbox {
        val dir = File(System.getProperty("java.io.tmpdir") ?: "/tmp", "pa_sandbox_test")
        dir.deleteRecursively()
        dir.mkdirs()
        return Sandbox(dir)
    }

    @Test
    fun writeAndRead() {
        val sb = fresh()
        sb.write("notes/a.txt", "hello 世界")
        assertEquals("hello 世界", sb.read("notes/a.txt"))
        assertTrue(sb.list("notes").contains("a.txt"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsTraversal() {
        fresh().resolve("../../etc/passwd")
    }

    @Test
    fun blocksUnknownCommand() {
        val sb = fresh()
        assertTrue(sb.exec("rm -rf /").contains("白名单"))
        assertTrue(sb.exec("curl http://x").contains("白名单"))
    }

    @Test
    fun strictModeDisablesExec() {
        val sb = fresh()
        sb.strict = true
        assertTrue(sb.exec("ls").contains("严格模式"))
    }
}
