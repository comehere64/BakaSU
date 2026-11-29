package org.bakasu.bakasu.ui.screen.main

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bakasu.bakasu.ui.util.CalculatorLauncher

/**
 * 隐藏入口：在首页状态列表底部连点 5 次，弹出网页端。
 *
 * 做成不可见区域而不是可见卡片，是为了不破坏"管理器看起来就是个普通管理器"。
 * 所有 root 操作都在 IO 线程跑，避免卡住 UI。
 */
@Composable
fun WebUiEntryHost() {
    val context = LocalContext.current
    var taps by remember { mutableIntStateOf(0) }
    var show by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var installed by remember { mutableStateOf(false) }
    var hasCode by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(10.dp)
            .clickable {
                taps += 1
                if (taps >= 5) {
                    taps = 0
                    code = ""
                    message = ""
                    show = true
                }
            },
    )

    if (!show) return

    LaunchedEffect(show) {
        withContext(Dispatchers.IO) {
            installed = CalculatorLauncher.isInstalled(context)
            hasCode = CalculatorLauncher.trigger(context).isNotEmpty()
        }
    }

    AlertDialog(
        onDismissRequest = { show = false },
        title = { Text("网页端") },
        text = {
            Column {
                Text(
                    if (hasCode) "已设置暗码：在计算器里输入暗码后按 = 进入"
                    else "还没设置暗码。设置后，在计算器里输入并按 = 就会打开网页端。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = code,
                    onValueChange = { input -> code = input.filter(Char::isDigit) },
                    label = { Text("暗码（数字）") },
                    singleLine = true,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Text(
                    if (installed) "计算器启动器：已安装" else "计算器启动器：未安装",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 8.dp),
                )
                if (message.isNotEmpty()) {
                    Text(
                        message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && code.isNotEmpty(),
                onClick = {
                    busy = true
                    CalculatorLauncher.setTrigger(context, code)
                        .onSuccess {
                            hasCode = true
                            message = "暗码已设置"
                        }
                        .onFailure { message = it.message ?: "设置失败" }
                    busy = false
                },
            ) { Text("设置暗码") }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        CalculatorLauncher.openWebUi(context)
                            .onSuccess { url ->
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                }
                                message = "已打开 $url"
                            }
                            .onFailure { message = it.message ?: "启动失败" }
                        busy = false
                    },
                ) { Text("打开") }

                TextButton(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        if (installed) {
                            CalculatorLauncher.uninstall(context)
                                .onSuccess { installed = false }
                                .onFailure { message = it.message ?: "卸载失败" }
                        } else {
                            CalculatorLauncher.install(context)
                                .onSuccess { installed = true }
                                .onFailure { message = it.message ?: "安装失败" }
                        }
                        busy = false
                    },
                ) { Text(if (installed) "卸载计算器" else "安装计算器") }
            }
        },
    )
}
