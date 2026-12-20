package com.chisha.data

/** 菜单上解析出来的一条：菜名 + 可选的标价（元） */
data class MenuItem(val name: String, val price: Int? = null)

/**
 * 把 OCR 出来的整段文字切成菜名。
 *
 * 实测 OCR 的脾气（别照直觉改）：
 *  - 菜名和价格常常分成两行：「红烧肉」/「·48」；
 *  - ¥ 会被认成「·」「•」，甚至直接吞掉；
 *  - 分类标题会带着装饰线一起出来：「一热菜一」「—— 凉菜 ——」；
 *  - 店名在第一行，还常常被认成一道菜。
 * 所以规则是：先认「纯价格行」并回填给上一行，再认「菜名 + 行尾价格」，剩下的当菜名。
 */
object MenuParser {

    private val CATEGORY = listOf(
        "热菜", "凉菜", "冷菜", "凉拼", "主食", "汤类", "汤品", "汤羹", "酒水", "饮品", "饮料",
        "甜点", "甜品", "小吃", "烧烤", "火锅", "套餐", "家常", "特色", "推荐", "招牌", "新品",
        "素菜", "荤菜", "海鲜", "面食", "副食", "卤味", "蒸菜", "炖菜", "炒菜", "煲仔", "特价",
    )

    private val JUNK = listOf(
        "电话", "地址", "营业", "微信", "扫码", "wifi", "免费", "停车", "关注", "订餐",
        "外卖", "人均", "元/位", "温馨提示", "温馨提示", "本店", "版权", "欢迎光临", "订座",
    )

    private val PREFIX = listOf("招牌", "特色", "推荐", "热销", "必点", "人气", "新推", "自家")

    private val STORE_TAIL = listOf(
        "菜馆", "饭店", "餐厅", "酒楼", "餐馆", "食府", "小馆", "食堂", "厨房", "面馆",
        "茶馆", "大排档", "料理", "屋", "馆", "店", "楼", "轩", "园", "居", "庄", "坊",
    )

    /** 装饰符号 + 数字，就是一行价格 */
    private val PRICE_ONLY = Regex("^[^\\d]{0,4}(\\d{1,4})(?:\\.(\\d{1,2}))?\\s*元?$")
    /** 「红烧肉 ¥48」「红烧肉 …… 48」：有 ¥ 或点线/多空格打头才敢切 */
    private val PRICE_TAIL = Regex("^(.*?)\\s*(?:[¥￥]|[·•.\\-—…_]{2,}|\\s{2,})\\s*(\\d{1,4})(?:\\.\\d{1,2})?\\s*元?$")
    /** 「红烧肉 48」只有一个空格，靠「菜名以汉字结尾 + 价格在合理区间」兜住 */
    private val PRICE_TAIL_LOOSE = Regex("^(.*?)\\s*(\\d{1,4})\\s*元?$")
    /** 「红烧肉48元」这种带「元」的，直接切 */
    private val PRICE_TAIL_YUAN = Regex("^(.*\\D)\\s*(\\d{1,4})\\s*元$")
    private val LEADING_NO = Regex("^\\d{1,2}\\s*[.、)）]\\s*")
    private val TAIL_PAREN = Regex("[\\[（(][^\\]）)]{0,8}[\\]）)]\\s*$")

    fun parse(raw: String): List<MenuItem> {
        val out = LinkedHashMap<String, MenuItem>()
        var pending: String? = null

        for (line in raw.split('\n')) {
            val text = line.trim().replace('\u3000', ' ').replace('\t', ' ')
            if (text.isEmpty()) continue

            // 1) 纯价格行：回填给上一行菜名
            val lonePrice = lonePrice(text)
            if (lonePrice != null) {
                val p = pending
                if (p != null) {
                    put(out, MenuItem(p, lonePrice))
                    pending = null
                }
                continue
            }

            // 2) 菜名后面直接跟着价格
            val (head, tailPrice) = splitTailPrice(text)
            val name = cleanName(head)
            if (name == null) {
                // 不是菜名（分类/店名/说明），先把挂着的那条落盘
                pending?.let { put(out, MenuItem(it, null)); pending = null }
                continue
            }
            pending?.let { put(out, MenuItem(it, null)); pending = null }
            if (tailPrice != null) put(out, MenuItem(name, tailPrice)) else pending = name
        }
        pending?.let { put(out, MenuItem(it, null)) }
        return out.values.toList()
    }

