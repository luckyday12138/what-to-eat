package com.chisha.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chisha.core.PlatformStore
import com.chisha.data.MenuBook
import com.chisha.data.MenuCard
import com.chisha.data.MenuDish
import com.chisha.data.MenuItem
import com.chisha.data.importMenuDishes
import com.chisha.data.mergeCards
import com.chisha.data.normalizeCard
import com.chisha.ui.components.PillButton
import com.chisha.ui.theme.LocalPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 菜单本：拍过的菜单单独成页，不进菜库也能直接开转。
 *
 * 列表页放一份份「菜单卡」，点进去能改标题、写备注、逐道改菜名和价，
 * 还能把这一桌直接推给首页转盘（[onSpin]），或者挑着搬进菜库。
 */
@Composable
fun MenuBookScreen(
    demoItems: List<MenuItem> = emptyList(),
    openFirst: Boolean = false,
    onClose: () -> Unit = {},
    onSpin: (MenuCard) -> Unit = {},
    /** 删掉某份菜单后通知外面：如果首页正在用它转，得把菜单模式退掉 */
    onRemoved: (String) -> Unit = {},
    /** 宿主收到系统返回键就 +1：菜单本自己一级一级往回退，退到列表才真的关 */
    backTick: Int = 0,
) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()

    var menus by remember { mutableStateOf(MenuBook.all()) }
    var openId by remember { mutableStateOf(if (openFirst) MenuBook.all().firstOrNull()?.id else null) }
    var capturing by remember { mutableStateOf(demoItems.isNotEmpty()) }
    var demo by remember { mutableStateOf(demoItems) }
    // 合并选单是详情里的浮层，状态提到这层，返回键才能先收它
    var merging by remember { mutableStateOf(false) }

    fun reload() {
        menus = MenuBook.all()
    }

    // 系统返回键：面板 → 详情 → 列表 → 关掉菜单本，一级一级退。
    // 进来时先把当前计数记下，避免上次返回留下的旧计数把刚打开的这一层直接关掉
    var seenBack by remember { mutableStateOf(backTick) }
    LaunchedEffect(backTick) {
        if (backTick == seenBack) return@LaunchedEffect
        seenBack = backTick
        when {
            capturing -> {
                capturing = false
                demo = emptyList()
            }
            merging -> merging = false
            openId != null -> {
                openId = null
                reload()
            }
            else -> onClose()
        }
    }

    fun saveCaptured(items: List<MenuItem>) {
        if (items.isEmpty()) return
        val day = PlatformStore.todayKey()
        val card = MenuCard(
            id = MenuBook.newId(),
            title = MenuBook.defaultTitle(day, items.size),
            day = day,
            createdAt = PlatformStore.nowMillis(),
            items = items.map { MenuDish(it.name.trim(), it.price) },
        )
        MenuBook.add(card)
        reload()
        capturing = false
        demo = emptyList()
        // 存完直接进详情：标题、备注就在这儿改，不用再点一层
        openId = card.id
    }

    Box(Modifier.fillMaxSize().background(p.bgBottom)) {
        AnimatedContent(
            targetState = openId,
            transitionSpec = {
                if (targetState != null) {
                    (fadeIn(tween(180)) + slideInHorizontally(tween(240)) { it / 10 }) togetherWith fadeOut(tween(120))
                } else {
                    fadeIn(tween(180)) togetherWith (fadeOut(tween(120)) + slideOutHorizontally(tween(200)) { it / 10 })
                }
            },
        ) { id ->
            val card = id?.let { cid -> menus.firstOrNull { it.id == cid } }
            if (card == null) {
                MenuListPage(
                    menus = menus,
                    onClose = onClose,
                    onCapture = { capturing = true },
                    onOpen = { openId = it.id },
                    onSpin = onSpin,
                )
            } else {
                MenuDetailPage(
                    card = card,
                    onBack = { openId = null; reload() },
                    onSpin = { updated -> onSpin(updated) },
                    onChanged = { reload() },
                    onDeleted = {
                        MenuBook.remove(card.id)
                        onRemoved(card.id)
                        openId = null
                        reload()
                    },
                    onMergedFrom = { srcId -> onRemoved(srcId) },
                    merging = merging,
                    onMergingChange = { merging = it },
                    scope = scope,
                )
            }
        }

        if (capturing) {
            MenuImportSheet(
                onDismiss = { capturing = false; demo = emptyList() },
                onImported = {},
                demoItems = demo,
                saveMode = true,
                onSaved = { saveCaptured(it) },
            )
        }
    }
}

