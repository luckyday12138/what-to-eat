package com.chisha.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.chisha.core.prepareOcrImage
import com.chisha.core.rememberImagePicker
import com.chisha.data.ChishaRepo
import com.chisha.data.MenuDish
import com.chisha.data.MenuItem
import com.chisha.data.MenuOcr
import com.chisha.data.MenuParser
import com.chisha.data.importMenuDishes
import com.chisha.ui.components.PillButton
import com.chisha.ui.theme.LocalPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class PendingDish(
    name: String,
    val price: Int?,
    val duplicate: Boolean,
) {
    var name by mutableStateOf(name)
    var checked by mutableStateOf(!duplicate)
}

/** 演示用：这张就是实测那张菜单真跑出来的结果，方便不开相机也能看界面 */
internal object DemoMenu {
    val items = listOf(
        MenuItem("红烧肉", 48),
        MenuItem("宫保鸡丁", 38),
        MenuItem("水煮牛肉", 58),
        MenuItem("糖醋排骨", 46),
        MenuItem("干锅花菜", 32),
        MenuItem("鱼香肉丝", 36),
        MenuItem("麻婆豆腐", 28),
        MenuItem("小炒黄牛肉", 56),
        MenuItem("凉拌黄瓜", 18),
        MenuItem("夫妻肺片", 32),
        MenuItem("皮蛋豆腐", 22),
    )
}

/**
 * 拍菜单导入：选图 → 识别 → 挑菜 → 进菜库。
 *
 * 只认菜名，其余（餐段、菜系、辣度、食材、做法、配图）全交给 DishAuto 和 DishPhoto，
 * 用户要做的只是「确认这些菜名对不对」。
 *
 * saveMode = true 时不进菜库，只把认出来的菜交给调用方存成一份菜单（菜单本里的一页）。
 */
