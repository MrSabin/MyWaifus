package com.mrsabin.mywaifus

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.FiberNew
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.mrsabin.mywaifus.sources.SOURCES
import com.mrsabin.mywaifus.sources.SourceApi
import com.mrsabin.mywaifus.ui.FolderUi
import com.mrsabin.mywaifus.ui.MainViewModel

// ── Палитра ──────────────────────────────────────────────────────────────
val BgTop = Color(0xFF14141A)
val BgBottom = Color(0xFF1D1B24)
val Surface2 = Color(0xFF211F28)
val Accent = Color(0xFFF48FB1)
val Accent2 = Color(0xFFEC6FA0)
val OnAccent = Color(0xFF2A0E1A)
val TextMain = Color(0xFFF2EFF4)
val TextDim = Color(0xFF9A94A3)
val Danger = Color(0xFFE57373)
val Glass = Color(0xB314141A)

private val AccentBrush = Brush.horizontalGradient(listOf(Accent, Accent2))
private val BgBrush = Brush.verticalGradient(listOf(BgTop, BgBottom))

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { App(vm) }
    }
}

@Composable
fun App(vm: MainViewModel) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            background = BgTop,
            surface = Surface2,
            primary = Accent,
            onPrimary = OnAccent,
            secondary = Accent2,
            error = Danger,
        )
    ) {
        Box(Modifier.fillMaxSize().background(BgBrush)) {
            Gallery(vm)
            vm.viewer.collectAsState().value?.let { Viewer(vm, it) }
        }
    }
}

