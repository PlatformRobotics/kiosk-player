package com.platformrobotics.kiosk

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

private val Muted = Color(0xFFB8BDC7)

private fun plural(count: Int, noun: String): String = if (count == 1) "1 $noun" else "$count ${noun}s"

@Composable
fun SettingsScreen(
    vm: KioskViewModel,
    settings: KioskSettings,
    library: LibraryState,
    actions: KioskActions,
) {
    var browsing by remember { mutableStateOf(false) }
    // 0 = not changing the PIN, 1 = entering the new PIN, 2 = entering it again
    var pinStep by remember { mutableIntStateOf(0) }
    var firstPin by remember { mutableStateOf("") }
    var pinPadMessage by remember { mutableStateOf<String?>(null) }
    var pinResult by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = true) {
        when {
            browsing -> browsing = false
            pinStep != 0 -> pinStep = 0
            else -> vm.closeSettings()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            // Swallow touches so nothing reaches the feed underneath.
            .pointerInput(Unit) { },
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 920.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 28.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Kiosk settings",
                    color = Color.White,
                    fontSize = 34.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = { vm.closeSettings() }, modifier = Modifier.height(64.dp)) {
                    Text("Back to feed", fontSize = 20.sp)
                }
            }

            // Media folder
            SettingCard(title = "Media folder") {
                Text(settings.mediaFolder, color = Color.White, fontSize = 20.sp)
                val status = when {
                    !library.hasPermission -> "Storage access has not been granted"
                    library.folder != settings.mediaFolder || !library.scanned -> "Scanning…"
                    !library.folderReadable -> "Folder is missing or cannot be read"
                    else -> plural(library.videoCount, "video") + ", " + plural(library.photoCount, "photo") + " found"
                }
                Text(status, color = Muted, fontSize = 18.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FilledTonalButton(onClick = { browsing = true }, modifier = Modifier.height(64.dp)) {
                        Text("Change folder", fontSize = 20.sp)
                    }
                    FilledTonalButton(onClick = { vm.rescan(retryFailed = true) }, modifier = Modifier.height(64.dp)) {
                        Text("Rescan now", fontSize = 20.sp)
                    }
                    if (!library.hasPermission) {
                        Button(onClick = actions.requestStorageAccess, modifier = Modifier.height(64.dp)) {
                            Text("Grant storage access", fontSize = 20.sp)
                        }
                    }
                }
            }

            NumberSetting(
                title = "Idle timeout",
                note = "Seconds without a touch before the feed starts advancing by itself. 0 turns this off.",
                value = settings.idleTimeout,
                max = 600,
                step = 1,
                format = { if (it == 0) "Off" else "$it s" },
                onChange = { v -> vm.update { it.copy(idleTimeout = v) } },
            )

            NumberSetting(
                title = "Max seconds per video in attract mode",
                note = "0 plays each video to the end.",
                value = settings.maxSeconds,
                max = 600,
                step = 1,
                format = { if (it == 0) "To the end" else "$it s" },
                onChange = { v -> vm.update { it.copy(maxSeconds = v) } },
            )

            NumberSetting(
                title = "Seconds per photo in attract mode",
                note = "While a guest is interacting, a photo stays up until it is swiped away.",
                value = settings.photoSeconds,
                min = 1,
                max = 600,
                step = 1,
                format = { "$it s" },
                onChange = { v -> vm.update { it.copy(photoSeconds = v) } },
            )

            SettingCard(title = "Shuffle") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Play in random order instead of filename order.",
                        color = Muted,
                        fontSize = 18.sp,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = settings.shuffle,
                        onCheckedChange = { on -> vm.update { it.copy(shuffle = on) } },
                        modifier = Modifier.padding(horizontal = 24.dp).scale(1.5f),
                    )
                }
            }

            NumberSetting(
                title = "Volume",
                note = null,
                value = settings.volume,
                max = 100,
                step = 5,
                format = { "$it%" },
                onChange = { v -> vm.update { it.copy(volume = v) } },
            )

            SettingCard(title = "Video and photo scaling") {
                Text(
                    "Fill crops videos and photos to cover the screen. Fit shows all of each one with black bars.",
                    color = Muted,
                    fontSize = 18.sp,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ChoiceButton("Fill", selected = settings.fill) { vm.update { it.copy(fill = true) } }
                    ChoiceButton("Fit", selected = !settings.fill) { vm.update { it.copy(fill = false) } }
                }
            }

            SettingCard(title = "Orientation") {
                val modes = OrientationMode.values().toList()
                for (pair in modes.chunked(2)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        for (mode in pair) {
                            ChoiceButton(mode.label, selected = settings.orientation == mode) {
                                vm.update { it.copy(orientation = mode) }
                            }
                        }
                    }
                }
            }

            SettingCard(title = "Admin PIN") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    FilledTonalButton(
                        onClick = {
                            pinResult = null
                            pinPadMessage = null
                            firstPin = ""
                            pinStep = 1
                        },
                        modifier = Modifier.height(64.dp),
                    ) {
                        Text("Change PIN", fontSize = 20.sp)
                    }
                    val result = pinResult
                    if (result != null) Text(result, color = Muted, fontSize = 18.sp)
                }
            }

            Spacer(Modifier.height(4.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = actions.openAndroidSettings, modifier = Modifier.weight(1f).height(72.dp)) {
                    Text("Open Android settings", fontSize = 20.sp, textAlign = TextAlign.Center)
                }
                OutlinedButton(onClick = actions.exitApp, modifier = Modifier.weight(1f).height(72.dp)) {
                    Text("Exit app", fontSize = 20.sp)
                }
            }
            Button(onClick = { vm.closeSettings() }, modifier = Modifier.fillMaxWidth().height(72.dp)) {
                Text("Back to feed", fontSize = 22.sp)
            }
        }
    }

    if (browsing) {
        FolderBrowser(
            onPick = { path ->
                browsing = false
                vm.setMediaFolder(path)
            },
            onCancel = { browsing = false },
        )
    }

    if (pinStep != 0) {
        key(pinStep) {
            PinPad(
                title = if (pinStep == 1) "New PIN (4 to 8 digits)" else "Enter the new PIN again",
                message = pinPadMessage,
                onCancel = { pinStep = 0 },
                onSubmit = { entered ->
                    if (pinStep == 1) {
                        if (entered.length in 4..8) {
                            firstPin = entered
                            pinPadMessage = null
                            pinStep = 2
                        } else {
                            pinPadMessage = "The PIN must be 4 to 8 digits."
                        }
                    } else {
                        if (entered == firstPin) {
                            vm.update { it.copy(pin = entered) }
                            pinResult = "PIN changed."
                        } else {
                            pinResult = "The two entries did not match. PIN not changed."
                        }
                        pinStep = 0
                    }
                },
            )
        }
    }
}