    /** 菜单价 → 菜库里的 1~3 档（用来画价格分量，不影响显示真实价） */
    fun levelOfPrice(price: Int): Int = when {
        price <= 28 -> 1
        price <= 68 -> 2
        else -> 3
    }

    private fun put(map: MutableMap<String, MenuItem>, item: MenuItem) {
        val old = map[item.name]
        if (old == null) {
            map[item.name] = item
        } else if (old.price == null && item.price != null) {
            map[item.name] = item
        }
    }

    private fun lonePrice(line: String): Int? {
        // 带汉字的行一律不是纯价格（「一热菜一」里有汉字）
        if (line.any { it.code in 0x4E00..0x9FFF }) return null
        if (line.any { it.code in 0x3400..0x4DBF }) return null
        val m = PRICE_ONLY.find(line.replace(" ", "")) ?: return null
        val v = m.groupValues[1].toIntOrNull() ?: return null
        return v.takeIf { it in 1..999 }
    }

    private fun splitTailPrice(line: String): Pair<String, Int?> {
        // 模型（魔搭那条）会按「菜名|38」的约定输出：竖线就是明确的分隔，先认它
        if (line.contains('|') || line.contains('｜')) {
            val parts = line.split('|', '｜')
            val name = parts[0].trim()
            val price = parts.getOrNull(1)?.let { p ->
                Regex("\\d{1,4}").find(p)?.value?.toIntOrNull()
            }?.takeIf { it in 1..999 }
            if (cjkCount(name) >= 2) return name to price
        }
        PRICE_TAIL_YUAN.find(line)?.let { m ->
            val name = m.groupValues[1].trim()
            val price = m.groupValues[2].toIntOrNull()
            if (price != null && cjkCount(name) >= 2) return name to price
        }
        PRICE_TAIL.find(line)?.let { m ->
            val name = m.groupValues[1].trim()
            val price = m.groupValues[2].toIntOrNull()
            if (price != null && cjkCount(name) >= 2) return name to price
        }
        // 只有一个空格的「红烧肉 48」：菜名得是汉字收尾，价格也不能离谱
        PRICE_TAIL_LOOSE.find(line)?.let { m ->
            val name = m.groupValues[1].trim()
            val price = m.groupValues[2].toIntOrNull()
            val nameEndsCjk = name.isNotEmpty() && cjkCount(name.last().toString()) == 1
            if (price != null && price in 6..399 && cjkCount(name) >= 2 && nameEndsCjk) return name to price
        }
        return line to null
    }

    private fun cleanName(raw: String): String? {
        var s = raw.trim()
        s = s.trim('·', '•', '.', ',', '，', '、', '-', '—', '_', '…', ' ', '|')
        s = s.replace(LEADING_NO, "")
        s = s.replace(Regex("^[\\[（(]\\s*[\\d一二三四五六七八九十]{1,2}\\s*[\\]）)]\\s*"), "")
        s = s.replace(TAIL_PAREN, "")
        for (k in PREFIX) s = s.removePrefix(k).removePrefix("的")
        s = s.trim('·', '•', '.', ',', '，', '、', '-', '—', '_', ' ', '|')
        if (s.isEmpty()) return null

        val flat = s.replace(" ", "")
        if (flat.length !in 2..16) return null
        if (cjkCount(flat) < 2) return null
        if (flat.any { it.isDigit() }) return null
        if (JUNK.any { flat.contains(it, true) }) return null
        if (CATEGORY.any { flat.contains(it) } && flat.length <= 6) return null
        if (STORE_TAIL.any { flat.endsWith(it) }) return null
        // 「4 人餐」「两人份」这种规格行
        if (Regex("^[0-9一二三四五六七八九十两]+人").containsMatchIn(flat)) return null
        return s
    }

    private fun cjkCount(s: String): Int = s.count { it.code in 0x4E00..0x9FFF || it.code in 0x3400..0x4DBF }
}