// ── Галерея ──────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Gallery(vm: MainViewModel) {
    val folders by vm.folders.collectAsState()
    val busy by vm.busy.collectAsState()
    val detail by vm.detail.collectAsState()
    val progress by vm.progress.collectAsState()
    val selected by vm.selected.collectAsState()
    val selectedSite by vm.selectedSite.collectAsState()
    val newCount by vm.newCount.collectAsState()
    val unratedCount by vm.unratedCount.collectAsState()
    val settings by vm.settings.collectAsState()
    var confirmCleanup by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    val selectionMode = selected.isNotEmpty()

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {

        // ── Шапка / режим выбора ──
        if (selectionMode) {
            SelectionHeader(
                count = selected.size,
                onClose = { vm.clearSelection() },
            )
        } else {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (SOURCES.size <= 1) {
                    Text(
                        SOURCES.first().name,
                        color = TextMain,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.5.sp,
                    )
                } else {
                    Row(
                        modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SOURCES.forEach { s ->
                            val active = s.id == selectedSite
                            Column(
                                Modifier
                                    .clickable { vm.selectSite(s.id) }
                                    .padding(horizontal = 10.dp, vertical = 2.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    s.name,
                                    color = if (active) TextMain else TextDim,
                                    fontSize = 20.sp,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                )
                                Spacer(Modifier.height(3.dp))
                                Box(
                                    Modifier
                                        .width(22.dp)
                                        .height(3.dp)
                                        .background(
                                            if (active) Accent else Color.Transparent,
                                            RoundedCornerShape(2.dp),
                                        )
                                )
                            }
                        }
                    }
                }
                if (SOURCES.size <= 1) Spacer(Modifier.weight(1f))
                IconButton(onClick = { showSettings = true }) {
                    Icon(Icons.Default.Settings, "Настройки", tint = TextDim)
                }
                IconButton(onClick = { confirmCleanup = true }) {
                    Icon(Icons.Default.DeleteSweep, "Очистить не новые", tint = TextDim)
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CountPill(Icons.Outlined.FiberNew, "new", newCount, Accent)
                Spacer(Modifier.width(8.dp))
                CountPill(Icons.Outlined.VisibilityOff, "не оценено", unratedCount, TextDim)
            }
        }

        // ── Прогресс / статус ──
        if (busy) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                    color = Accent2,
                    trackColor = Color(0xFF2C2A34),
                    strokeCap = StrokeCap.Round,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    detail, color = TextDim, fontSize = 12.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        } else if (!selectionMode) {
            Text(
                detail,
                color = TextDim, fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }

        // ── Сетка ──
        PullToRefreshBox(
            isRefreshing = busy,
            onRefresh = { vm.refresh() },
            modifier = Modifier.weight(1f),
        ) {
            if (folders.isEmpty() && !busy) {
                EmptyState()
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 150.dp),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 110.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(folders, key = { it.key }) { f ->
                        FolderTile(
                            folder = f,
                            isSelected = f.key in selected,
                            selectionMode = selectionMode,
                            onClick = {
                                if (selectionMode) vm.toggleSelect(f) else vm.openFolder(f)
                            },
                            onLongClick = { vm.toggleSelect(f) },
                        )
                    }                }
            }
        }
    }

    // ── FAB «Обновить» ──
    if (!selectionMode) {
        ExtendedFloatingActionButton(
            onClick = { vm.refresh() },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(20.dp)
                .navigationBarsPadding(),
            containerColor = Accent,
            contentColor = OnAccent,
            shape = RoundedCornerShape(18.dp),
            elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 6.dp),
        ) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = OnAccent)
            } else {
                Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
            }
            Spacer(Modifier.width(8.dp))
            Text("Обновить", fontWeight = FontWeight.Bold)
        }
    } else {
        // ── Панель действий с выбранным ──
        Surface(
            modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter),
            color = Surface2,
            tonalElevation = 4.dp,
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { vm.clearSelection() }) {
                    Text("Отмена", color = TextDim)
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { vm.download(folders.filter { it.key in selected }) }) {
                    Icon(Icons.Default.Download, null, Modifier.size(16.dp), tint = Accent)
                    Spacer(Modifier.width(6.dp))
                    Text("Скачать", color = Accent)
                }
                Button(
                    onClick = { vm.deleteSelected() },
                    colors = ButtonDefaults.buttonColors(containerColor = Danger, contentColor = Color.White),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.padding(start = 8.dp, end = 12.dp),
                ) {
                    Icon(Icons.Default.Delete, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Удалить")
                }
            }
        }
    }

    if (confirmCleanup) {
        AlertDialog(
            onDismissRequest = { confirmCleanup = false },
            containerColor = Surface2,
            title = { Text("Очистить базу?", color = TextMain) },
            text = { Text("Будут удалены из базы все изображения без тега «new».", color = TextDim) },
            confirmButton = {
                TextButton(onClick = { confirmCleanup = false; vm.cleanup() }) {
                    Text("Удалить", color = Danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmCleanup = false }) { Text("Отмена", color = TextDim) }
            },
        )
    }

    if (showSettings) {
        val src = SOURCES.firstOrNull { it.id == selectedSite }
        AlertDialog(
            onDismissRequest = { showSettings = false },
            containerColor = Surface2,
            title = { Text("Настройки: ${src?.name ?: ""}", color = TextMain) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SettingSwitchRow(
                        label = "Использовать API",
                        checked = settings.useApi,
                        onCheckedChange = { vm.setUseApi(it) },
                    )
                    SettingSwitchRow(
                        label = "Использовать парсер",
                        checked = settings.useParser,
                        onCheckedChange = { vm.setUseParser(it) },
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Попыток API: ${settings.apiAttempts}",
                        color = TextMain, fontSize = 14.sp,
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(
                            onClick = { vm.setApiAttempts(settings.apiAttempts - 1) },
                            enabled = settings.apiAttempts > 1,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                        ) { Text("−") }
                        Spacer(Modifier.width(12.dp))
                        Text("${settings.apiAttempts}", color = TextMain, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.width(12.dp))
                        OutlinedButton(
                            onClick = { vm.setApiAttempts(settings.apiAttempts + 1) },
                            enabled = settings.apiAttempts < 10,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                        ) { Text("+") }
                    }
                    if (src?.api == SourceApi.CIVITAI) {
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = settings.civitaiTags,
                            onValueChange = { vm.setCivitaiTags(it) },
                            label = { Text("Теги Civitai") },
                            placeholder = { Text("anime, woman") },
                            textStyle = TextStyle(color = TextMain, fontSize = 14.sp),
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Через запятую: имена или числовые ID тегов. У изображения должны быть все указанные теги. Пустое поле — без фильтра. По умолчанию anime, woman.",
                            color = TextDim, fontSize = 12.sp, lineHeight = 16.sp,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Если API не ответит после указанного числа попыток: при включённом парсере — переход на парсер, иначе сообщение об ошибке. Автоперехода на парсер без его включения нет.",
                        color = TextDim, fontSize = 12.sp, lineHeight = 16.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showSettings = false }) { Text("Готово", color = Accent) }
            },
        )
    }
    }
}