@Composable
private fun SettingCard(title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Medium)
        content()
    }
}

/** A [min]..[max] value with a slider for coarse changes and - / + buttons for exact ones. */
@Composable
private fun NumberSetting(
    title: String,
    note: String?,
    value: Int,
    max: Int,
    step: Int,
    min: Int = 0,
    format: (Int) -> String,
    onChange: (Int) -> Unit,
) {
    var local by remember(value) { mutableIntStateOf(value) }
    SettingCard(title = title) {
        if (note != null) Text(note, color = Muted, fontSize = 18.sp)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StepButton("-") {
                val v = (local - step).coerceIn(min, max)
                local = v
                onChange(v)
            }
            Slider(
                value = local.toFloat(),
                onValueChange = { local = it.roundToInt().coerceIn(min, max) },
                onValueChangeFinished = { onChange(local) },
                valueRange = min.toFloat()..max.toFloat(),
                modifier = Modifier.weight(1f).height(64.dp),
            )
            StepButton("+") {
                val v = (local + step).coerceIn(min, max)
                local = v
                onChange(v)
            }
            Text(
                format(local),
                color = Color.White,
                fontSize = 22.sp,
                textAlign = TextAlign.End,
                modifier = Modifier.width(130.dp),
            )
        }
    }
}

@Composable
private fun StepButton(label: String, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        modifier = Modifier.size(72.dp),
        shape = RoundedCornerShape(16.dp),
    ) {
        Text(label, fontSize = 28.sp)
    }
}

@Composable
private fun RowScope.ChoiceButton(label: String, selected: Boolean, onClick: () -> Unit) {
    val modifier = Modifier.weight(1f).height(72.dp)
    if (selected) {
        Button(onClick = onClick, modifier = modifier) {
            Text(label, fontSize = 20.sp, textAlign = TextAlign.Center)
        }
    } else {
        OutlinedButton(onClick = onClick, modifier = modifier) {
            Text(label, fontSize = 20.sp, textAlign = TextAlign.Center)
        }
    }
}
