package org.bakasu.bakasu.ui.util

import android.content.Context
import com.topjohnwu.superuser.ShellUtils
import org.bakasu.bakasu.data.shell.KsuCliRepository

/**
 * 隐藏管理器状态的恢复入口。
 *
 * 首页「版本信息」连点五次后调用：伪装开着的时候设置页是进不去的，
 * 开网页端的计算器也可能已经被卸载 —— 这条是不依赖两者的退路。
 */
fun clearManagerHidden(context: Context) {
    runCatching {
        ShellUtils.fastCmd(KsuCliRepository(context).getRootShell(), "rm -f /data/adb/ksu/hide_manager")
    }
}

/** 开关隐藏管理器状态：只写标记文件，不改任何权限判定与内核状态。 */
fun setManagerHidden(context: Context, hidden: Boolean) {
    val cmd = if (hidden) {
        "mkdir -p /data/adb/ksu && : > /data/adb/ksu/hide_manager"
    } else {
        "rm -f /data/adb/ksu/hide_manager"
    }
    runCatching { ShellUtils.fastCmd(KsuCliRepository(context).getRootShell(), cmd) }
}

/**
 * [typed] 是否就是计算器收到的那串暗码。
 *
 * 读的是计算器同一个文件，所以只需要记一个密码。文件从未写过时回退到内置默认值，
 * 否则没设过暗码的设备就永远解不开伪装了。
 */
fun matchesTriggerCode(context: Context, typed: String): Boolean {
    val clean = typed.filter { it.isDigit() }
    if (clean.isEmpty()) {
        return false
    }
    val stored = runCatching {
        ShellUtils.fastCmd(
            KsuCliRepository(context).getRootShell(),
            "cat /data/adb/ksu/state/webui.trigger 2>/dev/null",
        )
    }.getOrDefault("").filter { it.isDigit() }
    return clean == stored.ifEmpty { "1234" }
}

/**
 * 网页端的「隐藏管理器」开关是否打开。
 *
 * 标记文件在 /data/adb 下，只有 root 读得到；读失败一律当作没隐藏，
 * 否则一次 shell 异常就会让管理器永久显示成未安装。
 */
fun isManagerHidden(context: Context): Boolean = runCatching {
    ShellUtils.fastCmd(
        KsuCliRepository(context).getRootShell(),
        "test -f /data/adb/ksu/hide_manager && echo 1",
    ).trim() == "1"
}.getOrDefault(false)