// ---------------- 列表页 ----------------

@Composable
private fun MenuListPage(
    menus: List<MenuCard>,
    onClose: () -> Unit,
    onCapture: () -> Unit,
    onOpen: (MenuCard) -> Unit,
    onSpin: (MenuCard) -> Unit,
) {
    val p = LocalPalette.current
    val haptic = LocalHapticFeedback.current

    var query by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(0) } // 0 最近 1 道数 2 合计

    val shown = remember(menus, query, sort) {
        // 搜索框只在 4 份以上才出现：菜单删到 3 份以下时，别让旧关键词把列表锁死
        val q = if (menus.size >= 4) query.trim() else ""
        val hit = if (q.isEmpty()) menus else menus.filter { m ->
            m.title.contains(q, true) || m.note.contains(q, true) ||
                m.items.any { it.name.contains(q, true) }
        }
        when (sort) {
            1 -> hit.sortedByDescending { it.count }
            2 -> hit.sortedByDescending { it.totalPrice ?: 0 }
            else -> hit.sortedByDescending { it.createdAt }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 22.dp)) {
        Spacer(Modifier.height(16.dp))
        Text(
            "‹ 返回",
            color = p.sub,
            fontSize = 13.sp,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onClose() }
                .padding(vertical = 6.dp, horizontal = 2.dp),
        )
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) {
                Text("菜单本", style = MaterialTheme.typography.headlineLarge, color = p.text)
                Text(
                    "拍过的菜单都留着，能直接开转，也能挑着搬进菜库",
                    color = p.faint,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        PillButton("拍一张菜单", Modifier.fillMaxWidth(), primary = true) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onCapture()
        }
        Spacer(Modifier.height(18.dp))

        // 菜单多了才给搜索和排序，两三份的时候不添乱
        if (menus.size >= 4) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(p.card)
                    .border(1.dp, p.cardBorder, RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
            ) {
                if (query.isEmpty()) {
                    Text("搜店名、备注或菜名", color = p.faint.copy(alpha = 0.65f), fontSize = 13.sp)
                }
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = p.text, fontSize = 13.sp),
                    cursorBrush = SolidColor(p.accent),
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("最近", "道数", "合计").forEachIndexed { i, label ->
                    val on = sort == i
                    Text(
                        label,
                        color = if (on) p.accent else p.faint,
                        fontSize = 11.sp,
                        fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier
                            .clip(RoundedCornerShape(99.dp))
                            .background(if (on) p.accent.copy(alpha = 0.15f) else p.card)
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                sort = i
                            }
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
        }

        if (menus.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(40.dp))
                Text("还没有菜单", color = p.sub, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text(
                    "在店里拍一张菜单，认出来的菜会存成一份，\n下次站在这儿就能直接转",
                    color = p.faint,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (shown.isEmpty()) {
                    item {
                        Text(
                            "没找到「${query.trim()}」，换个词试试",
                            color = p.faint,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(top = 20.dp),
                        )
                    }
                }
                items(shown, key = { it.id }) { card ->
                    MenuRowCard(card, onOpen = { onOpen(card) }, onSpin = { onSpin(card) })
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

@Composable
private fun MenuRowCard(card: MenuCard, onOpen: () -> Unit, onSpin: () -> Unit) {
    val p = LocalPalette.current
    val haptic = LocalHapticFeedback.current

    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(p.card)
            .border(1.dp, p.cardBorder, RoundedCornerShape(20.dp))
            .clickable { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onOpen() }
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    card.title,
                    color = p.text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    buildString {
                        append("${card.count} 道")
                        // 勾掉的不参与转盘，卡片上得说清楚，否则看不到自己少勾了什么
                        if (card.pickedCount in 1 until card.count) append(" · 转 ${card.pickedCount} 道")
                        val price = card.priceText
                        if (price.isNotBlank()) append(" · $price")
                        if (card.day.isNotBlank()) append(" · ${MenuBook.dayLabel(card.day)}")
                    },
                    color = p.faint,
                    fontSize = 11.sp,
                )
            }
            Spacer(Modifier.width(8.dp))
            val canSpin = card.pickedCount > 0
            Box(
                Modifier
                    .clip(RoundedCornerShape(99.dp))
                    .background(p.accent.copy(alpha = if (canSpin) 0.15f else 0.06f))
                    .clickable(enabled = canSpin) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onSpin()
                    }
                    .padding(horizontal = 13.dp, vertical = 9.dp),
            ) {
                Text(
                    "转这桌",
                    color = if (canSpin) p.accent else p.faint,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        if (card.note.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                card.note,
                color = p.sub,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ---------------- 详情页 ----------------

@Composable
private fun MenuDetailPage(
    card: MenuCard,
    onBack: () -> Unit,
    onSpin: (MenuCard) -> Unit,
    onChanged: () -> Unit,
    onDeleted: () -> Unit,
    /** 合并别的菜单时来源那份会被删掉，通知外面（首页可能正用它转） */
    onMergedFrom: (String) -> Unit = {},
    /** 合并选单浮层的开关由外层持有，返回键才能先收它 */
    merging: Boolean = false,
    onMergingChange: (Boolean) -> Unit = {},
    scope: kotlinx.coroutines.CoroutineScope,
) {
    val p = LocalPalette.current
    val haptic = LocalHapticFeedback.current

    var edited by remember(card.id) { mutableStateOf(card) }
    var importing by remember { mutableStateOf(false) }
    var importedCount by remember { mutableStateOf<Int?>(null) }
    var askDelete by remember { mutableStateOf(false) }
    // 合并完给几秒后悔药：(合并前的这份, 被并掉的那份)
    var undo by remember(card.id) { mutableStateOf<Pair<MenuCard, MenuCard>?>(null) }

    LaunchedEffect(undo) {
        if (undo != null) {
            delay(6000)
            undo = null
        }
    }

    // 打字不用每敲一下就写盘，停手 350ms 再存
    LaunchedEffect(edited) {
        delay(350)
        MenuBook.update(edited)
        onChanged()
    }

    fun updateItem(index: Int, fn: (MenuDish) -> MenuDish) {
        val list = edited.items.toMutableList()
        if (index !in list.indices) return
        list[index] = fn(list[index])
        edited = edited.copy(items = list)
    }

    // 外层 Box：合并选单要盖在整页上面
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().padding(horizontal = 22.dp)) {
        Spacer(Modifier.height(16.dp))
        Text(
            "‹ 菜单本",
            color = p.sub,
            fontSize = 13.sp,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    // 返回前先落盘：防抖里的那次还没到点就被取消的话，最后改的字会丢
                    MenuBook.update(normalizeCard(edited))
                    onBack()
                }
                .padding(vertical = 6.dp, horizontal = 2.dp),
        )
        Spacer(Modifier.height(6.dp))

        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
            EditBox(
                value = edited.title,
                onChange = { edited = edited.copy(title = it) },
                singleLine = true,
                placeholder = "给这份菜单起个名",
                textSize = 17,
                bold = true,
            )
            Spacer(Modifier.height(10.dp))
            EditBox(
                value = edited.note,
                onChange = { edited = edited.copy(note = it) },
                singleLine = false,
                placeholder = "备注：在哪家店、口味如何、下次想点什么",
                textSize = 13,
                minHeight = 64,
            )

            Spacer(Modifier.height(12.dp))
            Text(
                buildString {
                    append("${edited.count} 道")
                    val price = edited.priceText
                    if (price.isNotBlank()) append(" · $price")
                    append(" · 转盘会用 ${edited.pickedCount} 道")
                },
                color = p.faint,
                fontSize = 11.sp,
            )

            Spacer(Modifier.height(12.dp))
            edited.items.forEachIndexed { i, dish ->
                DishEditRow(
                    dish = dish,
                    onChecked = { on -> updateItem(i) { it.copy(picked = on) } },
                    onName = { v -> updateItem(i) { it.copy(name = v) } },
                    onPrice = { v -> updateItem(i) { it.copy(price = v) } },
                    onNote = { v -> updateItem(i) { it.copy(note = v) } },
                )
                Spacer(Modifier.height(8.dp))
            }

            Spacer(Modifier.height(16.dp))
            Spacer(Modifier.height(10.dp))
            Text(
                "并入另一份菜单",
                color = p.sub,
                fontSize = 12.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable {
                        onMergingChange(true)
                    }
                    .padding(vertical = 10.dp),
                textAlign = TextAlign.Center,
            )

            Spacer(Modifier.height(4.dp))
            Text(
                if (askDelete) "再点一次就删掉这份菜单" else "删除这份菜单",
                color = if (askDelete) p.accent else p.faint,
                fontSize = 12.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable {
                        if (askDelete) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onDeleted()
                        } else {
                            askDelete = true
                        }
                    }
                    .padding(vertical = 10.dp),
                textAlign = TextAlign.Center,
            )

            Spacer(Modifier.height(24.dp))
        }

        // 底部常驻：菜多的时候不用一路滚到底才能转
        if (edited.pickedCount > 0) {
            Spacer(Modifier.height(10.dp))
            PillButton("用这桌转 · ${edited.pickedCount} 道", Modifier.fillMaxWidth(), primary = true) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                val ready = normalizeCard(edited)
                edited = ready
                MenuBook.update(ready)
                onSpin(ready)
            }
            Spacer(Modifier.height(8.dp))
            PillButton(
                when {
                    importing -> "导入中…"
                    importedCount != null -> "已导入 $importedCount 道，再导一次"
                    else -> "导入勾选的 ${edited.pickedCount} 道"
                },
                Modifier.fillMaxWidth(),
            ) {
                if (importing) return@PillButton
                importing = true
                scope.launch {
                    // 只导勾上的：没勾的本来就不打算吃，别塞进菜库
                    val n = importMenuDishes(edited.items.filter { it.picked })
                    importedCount = n
                    importing = false
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                }
            }
            Spacer(Modifier.height(12.dp))
        } else {
            Text(
                "下面勾上要吃的，才能用这桌转或导进菜库",
                color = p.faint,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
            )
        }
    }

    if (merging) {
        MergePicker(
            self = edited,
            onDismiss = { onMergingChange(false) },
            onPick = { src ->
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                val before = edited
                val merged = mergeCards(edited, src)
                MenuBook.update(merged)
                MenuBook.remove(src.id)
                onMergedFrom(src.id)
                onMergingChange(false)
                undo = before to src
                onChanged()
            },
        )
    }

    // 合并后的撤销条：6 秒内能反悔，把两份都放回去（悬浮在底部按钮上方，不挡返回也不挡按钮）
    val pending = undo
    if (pending != null) {
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 140.dp)
                .clip(RoundedCornerShape(16.dp))
                // 卡片色带透明度，叠一层底色才不会把下面的菜名透出来
                .background(p.bgBottom)
                .background(p.card)
                .border(1.dp, p.cardBorder, RoundedCornerShape(16.dp))
                .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "已并入「${pending.second.title}」",
                color = p.sub,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Box(
                Modifier
                    .clip(RoundedCornerShape(99.dp))
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        MenuBook.update(pending.first)
                        MenuBook.add(pending.second)
                        edited = pending.first
                        undo = null
                        onChanged()
                    }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) {
                Text("撤销", color = p.accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
    }
}

