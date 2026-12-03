package com.platformrobotics.kiosk

import android.os.Environment
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private class FolderListing(val folders: List<File>, val mediaCount: Int)

/**
 * In-app folder picker. Starts at the shared storage root, lists folders
 * only, and offers SD cards and USB drives one level above the root.
 * It does not use the system file picker.
 */
@Composable
fun FolderBrowser(onPick: (String) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val volumes = remember { MediaScanner.volumes(context) }
    // null = the list of storage volumes
    var current by remember { mutableStateOf<File?>(Environment.getExternalStorageDirectory()) }

    val listing by produceState<FolderListing?>(null, current) {
        value = null
        val dir = current
        if (dir != null) {
            value = withContext(Dispatchers.IO) {
                FolderListing(MediaScanner.subfolders(dir), MediaScanner.countMedia(dir))
            }
        }
    }

    fun goUp() {
        val dir = current ?: return
        val isVolumeRoot = volumes.any { it.dir.absolutePath == dir.absolutePath }
        current = if (isVolumeRoot) null else (dir.parentFile ?: return)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .pointerInput(Unit) { },
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 920.dp).fillMaxSize().padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Choose media folder", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.SemiBold)

            val dir = current
            if (dir == null) {
                Text("Storage", color = Color(0xFFB8BDC7), fontSize = 20.sp)
            } else {
                Text(dir.absolutePath, color = Color.White, fontSize = 20.sp)
                val l = listing
                val info = when {
                    l == null -> "Reading…"
                    l.mediaCount == 1 -> "1 video or photo in this folder"
                    else -> "${l.mediaCount} videos and photos in this folder"
                }
                Text(info, color = Color(0xFFB8BDC7), fontSize = 18.sp)
            }

            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (dir == null) {
                    items(volumes) { root ->
                        BrowserRow(title = root.label, subtitle = root.dir.absolutePath) { current = root.dir }
                    }
                } else {
                    item {
                        BrowserRow(title = "Up one level", subtitle = null) { goUp() }
                    }
                    val folders = listing?.folders ?: emptyList()
                    items(folders) { folder ->
                        BrowserRow(title = folder.name, subtitle = null) { current = folder }
                    }
                    if (listing != null && folders.isEmpty()) {
                        item {
                            Text(
                                "No sub-folders here.",
                                color = Color(0xFF8A909C),
                                fontSize = 18.sp,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f).height(72.dp)) {
                    Text("Cancel", fontSize = 22.sp)
                }
                Button(
                    onClick = { current?.let { onPick(it.absolutePath) } },
                    enabled = dir != null,
                    modifier = Modifier.weight(1f).height(72.dp),
                ) {
                    Text("Use this folder", fontSize = 22.sp)
                }
            }
        }
    }
}

@Composable
private fun BrowserRow(title: String, subtitle: String?, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, color = Color.White, fontSize = 22.sp)
        if (subtitle != null) Text(subtitle, color = Color(0xFFB8BDC7), fontSize = 16.sp)
    }
}
