package com.luzen


/**
 * 热词（术语增强）。
 *
 * 只做文本侧的术语规整：英文缩写/产品名统一写法（api → API、k8s → K8s），纯字符串规则，零算力、零风险。
 * 不再改解码路径（曾经的 modified_beam_search + hotwords 在真机上会崩），中文术语靠用户词表做写法对齐。
 */
object Hotwords {

    /** 软件开发高频中文术语：用于把同音错写对齐到标准写法 */
    val ZH_TERMS = listOf(
        "微服务", "中间件", "消息队列", "分布式", "负载均衡", "灰度发布", "全链路", "埋点", "压测", "联调",
        "幂等", "限流", "熔断", "降级", "兜底", "回滚", "容灾", "高可用", "分库分表", "读写分离",
        "缓存击穿", "缓存雪崩", "缓存穿透", "接口", "鉴权", "网关", "容器", "编排", "流水线", "持续集成",
        "持续交付", "需求评审", "技术债", "重构", "单元测试", "集成测试", "回归测试", "代码评审", "主干", "发布单",
        "变更", "值班", "告警", "链路追踪", "可观测性", "序列化", "反序列化", "长连接", "心跳", "重试",
        "超时", "数据一致性", "事务", "索引", "慢查询", "分页", "游标", "白名单", "黑名单", "灰度环境",
        "线上问题", "根因", "复盘", "排期", "联调环境", "预发环境", "生产环境", "依赖", "版本回退", "热更新",
        // 产品/前端语境：用户实际说话里出现频率最高的那批
        "组件", "组件库", "前端", "后端", "页面", "字段", "接口文档", "需求文档", "用户故事",
        "开户", "登录", "校验", "结果页", "页面流程", "流程图", "原型", "交互", "验收",
        "样式", "弹窗", "白屏", "闪退", "卡顿", "加载", "刷新", "埋点上报", "版本号", "包名"
    )

    /** 英文术语：只做大小写/写法统一，写错也不会改内容 */
    val EN_TERMS = listOf(
        "API", "SDK", "JSON", "XML", "HTTP", "HTTPS", "TCP", "UDP", "DNS", "CDN",
        "URL", "URI", "JWT", "OAuth", "gRPC", "REST", "GraphQL", "SQL", "NoSQL", "Redis",
        "Kafka", "RabbitMQ", "Elasticsearch", "MySQL", "PostgreSQL", "MongoDB", "Docker", "Kubernetes", "K8s", "Nginx",
        "Linux", "Git", "GitHub", "GitLab", "Jenkins", "Grafana", "Prometheus", "Java", "Kotlin", "Python",
        "Golang", "Rust", "Swift", "Flutter", "React", "Vue", "Node.js", "TypeScript", "JavaScript", "Android",
        "iOS", "CI/CD", "DevOps", "IDEA", "Bug", "UI", "UX", "Token", "Cookie", "Session"
    )

    /** 允许多种输入写法映射到统一写法 */
    private val EN_ALIAS = mapOf(
        "ci/cd" to "CI/CD",
        "ci cd" to "CI/CD",
        "cicd" to "CI/CD",
        "k8s" to "K8s",
        "nodejs" to "Node.js",
        "node js" to "Node.js",
        "github" to "GitHub",
        "gitlab" to "GitLab",
        "grpc" to "gRPC",
        "graphql" to "GraphQL",
        "nosql" to "NoSQL",
        "restful" to "RESTful",
        "oauth" to "OAuth",
        "jwt" to "JWT",
        "api" to "API",
        "apis" to "APIs",
        "sdk" to "SDK",
        "sdks" to "SDKs",
        "ui" to "UI",
        "ux" to "UX",
        "json" to "JSON",
        "xml" to "XML",
        "http" to "HTTP",
        "https" to "HTTPS",
        "sql" to "SQL",
        "mysql" to "MySQL",
        "postgresql" to "PostgreSQL",
        "mongodb" to "MongoDB",
        "redis" to "Redis",
        "kafka" to "Kafka",
        "rabbitmq" to "RabbitMQ",
        "elasticsearch" to "Elasticsearch",
        "docker" to "Docker",
        "kubernetes" to "Kubernetes",
        "nginx" to "Nginx",
        "linux" to "Linux",
        "git" to "Git",
        "jenkins" to "Jenkins",
        "grafana" to "Grafana",
        "prometheus" to "Prometheus",
        "java" to "Java",
        "kotlin" to "Kotlin",
        "python" to "Python",
        "golang" to "Golang",
        "rust" to "Rust",
        "swift" to "Swift",
        "flutter" to "Flutter",
        "react" to "React",
        "vue" to "Vue",
        "typescript" to "TypeScript",
        "javascript" to "JavaScript",
        "android" to "Android",
        "ios" to "iOS",
        "devops" to "DevOps",
        "idea" to "IDEA",
        "bug" to "Bug",
        "token" to "Token",
        "cookie" to "Cookie",
        "session" to "Session"
    )

    private val WORD = Regex("[A-Za-z][A-Za-z0-9+#./-]*")

    /** 用户自定义热词，一行一个 */
    private fun customTerms(): List<String> =
        Prefs.customHotwords.split('\n', ',', '，')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    fun allZhTerms(): List<String> = ZH_TERMS + customTerms().filter { s -> s.any { it.code > 0x2E80 } }

    fun allEnTerms(): List<String> = EN_TERMS + customTerms().filter { s -> s.all { it.code < 128 } }

    /** 英文缩写/产品名统一写法；中文里的误听词做保守替换 */
    fun fix(text: String): String = if (Prefs.termFix) applyFix(text) else text

    /** 纯函数版本，便于单测 */
    fun applyFix(text: String): String {
        var s = text
        val canon = HashMap<String, String>()
        allEnTerms().forEach { canon[it.lowercase()] = it }
        EN_ALIAS.forEach { (k, v) -> canon.putIfAbsent(k, v) }
        s = WORD.replace(s) { m ->
            canon[m.value.lowercase()] ?: m.value
        }
        return s
    }
}