@Composable
fun MenuImportSheet(
    onDismiss: () -> Unit,
    onImported: (Int) -> Unit,
    demoItems: List<MenuItem> = emptyList(),
    saveMode: Boolean = false,
    onSaved: (List<MenuItem>) -> Unit = {},
) {
    val repo = ChishaRepo.instance
    val p = LocalPalette.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    // 0 还没选图 / 1 识别中 / 2 出结果 / 3 失败
    var phase by remember { mutableStateOf(if (demoItems.isEmpty()) 0 else 2) }
    var error by remember { mutableStateOf("") }
    var provider by remember { mutableStateOf(if (demoItems.isEmpty()) "" else "演示数据") }
    var importing by remember { mutableStateOf(false) }

    val existing = remember { repo.dishes.map { it.name }.toSet() }
    // 存进菜单本时不在乎菜在不在库，一律默认勾上；导入菜库时已在库的才灰掉不勾
    fun isDup(name: String) = !saveMode && name in existing
    val items = remember {
        mutableStateListOf<PendingDish>().apply {
            demoItems.forEach { add(PendingDish(it.name, it.price, isDup(it.name))) }
        }
    }

    fun ingested(list: List<MenuItem>) {
        items.clear()
        list.forEach { items.add(PendingDish(it.name, it.price, isDup(it.name))) }
        phase = 2
    }

    fun start(uri: String) {
        phase = 1
        error = ""
        scope.launch {
            val bytes = withContext(Dispatchers.IO) { prepareOcrImage(uri) }
            if (bytes == null) {
                error = "这张图读不出来，换一张试试"
                phase = 3
                return@launch
            }
            try {
                val outcome = MenuOcr.recognize(bytes)
                val parsed = MenuParser.parse(outcome.text)
                provider = "${outcome.provider} · ${outcome.ms / 1000.0} 秒"
                if (parsed.isEmpty()) {
                    error = "图里没认出菜名，凑近点重拍一张"
                    phase = 3
                } else {
                    ingested(parsed)
                }
            } catch (e: Exception) {
                error = e.message ?: "识别失败了"
                phase = 3
            }
        }
    }

    val pick = rememberImagePicker { uri -> if (!uri.isNullOrBlank()) start(uri) }

    fun doImport() {
        val chosen = items.filter { it.checked && it.name.isNotBlank() }
        if (chosen.isEmpty()) return
        importing = true
        val picked = chosen.map { MenuDish(it.name.trim(), it.price) }
        scope.launch {
            val n = importMenuDishes(picked)
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onImported(n)
        }
    }

    Dialog(onDismissRequest = { if (!importing) onDismiss() }) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(26.dp))
                .background(p.bgBottom)
                .border(1.dp, p.cardBorder, RoundedCornerShape(26.dp))
                .padding(20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("菜单识菜", style = MaterialTheme.typography.headlineMedium, color = p.text)
                    Text(
                        when (phase) {
                            2 -> if (saveMode) "挑出想留的，存下来之后还能改" else "挑出想吃的，其余的我自动补齐"
                            3 -> "换个角度重拍，成功率更高"
                            else -> if (saveMode) "拍一张菜单，存进菜单本慢慢挑" else "拍一张菜单，把上面的菜一次搬进菜库"
                        },
                        color = p.faint,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                Box(
                    Modifier
                        .clip(CircleShape)
                        .clickable { if (!importing) onDismiss() }
                        .size(28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("✕", color = p.faint, fontSize = 14.sp)
                }
            }

            Spacer(Modifier.height(16.dp))

            when (phase) {
                0, 3 -> {
                    if (phase == 3) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(p.accent.copy(alpha = 0.1f))
                                .padding(12.dp),
                        ) {
                            Text(error, color = p.text, fontSize = 12.sp)
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                    Text(
                        "现在用：${MenuOcr.activeLabel()}",
                        color = p.faint,
                        fontSize = 11.sp,
                    )
                    Spacer(Modifier.height(12.dp))
                    PillButton(
                        if (phase == 3) "再选一张" else "选菜单照片",
                        Modifier.fillMaxWidth(),
                        primary = true,
                    ) { pick() }
                }

                1 -> {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 26.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = p.accent)
                        Spacer(Modifier.width(12.dp))
                        Text("正在认字…", color = p.sub, fontSize = 13.sp)
                    }
                }

                else -> {
                    Text(
                        "认出 ${items.size} 道，已勾 ${items.count { it.checked && it.name.isNotBlank() }} 道",
                        color = p.faint,
                        fontSize = 11.sp,
                    )
                    Text(provider, color = p.faint.copy(alpha = 0.7f), fontSize = 10.sp)
                    Spacer(Modifier.height(10.dp))

                    LazyColumn(
                        Modifier.fillMaxWidth().heightIn(max = 420.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(items) { _, item ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(p.card)
                                    .clickable { item.checked = !item.checked }
                                    .padding(start = 4.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = item.checked,
                                    onCheckedChange = { item.checked = it },
                                )
                                BasicTextField(
                                    value = item.name,
                                    onValueChange = { item.name = it },
                                    modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                                        color = p.text,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    cursorBrush = Brush.verticalGradient(listOf(p.accent, p.accent)),
                                )
                                Text(
                                    item.price?.let { "¥$it" } ?: "—",
                                    color = if (item.price != null) p.accent else p.faint,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.width(42.dp),
                                    textAlign = TextAlign.End,
                                )
                                // 固定宽度：有没有「已在库」都不影响价格对齐
                                Box(Modifier.width(40.dp), contentAlignment = Alignment.CenterEnd) {
                                    if (!saveMode && item.duplicate) {
                                        Text("已在库", color = p.faint, fontSize = 9.sp)
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    PillButton(
                        when {
                            saveMode -> "存进菜单本 · ${items.count { it.checked && it.name.isNotBlank() }} 道"
                            importing -> "导入中…"
                            else -> "导入 ${items.count { it.checked && it.name.isNotBlank() }} 道"
                        },
                        Modifier.fillMaxWidth(),
                        primary = true,
                    ) {
                        if (importing) return@PillButton
                        if (saveMode) {
                            val chosen = items.filter { it.checked && it.name.isNotBlank() }
                            if (chosen.isEmpty()) return@PillButton
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onSaved(chosen.map { MenuItem(it.name.trim(), it.price) })
                        } else {
                            doImport()
                        }
                    }
                }
            }
        }
    }
}
