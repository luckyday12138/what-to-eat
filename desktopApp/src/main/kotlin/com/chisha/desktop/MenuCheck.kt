package com.chisha.desktop

import com.chisha.core.prepareOcrImage
import com.chisha.data.Dish
import com.chisha.data.MenuOcr
import com.chisha.data.MenuParser
import com.chisha.data.OcrKeys
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * 菜单识菜自检：真走一遍「读图 → 压缩 → 云端识别 → 切词」，
 * 把菜名和价格逐条打出来，顺便验一下不可用 key 时的兜底。
 */
fun runMenuCheck(path: String) {
    val file = File(path)
    println("== 菜单识别自检 ==")
    println("图片: ${file.absolutePath}  存在=${file.exists()}  大小=${file.length()}")
    if (!file.exists()) {
        println("MENU-CHECK FAIL 图片不存在")
        return
    }

    println("当前服务: ${MenuOcr.activeLabel()}")
    val bytes = prepareOcrImage("file://" + file.absolutePath.replace('\\', '/'))
    println("压缩后: ${bytes?.size ?: 0} 字节")
    if (bytes == null) {
        println("MENU-CHECK FAIL 读图失败")
        return
    }

    val started = System.currentTimeMillis()
    val outcome = runCatching { runBlocking { MenuOcr.recognize(bytes) } }
    outcome.onFailure {
        println("MENU-CHECK FAIL 识别异常: ${it.message}")
        return
    }
    val o = outcome.getOrThrow()
    println("服务=${o.provider} 耗时=${System.currentTimeMillis() - started}ms 字数=${o.text.length}")
    println("--- 原始文字 ---")
    println(o.text)

    val items = MenuParser.parse(o.text)
    println("--- 切出 ${items.size} 道 ---")
    items.forEach { println("  ${it.name}  ${it.price?.let { p -> "¥$p" } ?: "无价"}") }

    // key 填错时必须干净失败、并自动落到下一个通道，不能卡住整个导入流程
    val saved = MenuOcr.keys()
    MenuOcr.saveKeys(OcrKeys(tencentId = "bad", tencentSecret = "bad"))
    val bad = runCatching { runBlocking { MenuOcr.recognize(bytes) } }
    println("坏 key 表现: " + (bad.exceptionOrNull()?.message ?: "落到了兜底通道，返回 ${bad.getOrNull()?.provider}"))
    MenuOcr.saveKeys(saved)

    // 菜单价要能一路显示到卡片上：档位按价格换算，价格文字直接给真价
    val sample = Dish(id = "t1", name = "红烧肉", menuPrice = 48)
    println("卡片显示: 角标=${sample.priceShort} 提示=${sample.priceHint} 档位=${MenuParser.levelOfPrice(48)}")
    val noPrice = Dish(id = "t2", name = "红烧肉")
    println("无菜单价: 角标=${noPrice.priceShort} 提示=${noPrice.priceHint}")

    println(if (items.size >= 5) "MENU-CHECK OK" else "MENU-CHECK FAIL 菜名太少")
}
