package org.bakasu.bakasu.ui.util

import android.content.Context
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.ShellUtils
import org.bakasu.bakasu.data.shell.KsuCliRepository
import java.io.File

/**
 * 计算器启动器：把网页端的入口藏进一个看起来普通的计算器里。
 *
 * 计算器 APK 内置在 assets 里，包名固定为 com.deskc.calcu。装好后在计算器里
 * 输入暗码再按 `=`，它会读 /data/adb/ksu/state/webui.trigger 比对，一致就拉起
 * ksud webui 并把页面打开。
 *
 * 这些路径和 BakaSU 的 defs 一致（WORKING_DIR = /data/adb/ksu/，STATE_DIR = state/）。
 */
object CalculatorLauncher {
    private fun String.q(): String = "'" + replace("'", "'\\''") + "'"

    /** 计算器 APK 自己声明的包名；不做随机化，保持"普通第三方计算器"的样子。 */
    const val TEMPLATE_PACKAGE: String = "com.deskc.calcu"

    private const val ASSET = "calculator.apk"
    private const val STAGED_APK = "/data/local/tmp/calculator-stage.apk"
    private const val PREFS = "calculator_launcher"
    private const val PREF_PACKAGE = "installed_package"

    /** 已装包名，给网页端的"一键隐藏应用列表"用。 */
    private const val PACKAGE_FILE = "/data/adb/ksu/state/calculator.pkg"

    /** 计算器比对的暗码，纯数字。 */
    private const val TRIGGER_FILE = "/data/adb/ksu/state/webui.trigger"

    /** ColorOS 安全中心：root 静默安装会被判成恶意并被清掉，安装窗口内临时停用。 */
    private const val GUARD_PACKAGE = "com.coloros.securityguard"

    private fun shell(context: Context): Shell = KsuCliRepository(context).getRootShell()

    /** 执行一条命令，返回 (退出码, 输出)。 */
    private fun run(context: Context, cmd: String): Pair<Int, String> {
        val result = shell(context).newJob().add(cmd).exec()
        return result.code to result.out.joinToString("\n")
    }

    private fun fastCmd(context: Context, cmd: String): String =
        ShellUtils.fastCmd(shell(context), cmd)

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun remembered(context: Context): String? =
        prefs(context).getString(PREF_PACKAGE, null)

    private fun remember(context: Context, pkg: String) {
        prefs(context).edit().putString(PREF_PACKAGE, pkg).apply()
    }

    fun isInstalled(context: Context): Boolean = runCatching {
        val pkg = remembered(context) ?: TEMPLATE_PACKAGE
        fastCmd(context, "pm path ${pkg.q()}").contains("package:")
    }.getOrDefault(false)

    /** 把内置计算器装上（覆盖安装），并记下包名。 */
    fun install(context: Context): Result<Unit> = runCatching {
        val staged = File(context.cacheDir, ASSET)
        context.assets.open(ASSET).use { input ->
            staged.outputStream().use { output -> input.copyTo(output) }
        }

        val sh = shell(context)
        // pm 读不到应用私有 cache，先挪到可读位置
        run(context, "cp ${staged.absolutePath.q()} ${STAGED_APK.q()} && chmod 644 ${STAGED_APK.q()}")

        val guardEnabled = fastCmd(context, "pm list packages -e $GUARD_PACKAGE").contains(GUARD_PACKAGE)
        if (guardEnabled) {
            run(context, "pm disable-user --user 0 $GUARD_PACKAGE")
        }
        val install = try {
            run(context, "pm install -r -d ${STAGED_APK.q()}")
        } finally {
            if (guardEnabled) {
                run(context, "pm enable $GUARD_PACKAGE")
            }
        }
        require(install.first == 0 && !install.second.contains("Failure")) {
            install.second.ifBlank { "安装失败" }
        }

        remember(context, TEMPLATE_PACKAGE)
        run(context, "mkdir -p /data/adb/ksu/state && printf '%s' ${TEMPLATE_PACKAGE.q()} > ${PACKAGE_FILE.q()}")
        Unit
    }

    /** 卸载计算器并清掉记录。 */
    fun uninstall(context: Context): Result<Unit> = runCatching {
        val pkg = remembered(context) ?: TEMPLATE_PACKAGE
        run(context, "pm uninstall ${pkg.q()}")
        run(context, "rm -f ${PACKAGE_FILE.q()}")
        prefs(context).edit().remove(PREF_PACKAGE).apply()
        Unit
    }

    /** 读当前暗码；没设过返回空串。 */
    fun trigger(context: Context): String = runCatching {
        fastCmd(context, "cat ${TRIGGER_FILE.q()} 2>/dev/null").trim()
    }.getOrDefault("")

    /** 写暗码。空串表示清除（此时计算器按 `=` 不会启动网页端）。 */
    fun setTrigger(context: Context, code: String): Result<Unit> = runCatching {
        val clean = code.trim()
        require(clean.isEmpty() || clean.all(Char::isDigit)) { "暗码只能是数字" }
        run(context, "mkdir -p /data/adb/ksu/state")
        val cmd = if (clean.isEmpty()) {
            "rm -f ${TRIGGER_FILE.q()}"
        } else {
            "printf '%s' ${clean.q()} > ${TRIGGER_FILE.q()} && chmod 600 ${TRIGGER_FILE.q()}"
        }
        run(context, cmd)
        Unit
    }

    /** 直接用浏览器打开网页端（后台起服务）。 */
    fun openWebUi(context: Context): Result<String> = runCatching {
        val out = fastCmd(
            context,
            "mkdir -p /data/adb/ksu/state; " +
                "rm -f /data/adb/ksu/state/webui.port; " +
                "/data/adb/ksud webui --daemon --idle-timeout 1800 >/dev/null 2>&1; " +
                "i=0; while [ \$i -lt 50 ] && [ ! -s /data/adb/ksu/state/webui.port ]; do sleep 0.1; i=\$((i+1)); done; " +
                "printf 'P%s\\nT%s\\n' \"\$(cat /data/adb/ksu/state/webui.port 2>/dev/null)\" \"\$(cat /data/adb/ksu/state/webui.token 2>/dev/null)\""
)
        val port = out.lines().firstOrNull { it.startsWith("P") }?.drop(1)?.trim().orEmpty()
        val token = out.lines().firstOrNull { it.startsWith("T") }?.drop(1)?.trim().orEmpty()
        require(port.isNotEmpty()) { "端口没起来" }
        if (token.isEmpty()) "http://127.0.0.1:$port" else "http://127.0.0.1:$port/$token"
    }
}
