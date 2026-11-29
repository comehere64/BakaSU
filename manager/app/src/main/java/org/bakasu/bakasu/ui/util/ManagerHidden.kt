package org.bakasu.bakasu.ui.util

import com.topjohnwu.superuser.ShellUtils
import org.bakasu.bakasu.data.shell.KsuCliRepository
import android.content.Context

/**
 * 去掉「隐藏管理器」的伪装标记。
 *
 * 首页「版本信息」连点 5 次、输入正确密码后调用：伪装开着的时候设置页里没有开关可关，
 * 打开网页端的计算器也可能已经被卸载，这是不依赖两者的回归路径。
 */
fun clearManagerHidden(context: Context) {
    runCatching {
        ShellUtils.fastCmd(
            KsuCliRepository(context).getRootShell(),
            "rm -f /data/adb/ksu/hide_manager",
        )
    }
}

/** 写「隐藏管理器」标记；只动标记文件，不改权限判定与内核状态。 */
fun setManagerHidden(context: Context, hidden: Boolean) {
    val cmd = if (hidden) {
        "mkdir -p /data/adb/ksu && : > /data/adb/ksu/hide_manager"
    } else {
        "rm -f /data/adb/ksu/hide_manager"
    }
    runCatching { ShellUtils.fastCmd(KsuCliRepository(context).getRootShell(), cmd) }
}

/**
 * 判断输入是不是计算器那串暗码。
 *
 * 和计算器读的是同一个文件，只需要记一个密码。文件没写过时回退到内置默认值，
 * 否则从没设过暗码的设备就再也解不开伪装了。
 */
fun matchesTriggerCode(context: Context, typed: String): Boolean {
    val clean = typed.filter { it.isDigit() }
    if (clean.isEmpty()) return false
    val stored = runCatching {
        ShellUtils.fastCmd(
            KsuCliRepository(context).getRootShell(),
            "cat /data/adb/ksu/state/webui.trigger 2>/dev/null",
        )
    }.getOrDefault("").filter { it.isDigit() }
    return clean == stored.ifEmpty { "1234" }
}
