package com.mrsabin.mywaifus

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.mrsabin.mywaifus.ui.FolderUi
import com.mrsabin.mywaifus.ui.MainViewModel

// Палитра: тёмная, акцент — розовый
val Bg = Color(0xFF101014)
val Surface2 = Color(0xFF1B1B22)
val Accent = Color(0xFFF48FB1)
val TextMain = Color(0xFFF0EEF2)
val TextDim = Color(0xFF8A8A93)

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { App(vm) }
    }
}

@Composable
fun App(vm: MainViewModel) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            background = Bg,
            surface = Surface2,
            primary = Accent,
            onPrimary = Color(0xFF2A0E1A),
            secondary = Color(0xFF80CBC4),
        )
    ) {
        Surface(Modifier.fillMaxSize(), color = Bg) {
            Gallery(vm)
            vm.viewer.collectAsState().value?.let { Viewer(vm, it) }
        }
    }
}

@Composable
fun Gallery(vm: MainViewModel) {
    val folders by vm.folders.collectAsState()
    val busy by vm.busy.collectAsState()
    val detail by vm.detail.collectAsState()
    val progress by vm.progress.collectAsState()
    val selected by vm.selected.collectAsState()
    val newCount by vm.newCount.collectAsState()
    val unratedCount by vm.unratedCount.collectAsState()
    var confirmCleanup by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        // Шапка
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("My waifus", color = TextMain, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(10.dp))
            TagChip("new: $newCount", Accent, Color(0xFF2A0E1A))
            Spacer(Modifier.width(6.dp))
            TagChip("не оценено: $unratedCount", Color(0xFF2A2A32), TextDim)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { confirmCleanup = true }) {
                Icon(Icons.Default.DeleteSweep, "Очистить не новые", tint = TextDim)
            }
        }

        // Прогресс обновления / статус
        if (busy) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                    color = Accent,
                    trackColor = Color(0xFF2A2A32),
                )
                Spacer(Modifier.height(6.dp))
                Text(detail, color = TextDim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else {
            Text(
                detail,
                color = TextDim, fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 16.dp),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(Modifier.height(8.dp))

        // Галерея
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 110.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f),
        ) {
            items(folders, key = { it.key }) { f ->
                FolderTile(
                    folder = f,
                    isSelected = f.key in selected,
                    selectionMode = selected.isNotEmpty(),
                    onClick = {
                        if (selected.isNotEmpty()) vm.toggleSelect(f) else vm.openFolder(f)
                    },
                    onLongClick = { vm.toggleSelect(f) },
                )
            }
        }

        // Нижняя панель действий
        BottomBar(vm, busy, selected.size, folders.filter { it.key in selected })
    }

    if (confirmCleanup) {
        AlertDialog(
            onDismissRequest = { confirmCleanup = false },
            title = { Text("Очистить базу?") },
            text = { Text("Будут удалены из базы все изображения без тега «new».") },
            confirmButton = {
                TextButton(onClick = {
                    confirmCleanup = false
                    vm.cleanup()
                }) { Text("Удалить", color = Accent) }
            },
            dismissButton = { TextButton(onClick = { confirmCleanup = false }) { Text("Отмена") } },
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
    val borderColor = if (isSelected) Accent else Color.Transparent
    Box(
        Modifier
            .clip(RoundedCornerShape(12.dp))
            .border(2.dp, borderColor, RoundedCornerShape(12.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        AsyncImage(
            model = folder.coverUrl,
            contentDescription = folder.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxWidth().aspectRatio(0.75f),
        )
        // Тег
        when {
            folder.isNew -> TagChip("new", Accent, Color(0xFF2A0E1A), Modifier.align(Alignment.TopStart).padding(6.dp))
            folder.isUnrated -> TagChip("не оценено", Color(0xCC1B1B22), TextDim, Modifier.align(Alignment.TopStart).padding(6.dp))
        }
        // Папка
        if (folder.isFolder) {
            Row(
                Modifier.align(Alignment.TopEnd).padding(6.dp)
                    .background(Color(0xAA101014), RoundedCornerShape(8.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Folder, null, tint = TextMain, modifier = Modifier.size(12.dp))
                Text(" ${folder.images.size}", color = TextMain, fontSize = 11.sp)
            }
        }
        if (selectionMode) {
            Box(
                Modifier.align(Alignment.BottomEnd).padding(6.dp).size(22.dp)
                    .background(
                        if (isSelected) Accent else Color(0x88000000),
                        RoundedCornerShape(6.dp)
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (isSelected) Text("✓", color = Color(0xFF2A0E1A), fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
fun TagChip(text: String, bg: Color, fg: Color, modifier: Modifier = Modifier) {
    Text(
        text,
        color = fg,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        modifier = modifier
            .background(bg, RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
fun BottomBar(vm: MainViewModel, busy: Boolean, selectedCount: Int, selectedFolders: List<FolderUi>) {
    Surface(color = Surface2, tonalElevation = 3.dp) {
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Accent)
                Spacer(Modifier.width(10.dp))
                Text("Идёт обновление…", color = TextDim)
            } else if (selectedCount > 0) {
                TextButton(onClick = { vm.clearSelection() }) { Text("Отмена", color = TextDim) }
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = { vm.deleteSelected() },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB3261E)),
                ) {
                    Icon(Icons.Default.Delete, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Удалить ($selectedCount)")
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { vm.download(selectedFolders) }) {
                    Icon(Icons.Default.Download, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Скачать", color = Accent)
                }
            } else {
                Button(
                    onClick = { vm.refresh() },
                    colors = ButtonDefaults.buttonColors(containerColor = Accent),
                    modifier = Modifier.height(48.dp),
                ) {
                    Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Обновить", color = Color(0xFF2A0E1A), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Viewer(vm: MainViewModel, folder: FolderUi) {
    val pagerState = rememberPagerState(pageCount = { folder.images.size })
    var confirmDelete by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().background(Color(0xEE101014))) {
        HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
            val item = folder.images[page]
            Column(Modifier.fillMaxSize()) {
                AsyncImage(
                    model = item.imageUrl,
                    contentDescription = item.title,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )
                Text(
                    folder.title.ifEmpty { folder.postId } + "  •  ${folder.author}",
                    color = TextDim, fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Верхняя панель
        Row(
            Modifier.fillMaxWidth().padding(8.dp).align(Alignment.TopCenter),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { vm.closeViewer() }) {
                Icon(Icons.Default.Close, "Закрыть", tint = TextMain)
            }
            Spacer(Modifier.weight(1f))
            Text("${pagerState.currentPage + 1}/${folder.images.size}", color = TextMain)
            Spacer(Modifier.weight(1f))
            Spacer(Modifier.width(48.dp))
        }

        // Нижняя панель
        Row(
            Modifier.align(Alignment.BottomCenter).padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = {
                    val item = folder.images[pagerState.currentPage]
                    vm.download(listOf(folder.copy(images = listOf(item))))
                },
                colors = ButtonDefaults.buttonColors(containerColor = Accent),
            ) {
                Icon(Icons.Default.Download, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Скачать", color = Color(0xFF2A0E1A))
            }
            if (folder.isFolder) {
                OutlinedButton(onClick = {
                    vm.download(listOf(folder))
                }) { Text("Всю папку", color = TextMain) }
            }
            OutlinedButton(onClick = { confirmDelete = true }) {
                Icon(Icons.Default.Delete, null, Modifier.size(16.dp), tint = Color(0xFFEF9A9A))
                Text("Удалить", color = Color(0xFFEF9A9A))
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Удалить из базы?") },
            text = { Text("Папка «${folder.title.ifEmpty { folder.postId }}» будет удалена из базы (${folder.images.size} изображ.).") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    vm.deleteFolder(folder)
                }) { Text("Удалить", color = Color(0xFFEF9A9A)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Отмена") } },
        )
    }
}