@Composable
private fun SettingSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = TextMain, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = OnAccent,
                checkedTrackColor = Accent,
            ),
        )
    }
}

@Composable
private fun SelectionHeader(count: Int, onClose: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 8.dp, end = 20.dp, top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClose) {
            Icon(Icons.Default.Close, "Снять выделение", tint = TextMain)
        }
        Text(
            "Выбрано: $count",
            color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.weight(1f))
    }
}

@Composable
private fun CountPill(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, count: Int, tint: Color) {
    Row(
        Modifier
            .background(Color(0xFF26232E), RoundedCornerShape(10.dp))
            .border(1.dp, Color(0xFF34313F), RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(13.dp), tint = tint)
        Spacer(Modifier.width(5.dp))
        Text(
            "$label: $count",
            color = if (tint == Accent) Accent else TextDim,
            fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FolderTile(
    folder: FolderUi,
    isSelected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Box(
        Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Surface2)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .then(
                if (isSelected) Modifier.border(2.dp, Accent, RoundedCornerShape(16.dp))
                else Modifier.border(1.dp, Color(0xFF2C2A34), RoundedCornerShape(16.dp))
            )
    ) {
        AsyncImage(
            model = folder.coverUrl,
            contentDescription = folder.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxWidth().aspectRatio(0.8f),
        )
        // Скрим снизу: название + автор
        Box(
            Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000))))
                .align(Alignment.BottomCenter)
                .padding(start = 10.dp, end = 10.dp, top = 22.dp, bottom = 8.dp)
        ) {
            Column {
                Text(
                    folder.title.ifEmpty { "Без названия" },
                    color = TextMain, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (folder.author.isNotEmpty()) {
                    Text(
                        folder.author,
                        color = TextDim, fontSize = 10.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    dateFormatter(folder.images.maxOf { it.addedAt }),
                    color = TextDim.copy(alpha = 0.8f), fontSize = 9.sp,
                    maxLines = 1,
                )
            }
        }
        // Тег
        when {
            folder.isNew -> TagPill("new", Modifier.align(Alignment.TopStart).padding(8.dp))
            folder.isUnrated -> Pill(
                "не оценено",
                bg = Glass, fg = TextDim,
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
            )
        }
        // Счётчик папки — только у папок с реальным составом (>1 изображения)
        if (folder.images.size > 1 && !selectionMode) {
            Row(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .background(Glass, RoundedCornerShape(8.dp))
                    .padding(horizontal = 7.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Folder, null, tint = Accent, modifier = Modifier.size(12.dp))
                Text(" ${folder.images.size}", color = TextMain, fontSize = 11.sp)
            }
        }
        // Значок «есть ещё»: в базе обложка, а в посте изображений больше
        if (folder.totalImages > folder.images.size && !selectionMode) {
            Row(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .background(Glass, RoundedCornerShape(8.dp))
                    .padding(horizontal = 7.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Add, null, tint = Accent, modifier = Modifier.size(12.dp))
                Text(" ${folder.totalImages}", color = TextMain, fontSize = 11.sp)
            }
        }
        // Чекбокс выбора
        if (selectionMode) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .size(24.dp)
                    .background(
                        if (isSelected) Accent else Glass,
                        CircleShape
                    )
                    .border(1.5.dp, Color.White.copy(alpha = 0.7f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (isSelected) Icon(Icons.Default.Check, null, Modifier.size(16.dp), tint = OnAccent)
            }
        }
    }
}

private fun dateFormatter(ts: Long): String {
    val cal = java.util.Calendar.getInstance().apply { timeInMillis = ts }
    val now = java.util.Calendar.getInstance()
    val sameDay = cal.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR) &&
        cal.get(java.util.Calendar.DAY_OF_YEAR) == now.get(java.util.Calendar.DAY_OF_YEAR)
    val yesterday = java.util.Calendar.getInstance().apply {
        timeInMillis = now.timeInMillis - 24 * 3600_000L
    }
    val yday = cal.get(java.util.Calendar.YEAR) == yesterday.get(java.util.Calendar.YEAR) &&
        cal.get(java.util.Calendar.DAY_OF_YEAR) == yesterday.get(java.util.Calendar.DAY_OF_YEAR)
    val hm = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(cal.time)
    return when {
        sameDay -> "сегодня $hm"
        yday -> "вчера $hm"
        else -> java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault()).format(cal.time) + " $hm"
    }
}