/** 选一份菜单并进来：分两页拍的菜单，合成一份再转 */
@Composable
private fun MergePicker(
    self: MenuCard,
    onDismiss: () -> Unit,
    onPick: (MenuCard) -> Unit,
) {
    val p = LocalPalette.current
    val haptic = LocalHapticFeedback.current
    val others = MenuBook.all().filter { it.id != self.id }

    Box(
        Modifier
            .fillMaxSize()
            .background(p.bgBottom)
            // 空白处按下去得把点击吃掉，否则会点到下面详情页的「用这桌转」
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {},
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 22.dp)) {
            Spacer(Modifier.height(16.dp))
            Text(
                "取消",
                color = p.sub,
                fontSize = 13.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onDismiss() }
                    .padding(vertical = 6.dp, horizontal = 2.dp),
            )
            Spacer(Modifier.height(10.dp))
            Text("并入哪一份", style = MaterialTheme.typography.headlineLarge, color = p.text)
            Spacer(Modifier.height(4.dp))
            Text(
                "合进「${self.title}」 · 两页拍成两份的，合起来就是一份，同名菜不会重复",
                color = p.faint,
                fontSize = 12.sp,
                lineHeight = 18.sp,
            )
            Spacer(Modifier.height(16.dp))

            if (others.isEmpty()) {
                Text(
                    "菜单本里只有这一份，没别的可并",
                    color = p.sub,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 20.dp),
                )
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(others, key = { it.id }) { m ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(p.card)
                                .border(1.dp, p.cardBorder, RoundedCornerShape(16.dp))
                                .clickable { onPick(m) }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                        ) {
                            Text(
                                m.title,
                                color = p.text,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                buildString {
                                    append("${m.count} 道")
                                    val price = m.priceText
                                    if (price.isNotBlank()) append(" · $price")
                                    if (m.day.isNotBlank()) append(" · ${MenuBook.dayLabel(m.day)}")
                                },
                                color = p.faint,
                                fontSize = 11.sp,
                            )
                        }
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                }
            }
        }
    }
}

