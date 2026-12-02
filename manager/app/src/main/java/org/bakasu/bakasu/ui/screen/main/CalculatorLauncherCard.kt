package org.bakasu.bakasu.ui.screen.main

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bakasu.bakasu.ui.util.CalculatorLauncher
import org.bakasu.bakasu.ui.util.ViaLauncher

/** 二选一：入口藏进 Via，还是藏进计算器。 */
enum class LaunchTarget { Via, Calculator }

data class CalculatorLauncherState(
    val installed: Boolean,
    val dialogShown: Boolean,
    val pickerShown: Boolean,
    val codeText: String,
    val busy: Boolean,
    val onDialogShownChange: (Boolean) -> Unit,
    val onPickerShownChange: (Boolean) -> Unit,
    val onCodeChange: (String) -> Unit,
    val onToggle: (Boolean) -> Unit,
    val onConfirm: () -> Unit,
    val onPick: (LaunchTarget) -> Unit,
)

@Composable
fun rememberCalculatorLauncherState(): CalculatorLauncherState {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var installed by remember { mutableStateOf(false) }
    var dialogShown by remember { mutableStateOf(false) }
    var pickerShown by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var codeText by remember { mutableStateOf("") }

    fun refresh() {
        installed = CalculatorLauncher.isInstalled(context) || ViaLauncher.isInstalled(context)
    }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { refresh() }
    }

    return CalculatorLauncherState(
        installed = installed,
        dialogShown = dialogShown,
        pickerShown = pickerShown,
        codeText = codeText,
        busy = busy,
        onDialogShownChange = { dialogShown = it },
        onPickerShownChange = { pickerShown = it },
        onCodeChange = { codeText = it },
        onToggle = { enable ->
            if (enable) {
                scope.launch {
                    codeText =
                        withContext(Dispatchers.IO) {
                            CalculatorLauncher.readTriggerCode(context)
                        }.ifEmpty { "1234" }
                    dialogShown = true
                }
            } else {
                scope.launch {
                    busy = true
                    withContext(Dispatchers.IO) {
                        if (CalculatorLauncher.isInstalled(context)) {
                            CalculatorLauncher.uninstall(context)
                        }
                        if (ViaLauncher.isInstalled(context)) {
                            ViaLauncher.uninstall(context)
                        }
                        refresh()
                    }
                    busy = false
                }
            }
        },
        onConfirm = {
            // 密码先写下去，装哪个由紧接着的小窗决定。
            dialogShown = false
            scope.launch {
                withContext(Dispatchers.IO) {
                    CalculatorLauncher.setTriggerCode(context, codeText)
                }
                pickerShown = true
            }
        },
        onPick = { target ->
            pickerShown = false
            scope.launch {
                busy = true
                withContext(Dispatchers.IO) {
                    when (target) {
                        LaunchTarget.Via -> ViaLauncher.install(context)
                        LaunchTarget.Calculator -> CalculatorLauncher.install(context)
                    }
                    refresh()
                }
                busy = false
            }
        },
    )
}

@Composable
fun CalculatorCodeDialog(state: CalculatorLauncherState) {
    if (!state.dialogShown) return
    AlertDialog(
        onDismissRequest = { state.onDialogShownChange(false) },
        title = { Text("自定义密码") },
        text = {
            Column {
                Text("在入口里输入这串数字就会打开网页管理器。只能填数字；留空表示用内置的默认值。")
                OutlinedTextField(
                    value = state.codeText,
                    onValueChange = { typed: String -> state.onCodeChange(typed.filter { it.isDigit() }.take(16)) },
                    singleLine = true,
                    label = { Text("密码") },
                    modifier =
                        Modifier
                            .padding(top = 12.dp)
                            .fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton(onClick = { state.onConfirm() }) { Text("确定") } },
        dismissButton = { TextButton(onClick = { state.onDialogShownChange(false) }) { Text("取消") } },
    )
}

/** 密码确认后的小窗：上面 Via，下面计算器。点外面即取消，不占一行按钮。 */
@Composable
fun LaunchTargetPickerDialog(state: CalculatorLauncherState) {
    if (!state.pickerShown) return
    Dialog(
        onDismissRequest = { state.onPickerShownChange(false) },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier =
                Modifier
                    .width(150.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.shapes.large)
                    .padding(10.dp),
        ) {
            PickerRow("Via") { state.onPick(LaunchTarget.Via) }
            Spacer(Modifier.height(6.dp))
            PickerRow("计算器") { state.onPick(LaunchTarget.Calculator) }
        }
    }
}

@Composable
private fun PickerRow(title: String, onClick: () -> Unit) {
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .clickable(onClick = onClick)
                .padding(vertical = 10.dp),
    ) {
        Text(
            text = title,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleSmall,
        )
    }
}