@Composable
fun TagPill(text: String, modifier: Modifier = Modifier) {    Row(
        modifier
            .background(AccentBrush, RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.FiberNew, null, Modifier.size(12.dp), tint = OnAccent)
        Spacer(Modifier.width(3.dp))
        Text(text, color = OnAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun Pill(text: String, bg: Color, fg: Color, modifier: Modifier = Modifier) {
    Text(
        text,
        color = fg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
        modifier = modifier.background(bg, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
private fun EmptyState() {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Default.AutoAwesome, null,
            Modifier.size(56.dp), tint = Accent.copy(alpha = 0.7f),
        )
        Spacer(Modifier.height(16.dp))
        Text("Пока пусто", color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(
            "Нажми «Обновить» — соберу свежие\nвайфу с сайтов",
            color = TextDim, fontSize = 13.sp,
            lineHeight = 18.sp,
        )
    }
}

// ── Просмотрщик ──────────────────────────────────────────────────────────

@Composable
fun Viewer(vm: MainViewModel, folder: FolderUi) {
    val pagerState = rememberPagerState(pageCount = { folder.images.size })
    var confirmDelete by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().background(Color(0xF5101014))) {
        HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
            val item = folder.images[page]
            AsyncImage(
                model = item.imageUrl,
                contentDescription = item.title,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Верхняя панель
        Row(
            Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color(0x99000000), Color.Transparent)))
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .align(Alignment.TopCenter),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = { vm.closeViewer() },
                modifier = Modifier.background(Glass, CircleShape),
            ) {
                Icon(Icons.Default.Close, "Закрыть", tint = TextMain)
            }
            Spacer(Modifier.weight(1f))
            Text(
                "${pagerState.currentPage + 1} / ${folder.images.size}",
                color = TextMain, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.background(Glass, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 6.dp),
            )
            Spacer(Modifier.width(48.dp))
        }

        // Нижняя панель
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xB3000000))))
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ViewerButton(
                label = "Скачать",
                primary = true,
                icon = { Icon(Icons.Default.Download, null, Modifier.size(16.dp)) },
                onClick = {
                    val item = folder.images[pagerState.currentPage]
                    vm.download(listOf(folder.copy(images = listOf(item))))
                },
                modifier = Modifier.weight(1f),
            )
            if (folder.totalImages > folder.images.size) {
                ViewerButton(
                    label = "Догрузить",
                    primary = false,
                    icon = { Icon(Icons.Default.Add, null, Modifier.size(16.dp), tint = TextMain) },
                    onClick = { vm.ensureComplete(folder) },
                    modifier = Modifier.weight(1f),
                )
            } else if (folder.isFolder) {
                ViewerButton(
                    label = "Вся папка",
                    primary = false,
                    icon = { Icon(Icons.Default.Folder, null, Modifier.size(16.dp), tint = TextMain) },
                    onClick = { vm.download(listOf(folder)) },
                    modifier = Modifier.weight(1f),
                )
            }
            ViewerButton(
                label = "Удалить",
                primary = false,
                icon = { Icon(Icons.Default.Delete, null, Modifier.size(16.dp), tint = Danger) },
                onClick = { confirmDelete = true },
                modifier = Modifier.weight(1f),
            )
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = Surface2,
            title = { Text("Удалить из базы?", color = TextMain) },
            text = {
                Text(
                    "«${folder.title.ifEmpty { folder.postId }}» — ${folder.images.size} изображ. будет удалено.",
                    color = TextDim,
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; vm.deleteFolder(folder) }) {
                    Text("Удалить", color = Danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Отмена", color = TextDim) }
            },
        )
    }
}

@Composable
private fun ViewerButton(
    label: String,
    primary: Boolean,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (primary) {
        Button(
            onClick = onClick,
            modifier = modifier.height(46.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = OnAccent),
        ) {
            icon()
            Spacer(Modifier.width(6.dp))
            Text(label, fontWeight = FontWeight.Bold)
        }
    } else {
        OutlinedButton(
            onClick = onClick,
            modifier = modifier.height(46.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = TextMain),
            border = null,
        ) {
            icon()
            Spacer(Modifier.width(6.dp))
            Text(label)
        }
    }
}
