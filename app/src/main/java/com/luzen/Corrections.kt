package com.luzen

/**
 * 同音/异体纠正表：纯字符串替换，零算力。
 *
 * 用法：在设置页按“错字 = 正确写法”一行一条填，比如
 *   在座=在做
 *   进行=尽兴
 * 命中就整词替换（长词优先），不改动其它内容，也不会动到你说的原话。
 *
 * 内置部分只做“几乎不可能误伤”的异体/繁体统一，真正按行业纠错靠用户自己填。
 */
object Corrections {

    /** 内置：异体字/繁体字统一成简体常用写法 */
    private val BUILTIN = listOf(
        "麽" to "么",
        "麼" to "么",
        "裡" to "里",
        "妳" to "你",
        "祕" to "秘",
        "瞭" to "了",
        "臺" to "台",
        "齣" to "出",
        "説" to "说",
        "為" to "为",
        "與" to "与",
        "對" to "对",
        "開" to "开",
        "時" to "时",
        "間" to "间",
        "點" to "点"
    )

    /**
     * 内置：软件/产品行业里最常见的同音误听。
     * 只收录“错的那个写法本身不是正常词”的组合，或者用搭配限定（如“借口返回”），
     * 避免把你真想说“找借口”“组建团队”这种话改掉。
     */
    private val INDUSTRY = listOf(
        "借口返回" to "接口返回",
        "借口文档" to "接口文档",
        "登陆页" to "登录页",
        "登陆成功" to "登录成功",
        "登陆失败" to "登录失败",
        "登陆状态" to "登录状态",
        "校言" to "校验",
        "校雁" to "校验",
        "校遥" to "校验",
        "校宴" to "校验",
        "组建库" to "组件库",
        "组见库" to "组件库",
        "接囗" to "接口",
        "字道" to "字段",
        "自段" to "字段",
        "代买" to "代码",
        "需秋" to "需求",
        "排其" to "排期",
        "联掉" to "联调",
        "连调" to "联调",
        "文当" to "文档"
    )

    /** 全部内置规则，长词优先，避免“接口”先把“借口返回”吃掉一半 */
    private val BUILTIN_ALL: List<Pair<String, String>> =
        (BUILTIN + INDUSTRY).sortedByDescending { it.first.length }

    /** 内置条数，设置页用来告诉用户已经自带多少条 */
    fun builtinCount(): Int = BUILTIN_ALL.size

    /** 解析用户填的纠正表；支持 = 和 → 两种分隔 */
    fun customPairs(): List<Pair<String, String>> = parse(Prefs.customCorrections)

    /** 纯函数版本，便于单测 */
    fun parse(raw: String): List<Pair<String, String>> =
        raw
            .split('\n', '，', '；', ';')
            .map { it.trim() }
            .mapNotNull { line ->
                if (line.isEmpty()) return@mapNotNull null
                val idxEq = line.indexOf('=')
                val idxArrow = line.indexOf('→')
                val idx = when {
                    idxEq >= 0 && (idxArrow < 0 || idxEq < idxArrow) -> idxEq
                    idxArrow >= 0 -> idxArrow
                    else -> -1
                }
                if (idx <= 0 || idx >= line.length - 1) return@mapNotNull null
                val from = line.substring(0, idx).trim()
                val to = line.substring(idx + 1).trim()
                if (from.isEmpty() || to.isEmpty() || from == to) null else from to to
            }

    fun apply(text: String): String = apply(text, customPairs())

    /** 纯函数版本，便于单测 */
    fun apply(text: String, pairs: List<Pair<String, String>>): String {
        if (text.isEmpty()) return text
        var s = text
        // 内置规则也按长度降序，长搭配优先
        BUILTIN_ALL.forEach { (a, b) -> if (s.contains(a)) s = s.replace(a, b) }
        // 用户填的长词同样优先
        pairs.sortedByDescending { it.first.length }.forEach { (a, b) ->
            if (s.contains(a)) s = s.replace(a, b)
        }
        return s
    }
}
