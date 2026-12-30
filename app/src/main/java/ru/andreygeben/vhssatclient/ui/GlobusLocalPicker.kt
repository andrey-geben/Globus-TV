package ru.andreygeben.vhssatclient.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import java.io.File

private data class LocalRoot(val label: String, val dir: File)

enum class GlobusLocalPickerMode { PLAYLIST, VIDEO }

private val PLAYLIST_EXTENSIONS = setOf("m3u", "m3u8")
private val VIDEO_EXTENSIONS = setOf(
    "mp4", "m4v", "mkv", "webm", "mov", "ts", "m2ts", "mts", "3gp",
    "avi", "flv", "mpg", "mpeg", "ogv", "divx"
)

private fun localRoots(context: Context): List<LocalRoot> {
    val found = LinkedHashMap<String, LocalRoot>()
    val primary = Environment.getExternalStorageDirectory()
    if (primary != null) found[primary.absolutePath] = LocalRoot("Внутренняя память", primary)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        runCatching {
            val sm = context.getSystemService(StorageManager::class.java)
            sm.storageVolumes.forEachIndexed { i, volume ->
                val dir = runCatching { volume.directory }.getOrNull() ?: return@forEachIndexed
                if (dir.absolutePath != primary?.absolutePath) {
                    val label = runCatching { volume.getDescription(context) }.getOrNull().orEmpty()
                    found[dir.absolutePath] = LocalRoot("USB · ${label.ifBlank { "накопитель ${i + 1}" }}", dir)
                }
            }
        }
    }
    return found.values.filter { it.dir.exists() && it.dir.canRead() }
}

/**
 * Self-contained playlist/video chooser. Android TV firmware often has no
 * DocumentsUI, so choosing a file must not depend on OPEN_DOCUMENT. Browses TV
 * storage and mounted removable volumes; folders stay visible while files are
 * limited to the requested type.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun GlobusLocalPicker(
    context: Context,
    mode: GlobusLocalPickerMode = GlobusLocalPickerMode.PLAYLIST,
    onPick: (File) -> Unit,
    onCancel: () -> Unit
) {
    val videoMode = mode == GlobusLocalPickerMode.VIDEO
    val extensions = if (videoMode) VIDEO_EXTENSIONS else PLAYLIST_EXTENSIONS
    var accessTick by remember { mutableIntStateOf(0) }
    val legacyReadGranted = Build.VERSION.SDK_INT < 30 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    val allFilesGranted = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()
    val readLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { accessTick++ }

    if (!allFilesGranted) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text("Доступ к файлам на ТВ", style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold), color = VhsColors.TextPrimary)
            Spacer(Modifier.height(8.dp))
            Text(
                if (videoMode) "Чтобы показать видео с памяти телевизора и USB‑накопителей, разрешите Globus‑TV доступ ко всем файлам в системных настройках. Приложение читает только выбранный вами ролик."
                else "Чтобы показать файлы .m3u с памяти телевизора и USB‑накопителей, разрешите Globus‑TV доступ ко всем файлам в системных настройках. Приложение читает только выбранный вами плейлист.",
                style = MaterialTheme.typography.bodyLarge, color = VhsColors.TextSecondary)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = {
                    val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
                    runCatching { context.startActivity(intent) }.onFailure {
                        runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                    }
                }, enabled = legacyReadGranted || Build.VERSION.SDK_INT >= 30) { Text("Открыть доступ к файлам") }
                Button(onClick = {
                    accessTick++
                    if (Build.VERSION.SDK_INT < 30 && !legacyReadGranted) readLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
                }) { Text("Проверить доступ") }
                Button(onClick = onCancel) { Text("Отмена") }
            }
        }
        return
    }

    val roots = remember(accessTick) { localRoots(context) }
    val download = File(Environment.getExternalStorageDirectory(), Environment.DIRECTORY_DOWNLOADS)
    // Open the familiar Downloads folder first; other folders/volumes stay reachable.
    var current by remember { mutableStateOf(if (download.exists()) download else roots.firstOrNull()?.dir) }
    val active = current ?: roots.firstOrNull()?.dir
    val listing = remember(active, accessTick, mode) {
        if (active == null) Result.failure(IllegalStateException("Хранилище недоступно"))
        else runCatching {
            active.listFiles()?.filter { f ->
                !f.name.startsWith(".") && (f.isDirectory || f.extension.lowercase() in extensions)
            }?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })) ?: emptyList()
        }
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(VhsColors.Surface.copy(alpha = .82f))
        .border(1.dp, VhsColors.Blue.copy(alpha = .42f), RoundedCornerShape(14.dp)).padding(16.dp)) {
        Text(if (videoMode) "Выберите видеофайл" else "Выберите файл .m3u", style = MaterialTheme.typography.headlineSmall.copy(fontSize = 22.sp, fontWeight = FontWeight.Bold), color = VhsColors.TextPrimary)
        Spacer(Modifier.height(4.dp))
        Text(active?.absolutePath ?: "Накопители не найдены", style = MaterialTheme.typography.bodyMedium, color = VhsColors.BlueSoft, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            roots.forEach { root -> Button(onClick = { current = root.dir }) { Text(root.label, maxLines = 1) } }
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val parent = active?.parentFile
            Button(onClick = { if (parent != null) current = parent }, enabled = parent != null && roots.any { active != null && active.startsWith(it.dir) && active != it.dir }) { Text("↑ Наверх") }
            Button(onClick = { accessTick++ }) { Text("Обновить список") }
            Button(onClick = onCancel) { Text("Отмена") }
        }
        Spacer(Modifier.height(8.dp))
        listing.fold(onSuccess = { files ->
            if (files.isEmpty()) Text(
                if (videoMode) "В этой папке нет видеофайлов (MP4, MKV, WebM и другие). Откройте папку Download или другой накопитель."
                else "В этой папке нет файлов .m3u или .m3u8. Откройте папку Download или другой накопитель.",
                color = VhsColors.TextSecondary
            )
            files.forEach { file ->
                Button(onClick = { if (file.isDirectory) current = file else onPick(file) }, modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
                    Text(
                        (if (file.isDirectory) "📁  " else if (videoMode) "🎬  " else "📄  ") + file.name,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }, onFailure = { error ->
            Text("Нет доступа к папке: ${error.message ?: "разрешение не выдано"}", color = VhsColors.Amber)
        })
    }
}
