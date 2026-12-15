package com.pagent.app.core.agent

import org.junit.Assert.assertEquals
import org.junit.Test

class IntentRouterTest {

    @Test
    fun `纯问答走轻量档`() {
        assertEquals(IntentRouter.Route.CHAT, IntentRouter.route("什么是 KV Cache？"))
        assertEquals(IntentRouter.Route.CHAT, IntentRouter.route("你好"))
        assertEquals(IntentRouter.Route.CHAT, IntentRouter.route("解释一下 prefix cache 的原理"))
    }

    @Test
    fun `带动作的走完整循环`() {
        assertEquals(IntentRouter.Route.AGENT, IntentRouter.route("帮我查一下明天北京天气"))
        assertEquals(IntentRouter.Route.AGENT, IntentRouter.route("明天早上 8 点提醒我开会"))
        assertEquals(IntentRouter.Route.AGENT, IntentRouter.route("给妈妈发短信说我晚点到"))
        assertEquals(IntentRouter.Route.AGENT, IntentRouter.route("帮我盯着这个商品降价"))
    }

    @Test
    fun `带图片或附件一律走完整循环`() {
        assertEquals(IntentRouter.Route.AGENT, IntentRouter.route("这是什么", hasImage = true))
        assertEquals(IntentRouter.Route.AGENT, IntentRouter.route("", hasAttachment = true))
    }

    @Test
    fun `长指令不会误判成闲聊`() {
        val long = "我想让你".repeat(40)
        assertEquals(IntentRouter.Route.AGENT, IntentRouter.route(long))
    }

    @Test
    fun `拿不准时选完整循环`() {
        assertEquals(IntentRouter.Route.AGENT, IntentRouter.route("明天怎么样"))
    }
}
