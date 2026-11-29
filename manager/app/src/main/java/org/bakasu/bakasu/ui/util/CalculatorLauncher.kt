package org.bakasu.bakasu.ui.util

import android.content.Context
import android.os.Build
import android.widget.Toast
import com.topjohnwu.superuser.ShellUtils
import org.bakasu.bakasu.data.shell.KsuCliRepository
import java.io.File

/**
 * 计算器启动器：完全适配 BakaSU 的实现。
 *
 * 关键修正（相较 KernelSU 原作）：
 * 1. 不使用 LauncherRenamer（BakaSU 固定包名 com.deskc.calcu）
 * 2. 用 KsuCliRepository 进行 shell 管理，而非直接操作 Shell.Builder
 * 4. 隐藏/取消隐藏操作使用 BakaSU 自有路径
 * 5. 固定默认暗码 1234
 * 6. 安装时不使用 LauncherRenamer，直接固定包名覆盖
 */
object CalculatorLauncher {

    private fun String.q(): String = "'" + replace("'", "'\\''") + "'"

    /** 固定包名，BakaSU 版不随机换包 */
    private const val APP_PACKAGE = "com.deskc.calcu"

    /** assets 里的计算器 APK */
    private const val ASSET = "calculator.apk"
    private const val STAGED_APK = "/data/local/tmp/calculator-stage.apk"
    private const val PREFS = "calculator_launcher"
    private const val PREF_PACKAGE = "installed_package"

    /** 触发码文件 */
    private const val TRIGGER_FILE = "/data/adb/ksu/state/webui.trigger"

    /** 隐藏管理器标记文件 */
    private const val HIDE_MARKER = "/data/adb/ksu/hide_manager"

    /** 使用的默认暗码 */
    private val DEFAULT_TRIGGER_CODE = "1234"

    /** 获取 root shell（通过 KsuCliRepository，适配 BakaSU） */
    private fun getRootShell(context: Context): Shell = 
        /* BakaSU 环境下，通过 KsuCliRepository 获取 */
        KsuCliRepository(context).getRootShell()

    /** 获取 ColorOS 安全中心的状态 */
    private val GUARD_PACKAGE get() = "com.coloros.securityguard"

    /** ---------- 公共 API ---------- */

    /** 查询计算器是否已安装 */
    fun isInstalled(context: Context): Boolean = runCatching {
        val pkg = remembered(context) ?: APP_PACKAGE
        ShellUtils.fastCmd(getRootShell(context), "pm path ${pkg.q()}").exec().out.any { it.contains("package:") }
    }.getOrDefault(false)

    /** 记住已安装的包名 */
    private fun remember(context: Context, pkg: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(PREF_PACKAGE, pkg).apply()
    }

    /** ---------- 安装/卸载 ---------- */

    /** 安装/覆盖计算器（BakaSU 逻辑） */
    fun install(context: Context): Boolean = runCatching {
        val staged = File(context.cacheDir, ASSET)
        context.assets.open(ASSET).use { input ->
            staged.outputStream().use { output -> input.copyTo(output) }
        }

        /* 1. 先把 APK 复制到可读位置 */
        getRootShell(context).newJob()
            .add("cp ${staged.absolutePath.q()} ${STAGED_APK.q()} && chmod 644 ${STAGED_APK.q()}")
            .exec()

        /* 2. ColorOS 安全中心的逻辑：安装窗口内临时禁用 */
        val guardEnabled = ShellUtils.fastCmd(getRootShell(context), "pm list packages -e $GUARD_PACKAGE")
            .exec().out.any { it.contains(GUARD_PACKAGE) }
        if (guardEnabled) {
            getRootShell(context).newJob().add("pm disable-user --user 0 $GUARD_PACKAGE").exec()
        }

        /* 3. BakaSU 方式：直接 pm install -r -d */
        val install = try {
            getRootShell(context).newJob().add("pm install -r -d ${STAGED_APK.q()}").exec()
        } finally {
            if (guardEnabled) {
                getRootShell(context).newJob().add("pm enable $GUARD_PACKAGE").exec()
            }
        }
        /* 返回 Boolean，原作 KernelSU 是 Boolean，这里保持一致 */
        val success = install.first == 0 && !install.second.contains("Failure")
        return success
    }

    /** 卸载计算器 */
    fun uninstall(context: Context): Boolean = runCatching {
        val pkg = remembered(context) ?: APP_PACKAGE
        /* 卸载 + 清记录 */
        getRootShell(context).newJob().add("pm uninstall ${pkg.q()}").exec()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(PREF_PACKAGE).apply()
        /* 关键：删除触发码文件 */
        getRootShell(context).newJob().add("rm -f ${TRIGGER_FILE}").exec()
        /* 关键：删除隐藏管理器标记，回归可见状态 */
        clearManagerHidden(context)
        return true
    }

    /** ---------- 触发码相关 ---------- */

    /** 写入暗码（只接受数字），如果是空字符串则清除 */
    fun setTriggerCode(context: Context, code: String): Boolean {
        val clean = code.filter { it.isDigit() }
        if (clean.isEmpty()) {
            /* 清除触发码，删除文件 */
            return runCatching {
                getRootShell(context).newJob().add("rm -f ${TRIGGER_FILE}").exec()
            }.first == 0
        }
        /* 写入触发码到文件，带换行符 */
        return runCatching {
            getRootShell(context).newJob()
                .add("printf '%s\\n' ${clean.q()} > ${TRIGGER_FILE.q()} && chmod 600 ${TRIGGER_FILE.q()}")
                .exec()
        }
    }

    /** 匹配暗码是否正确 */
    fun matchesTriggerCode(context: Context, typed: String): Boolean {
        val clean = typed.filter { it.isDigit() }
        if (clean.isEmpty()) return false
        /* 读取文件内容 */
        val stored = runCatching {
            ShellUtils.fastCmd(getRootShell(context), "cat ${TRIGGER_FILE.q()} 2>/dev/null")
        }.getOrDefault("").filter { it.isDigit() }
        /* 如果文件从未写过，回退默认暗码 1234 */
        return clean == stored.ifEmpty { "1234" }
    }

    /** ---------- 隐藏管理器相关 ---------- */

    /** 取消隐藏管理器（删除伪装标记） */
    fun clearManagerHidden(context: Context) {
        /* 删除 /data/adb/ksu/hide_manager 标记 */
        /* 该操作会让设置页里出现开关来关闭隐藏 */
        try {
            getRootShell(context).newJob().add("rm -f ${HIDE_MARKER}").exec()
        } catch (_: Exception) {
            /* 若路径不存在或权限不足静默处理，防止主流程 crash */
        }
    }

    /** 设置隐藏管理器 */
    fun setManagerHidden(context: Context, hidden: Boolean) {
        val cmd = if (hidden) {
            "mkdir -p /data/adb/ksu && : > /data/adb/ksu/hide_manager"
        } else {
            "rm -f /data/adb/ksu/hide_manager"
        }
        /* 写入/删除 /data/adb/ksu/hide_manager 标记 */
        getRootShell(context).newJob().add(cmd).exec()
    }

    /** ---------- 工具函数 ---------- */

    /** 获取 root shell（通过 KsuCliRepository，适配 BakaSU） */
    private fun getRootShell(context: Context): Shell = 
        /* BakaSU 环境下，通过 KsuCliRepository 获取 */
        KsuCliRepository(context).getRootShell()

    /** ColorOS 安全中心包名 */
    private val GUARD_PACKAGE get() = "com.coloros.securityguard"
