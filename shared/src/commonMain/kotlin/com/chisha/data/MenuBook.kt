package com.chisha.data

import com.chisha.core.PlatformStore
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 菜单上的一道菜：名字 + 菜单价 + 自己的备注 + 参不参与转 */
@Serializable
data class MenuDish(
    val name: String,
    val price: Int? = null,
    val note: String = "",
    /** 转这桌时算不算它；默认算 */
    val picked: Boolean = true,
)

/** 一份拍下来的菜单，像菜单本里的一页 */
@Serializable
data class MenuCard(
    val id: String,
    val title: String,
    val note: String = "",
    /** 拍下这天的日期键，形如 2026-12-20，卡片上直接读 */
    val day: String = "",
    val createdAt: Long = 0L,
    val items: List<MenuDish> = emptyList(),
) {
    val count: Int get() = items.size
    val pickedCount: Int get() = items.count { it.picked }

    /** 有价钱的才参与合计，免得被一堆「时价」拉低 */
    val totalPrice: Int? get() = items.mapNotNull { it.price }.takeIf { it.isNotEmpty() }?.sum()

    /** 每道有价菜的平均价，卡片上给个「人均感」 */
    val avgPrice: Int? get() = items.mapNotNull { it.price }.takeIf { it.isNotEmpty() }?.average()?.toInt()

    val priceText: String
        get() = when {
            totalPrice == null -> ""
            count > 0 && items.count { it.price != null } < count -> "合计 ¥$totalPrice 起"
            else -> "合计 ¥$totalPrice"
        }
}

/**
 * 菜单本：拍过的菜单都存这儿，默认全留在本地（menus.json），不进菜库也能单独转。
 */
object MenuBook {
    private const val KEY = "menus.json"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private var cached: MutableList<MenuCard>? = null

    fun all(): List<MenuCard> {
        cached?.let { return it.toList() }
        val loaded = runCatching {
            PlatformStore.read(KEY)?.takeIf { it.isNotBlank() }
                ?.let { json.decodeFromString<List<MenuCard>>(it) }
        }.getOrNull().orEmpty().toMutableList()
        cached = loaded
        return loaded.toList()
    }

    fun get(id: String): MenuCard? = all().firstOrNull { it.id == id }

    private fun flush() {
        val list = cached ?: return
        PlatformStore.write(KEY, json.encodeToString(list.toList()))
    }

    fun add(card: MenuCard) {
        val list = (cached ?: all().toMutableList().also { cached = it })
        list.add(0, card)
        flush()
    }

    fun update(card: MenuCard) {
        val list = (cached ?: all().toMutableList().also { cached = it })
        val i = list.indexOfFirst { it.id == card.id }
        if (i >= 0) list[i] = card else list.add(0, card)
        flush()
    }

    fun remove(id: String) {
        val list = (cached ?: all().toMutableList().also { cached = it })
        list.removeAll { it.id == id }
        flush()
    }

    fun newId(): String = "m" + PlatformStore.nowMillis().toString(36) + (100..999).random()

    /** 2026-12-20 → 12月20日，卡片和默认标题都用这个说法 */
    fun dayLabel(day: String): String {
        val parts = day.split('-')
        if (parts.size < 3) return day
        val m = parts[1].trimStart('0').ifBlank { "0" }
        val d = parts[2].trimStart('0').ifBlank { "0" }
        return "${m}月${d}日"
    }

    /** 没改名时的默认标题，用户随时可以改 */
    fun defaultTitle(day: String, n: Int): String =
        "${dayLabel(day)}拍的菜单 · $n 道"
}

/** 落盘前归一：标题空了自动补默认标题，日期空了补今天（菜名不动，免得清空重写时被吃掉） */
fun normalizeCard(card: MenuCard): MenuCard {
    val day = card.day.ifBlank { PlatformStore.todayKey() }
    return card.copy(
        day = day,
        title = card.title.ifBlank { MenuBook.defaultTitle(day, card.items.size) },
    )
}

/**
 * 合并两份菜单（分两页拍的）：同名菜只留一条，缺的价和备注从另一份补上，其余照搬。
 */
fun mergeCards(target: MenuCard, src: MenuCard): MenuCard {
    val map = LinkedHashMap<String, MenuDish>()
    target.items.forEach { map[it.name.trim()] = it }
    src.items.forEach { s ->
        val key = s.name.trim()
        if (key.isNotEmpty()) {
            val old = map[key]
            map[key] = if (old == null) {
                s
            } else {
                old.copy(
                    note = old.note.ifBlank { s.note },
                    price = old.price ?: s.price,
                    picked = old.picked || s.picked,
                )
            }
        }
    }
    return target.copy(items = map.values.toList())
}

/**
 * 把菜单上的菜搬进菜库：只认菜名和价，其余（餐段、菜系、食材、做法）交给 DishAuto 补齐，
 * 已经在库里的只把菜单价补上，不重复建。返回真正进了菜库的道数。
 */
suspend fun importMenuDishes(items: List<MenuDish>): Int {
    val repo = ChishaRepo.instance
    val chosen = items.filter { it.name.isNotBlank() }
    if (chosen.isEmpty()) return 0
    chosen.forEach { item ->
        val name = item.name.trim()
        val draft = DishAuto.draft(name)
        val old = repo.dishes.firstOrNull { it.name == name }
        if (old != null) {
            repo.upsert(
                old.copy(
                    enabled = true,
                    menuPrice = item.price ?: old.menuPrice,
                    priceLevel = item.price?.let { MenuParser.levelOfPrice(it) } ?: old.priceLevel,
                    note = item.note.ifBlank { old.note },
                )
            )
        } else {
            repo.newDish(
                name = name,
                slots = draft.slots,
                cuisine = draft.cuisine,
                tags = draft.tags,
                imageKey = draft.imageKey,
                imageUri = null,
                priceLevel = item.price?.let { MenuParser.levelOfPrice(it) } ?: draft.priceLevel,
                spicy = draft.spicy,
                weight = 1f,
                note = item.note,
                ingredients = draft.ingredients,
                steps = draft.steps,
                menuPrice = item.price,
            )
        }
    }
    // 配图丢后台一张张补，不挡着用户马上转
    chosen.map { it.name.trim() }.chunked(3).forEach { group ->
        group.forEach { n ->
            val url = DishPhoto.cached(n) ?: runCatching { DishPhoto.resolve(n) }.getOrNull()
            if (url != null) repo.attachPhoto(n, url)
        }
        delay(400)
    }
    return chosen.size
}
