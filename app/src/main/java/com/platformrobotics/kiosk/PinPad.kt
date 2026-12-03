package com.platformrobotics.kiosk

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

private const val MAX_PIN_LENGTH = 8

/**
 * Full-screen numeric pad. Used to unlock settings and to set a new PIN.
 * With [timeoutSeconds] set, the pad cancels itself after that long without input.
 */
@Composable
fun PinPad(
    title: String,
    onSubmit: (String) -> Unit,
    onCancel: () -> Unit,
    timeoutSeconds: Int? = null,
    message: String? = null,
) {
    var entered by remember { mutableStateOf("") }
    var inputCount by remember { mutableIntStateOf(0) }
    val onCancelNow by rememberUpdatedState(onCancel)

    if (timeoutSeconds != null) {
        LaunchedEffect(inputCount) {
            delay(timeoutSeconds * 1000L)
            onCancelNow()
        }
    }

    fun press(digit: Char) {
        inputCount++
        if (entered.length < MAX_PIN_LENGTH) entered += digit
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xF2101216))
            // Swallow touches so nothing reaches the feed underneath.
            .pointerInput(Unit) { },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                title,
                color = Color.White,
                fontSize = 28.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
            if (message != null) {
                Text(message, color = Color(0xFFFFB4A9), fontSize = 20.sp, textAlign = TextAlign.Center)
            }

            // One dot per digit entered.
            Row(
                modifier = Modifier.height(36.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(entered.length) {
                    Box(Modifier.size(20.dp).background(Color.White, CircleShape))
                }
            }

            val rows = listOf("123", "456", "789")
            for (row in rows) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    for (c in row) {
                        PadKey(label = c.toString()) { press(c) }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                PadKey(label = "Del", tonal = true) {
                    inputCount++
                    entered = entered.dropLast(1)
                }
                PadKey(label = "0") { press('0') }
                PadKey(label = "OK", primary = true) {
                    inputCount++
                    onSubmit(entered)
                }
            }

            OutlinedButton(
                onClick = onCancel,
                modifier = Modifier.width(336.dp).height(64.dp),
            ) {
                Text("Cancel", fontSize = 22.sp)
            }
        }
    }
}

@Composable
private fun PadKey(
    label: String,
    primary: Boolean = false,
    tonal: Boolean = false,
    onClick: () -> Unit,
) {
    val modifier = Modifier.size(width = 101.dp, height = 96.dp)
    val shape = RoundedCornerShape(20.dp)
    if (primary) {
        Button(onClick = onClick, modifier = modifier, shape = shape) {
            Text(label, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
        }
    } else if (tonal) {
        FilledTonalButton(onClick = onClick, modifier = modifier, shape = shape) {
            Text(label, fontSize = 22.sp)
        }
    } else {
        Button(
            onClick = onClick,
            modifier = modifier,
            shape = shape,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
        ) {
            Text(label, fontSize = 32.sp, fontWeight = FontWeight.Medium)
        }
    }
}
