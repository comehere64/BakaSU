package org.bakasu.bakasu.ui.screen.main

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bakasu.bakasu.ui.util.CalculatorLauncher

data class CalculatorLauncherState(
    val installed: Boolean,
    val dialogShown: Boolean,
    val codeText: String,
    val onDialogShownChange: (Boolean) -> Unit,
    val onCodeChange: (String) -> Unit,
    val onToggle: (Boolean) -> Unit,
    val onConfirm: () -> Unit,
)

@Composable
fun rememberCalculatorLauncherState(): CalculatorLauncherState {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var installed by remember { mutableStateOf(false) }
    var dialogShown by remember { mutableStateOf(false) }
    var codeText by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            installed = CalculatorLauncher.isInstalled(context)
        }
    }

    return CalculatorLauncherState(
        installed = installed,
        dialogShown = dialogShown,
        codeText = codeText,
        onDialogShownChange = { dialogShown = it },
        onCodeChange = { codeText = it },
        onToggle = { enable ->
            if (enable) {
                scope.launch {
                    codeText = withContext(Dispatchers.IO) {
                        CalculatorLauncher.readTriggerCode(context)
                    }.ifEmpty { CalculatorLauncher.DEFAULT_TRIGGER_CODE }
                    dialogShown = true
                }
            } else {
                scope.launch {
                    installed = withContext(Dispatchers.IO) {
                        CalculatorLauncher.uninstall(context)
                        CalculatorLauncher.isInstalled(context)
                    }
                }
            }
        },
        onConfirm = {
            dialogShown = false
            scope.launch {
                installed = withContext(Dispatchers.IO) {
                    CalculatorLauncher.setTriggerCode(context, codeText)
                    CalculatorLauncher.install(context)
                    CalculatorLauncher.isInstalled(context)
                }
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
                Text("在计算器里输入这串数字再按 = 就会打开网页管理器。只能填数字；留空表示用内置的默认值。")
                OutlinedTextField(
                    value = state.codeText,
                    onValueChange = { typed: String -> state.onCodeChange(typed.filter { it.isDigit() }) },
                    singleLine = true,
                    label = { Text("密码") },
                    modifier = Modifier
                        .padding(top = 12.dp)
                        .fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton(onClick = { state.onConfirm() }) { Text("确定") } },
        dismissButton = { TextButton(onClick = { state.onDialogShownChange(false) }) { Text("取消") } },
    )
}
