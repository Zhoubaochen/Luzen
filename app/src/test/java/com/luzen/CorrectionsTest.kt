package com.luzen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 同音纠正表：纯文本替换，不能误伤，也不能把长词切碎 */
class CorrectionsTest {

    @Test
    fun builtinFixesVariantChars() {
        assertEquals("么", Corrections.apply("麽", emptyList()))
        assertEquals("台里", Corrections.apply("臺裡", emptyList()))
        assertEquals("你", Corrections.apply("妳", emptyList()))
    }

    @Test
    fun customPairsApplied() {
        val pairs = listOf("在座" to "在做", "尽兴" to "进行")
        assertEquals("我在做汇报", Corrections.apply("我在座汇报", pairs))
        assertEquals("开始进行", Corrections.apply("开始尽兴", pairs))
    }

    @Test
    fun longerWordWinsFirst() {
        // “接口文档”先整体替换，剩下单独的“接口”再按规则走
        val pairs = listOf("接口" to "API", "接口文档" to "API 文档")
        assertEquals("API 文档写完了", Corrections.apply("接口文档写完了", pairs))
        assertEquals("API写完了", Corrections.apply("接口写完了", pairs))
    }

    @Test
    fun untouchedTextStaysSame() {
        val text = "今天下午三点评审需求"
        assertEquals(text, Corrections.apply(text, listOf("在座" to "在做")))
    }

    @Test
    fun industryPairsWork() {
        // 只改搭配，不改单独的“登陆”——“登陆海岸”是真话
        assertEquals("登录页面上点登陆", Corrections.apply("登陆页面上点登陆", emptyList()))
        assertEquals("这个接口返回的字段", Corrections.apply("这个借口返回的字道", emptyList()))
        assertEquals("校验通过", Corrections.apply("校言通过", emptyList()))
        assertEquals("组件库", Corrections.apply("组建库", emptyList()))
    }

    @Test
    fun industryPairsDoNotDamageNormalWords() {
        // “找借口”“组建团队”是真话，不能改
        assertEquals("我找了个借口", Corrections.apply("我找了个借口", emptyList()))
        assertEquals("组建团队", Corrections.apply("组建团队", emptyList()))
    }

    @Test
    fun parseIgnoresInvalidLines() {
        val pairs = Corrections.parse("在座=在做\n尽兴→进行\n\n没有分隔符的一行\n=空左\n右空=\n")
        assertEquals(2, pairs.size)
        assertTrue(pairs.any { it.first == "在座" && it.second == "在做" })
        assertTrue(pairs.any { it.first == "尽兴" && it.second == "进行" })
    }
}
