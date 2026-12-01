package com.luzen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextPostTest {

    private fun clean(s: String) = TextPost.tidy(TextPost.stripFillers(s))

    @Test
    fun fillersAtPauseBoundariesAreRemoved() {
        assertEquals("今天想说的是，这个方案。", clean("嗯，今天想说的是，呃这个方案。"))
        assertEquals("好，那，就这样。", clean("好，那呃，就这样。"))
    }

    @Test
    fun fillerInsideWordIsKept() {
        // “嗯”出现在词中间时不能乱删
        assertEquals("我嗯觉得可以", clean("我嗯觉得可以"))
    }

    @Test
    fun segmentGetsSentenceEnd() {
        assertEquals("今天天气不错。", TextPost.finishSegment("今天天气不错", true))
        assertEquals("今天天气不错", TextPost.finishSegment("今天天气不错", false))
        assertEquals("已经结束了", TextPost.finishSegment("已经结束了，", false))
    }

    @Test
    fun tidyCollapsesDuplicatePunctuation() {
        assertEquals("第一点。第二点。", TextPost.tidy("第一点。。。第二点。。"))
    }

    @Test
    fun existingPunctuationIsRespected() {
        // SenseVoice 自带标点，不应再按停顿硬加一遍
        val text = "对我做了介绍，那么我想说的是，大家如果感兴趣就看一下。"
        val samples = FloatArray(16000 * 3) { 0f }
        val out = TextPost.punctuateByPauses(text, samples, 16000)
        assertTrue(out.endsWith("。"))
        assertEquals(text, out)
    }

    @Test
    fun latinSentenceIsCapitalized() {
        assertEquals("Hello world. This is fine.", TextPost.capitalizeLatin("hello world. this is fine."))
    }

    @Test
    fun `hotwords 统一英文术语写法`() {
        assertEquals("把这个 API 的 Token 换成 JWT", Hotwords.applyFix("把这个 api 的 token 换成 jwt"))
        assertEquals("用 Docker 部署 K8s 集群，配 Redis 和 Kafka", Hotwords.applyFix("用 docker 部署 k8s 集群，配 redis 和 kafka"))
        assertEquals("CI/CD 跑完就发版", Hotwords.applyFix("ci/cd 跑完就发版"))
        assertEquals("用在 Node.js 里调 gRPC", Hotwords.applyFix("用在 nodejs 里调 grpc"))
    }

    @Test
    fun `hotwords 不动普通中文和陌生英文`() {
        assertEquals("今天下午三点开会", Hotwords.applyFix("今天下午三点开会"))
        assertEquals("spec 和 sheet 不在词表里就原样保留", Hotwords.applyFix("spec 和 sheet 不在词表里就原样保留"))
    }
}