@Composable
private fun DishEditRow(
    dish: MenuDish,
    onChecked: (Boolean) -> Unit,
    onName: (String) -> Unit,
    onPrice: (Int?) -> Unit,
    onNote: (String) -> Unit,
) {
    val p = LocalPalette.current
    val haptic = LocalHapticFeedback.current

    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(p.card)
            .padding(start = 2.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = dish.picked,
            onCheckedChange = { on ->
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onChecked(on)
            },
        )
        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
            BasicTextField(
                value = dish.name,
                onValueChange = onName,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = if (dish.picked) p.text else p.faint,
                    fontWeight = FontWeight.SemiBold,
                ),
                cursorBrush = SolidColor(p.accent),
            )
            BasicTextField(
                value = dish.note,
                onValueChange = onNote,
                modifier = Modifier.fillMaxWidth().padding(top = 3.dp),
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall.copy(color = p.faint, fontSize = 11.sp),
                cursorBrush = SolidColor(p.accent),
                decorationBox = { inner ->
                    if (dish.note.isBlank()) {
                        Text("备注", color = p.faint.copy(alpha = 0.45f), fontSize = 11.sp)
                    }
                    inner()
                },
            )
        }
        BasicTextField(
            value = dish.price?.toString() ?: "",
            onValueChange = { raw ->
                val digits = raw.filter { it.isDigit() }.take(4)
                onPrice(digits.toIntOrNull())
            },
            modifier = Modifier.width(52.dp),
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                color = if (dish.price != null) p.accent else p.faint,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
                textAlign = TextAlign.End,
            ),
            cursorBrush = SolidColor(p.accent),
            decorationBox = { inner ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
                    if (dish.price == null) {
                        Text("—", color = p.faint.copy(alpha = 0.6f), fontSize = 12.sp)
                    }
                    Box(Modifier.weight(1f, fill = false)) { inner() }
                }
            },
        )
    }
}

/** 一行可编辑的卡片式输入框：标题、备注都用它，视觉上和菜卡一致 */
@Composable
private fun EditBox(
    value: String,
    onChange: (String) -> Unit,
    singleLine: Boolean,
    placeholder: String,
    textSize: Int,
    bold: Boolean = false,
    minHeight: Int = 0,
) {
    val p = LocalPalette.current

    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(p.card)
            .border(1.dp, p.cardBorder, RoundedCornerShape(14.dp))
            .heightIn(min = minHeight.dp)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        if (value.isEmpty()) {
            Text(placeholder, color = p.faint.copy(alpha = 0.65f), fontSize = textSize.sp)
        }
        BasicTextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.fillMaxWidth(),
            singleLine = singleLine,
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                color = p.text,
                fontSize = textSize.sp,
                lineHeight = (textSize + 6).sp,
                fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
            ),
            cursorBrush = SolidColor(p.accent),
        )
    }
}
