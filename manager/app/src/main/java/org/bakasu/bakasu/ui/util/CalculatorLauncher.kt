package org.bakasu.bakasu.ui.util

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.ShellUtils
import org.bakasu.bakasu.Natives
import org.bakasu.bakasu.data.shell.KsuCliRepository
import java.io.File

/**
 * 计算器启动器：把网页端入口藏进一个看起来普通的计算器里。
 *
 * 计算器 APK 内置在 assets，包名固定 com.deskc.calcu。装好后在计算器里输入暗码
 * 按 `=`，它会读 /data/adb/ksu/state/webui.trigger 比对，一致就拉起 ksud webui。
 *
 * 装完必须立刻授予 root（grantRoot）：计算器自己要跑 su 才能启动守护进程，
 * 少了这一步，计算器即使装上也会因为拿不到 root 而打不开网页端。
 */
object CalculatorLauncher {
    private fun String.q(): String = "'" + replace("'", "'\\''") + "'"

    private const val APP_PACKAGE = "com.deskc.calcu"
    private const val ASSET = "calculator.apk"
    private const val STAGED_APK = "/data/local/tmp/calculator-stage.apk"
    private const val PREFS = "calculator_launcher"
    private const val PREF_PACKAGE = "installed_package"

    /** 已装包名，留给网页端的一键隐藏应用列表用。 */
    private const val PACKAGE_FILE = "/data/adb/ksu/state/calculator.pkg"

    /** 计算器比对的暗码，纯数字。 */
    private const val TRIGGER_FILE = "/data/adb/ksu/state/webui.trigger"

    /** 暗码没设过时计算器会退回到它内置的这串。 */
    const val DEFAULT_TRIGGER_CODE = "1234"

    private const val GUARD_PACKAGE = "com.coloros.securityguard"

    private fun shell(context: Context): Shell = KsuCliRepository(context).getRootShell()

    private fun fastCmd(context: Context, cmd: String): String =
        ShellUtils.fastCmd(shell(context), cmd)

    /** libsu 的 fastCmdResult 返回执行是否成功。 */
    private fun exec(context: Context, cmd: String): Boolean =
        ShellUtils.fastCmdResult(shell(context), cmd)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun remembered(context: Context): String? =
        prefs(context).getString(PREF_PACKAGE, null)

    private fun remember(context: Context, pkg: String) {
        prefs(context).edit().putString(PREF_PACKAGE, pkg).apply()
    }

    fun isInstalled(context: Context): Boolean = runCatching {
        val pkg = remembered(context) ?: APP_PACKAGE
        fastCmd(context, "pm path ${pkg.q()}").contains("package:")
    }.getOrDefault(false)

    /** 装上内置计算器，并立即授予 root。 */
    fun install(context: Context): Boolean = runCatching {
        val staged = File(context.cacheDir, ASSET)
        context.assets.open(ASSET).use { input ->
            staged.outputStream().use { output -> input.copyTo(output) }
        }

        // pm 读不到应用私有 cache，先挪到可读位置
        exec(context, "cp ${staged.absolutePath.q()} ${STAGED_APK.q()} && chmod 644 ${STAGED_APK.q()}")

        // ColorOS 安全中心会把 root 静默安装判成恶意并在装完后清掉，安装窗口内临时停用
        val guardEnabled = fastCmd(context, "pm list packages -e $GUARD_PACKAGE").contains(GUARD_PACKAGE)
        if (guardEnabled) {
            exec(context, "pm disable-user --user 0 $GUARD_PACKAGE")
        }
        val output = try {
            fastCmd(context, "pm install -r -d ${STAGED_APK.q()}")
        } finally {
            if (guardEnabled) {
                exec(context, "pm enable $GUARD_PACKAGE")
            }
        }

        val ok = !output.contains("Failure")
        if (ok) {
            remember(context, APP_PACKAGE)
            exec(
                context,
                "mkdir -p /data/adb/ksu/state && printf '%s' ${APP_PACKAGE.q()} > ${PACKAGE_FILE.q()}",
            )
            // 关键：不给 root，计算器连 ksud 都起不来
            grantRoot(context, APP_PACKAGE)
            // 兜底：JNI 若被内核拒绝，用 root 走 ksud 再授一次
            exec(context, "cmd package list packages -U ${APP_PACKAGE.q()} | sed 's/.*uid://' | head -1 | xargs -n1 /data/adb/ksud app grant ${APP_PACKAGE.q()}")
            Thread.sleep(500)
            grantRoot(context, APP_PACKAGE)
        }
        ok
    }.getOrDefault(false)

    fun uninstall(context: Context): Boolean = runCatching {
        val pkg = remembered(context) ?: APP_PACKAGE
        fastCmd(context, "pm uninstall ${pkg.q()}")
        prefs(context).edit().remove(PREF_PACKAGE).apply()
        exec(context, "rm -f ${PACKAGE_FILE.q()}")
        true
    }.getOrDefault(false)

    /** 读当前暗码；没设过返回空串。 */
    fun readTriggerCode(context: Context): String = runCatching {
        fastCmd(context, "cat ${TRIGGER_FILE.q()} 2>/dev/null")
    }.getOrDefault("").filter { it.isDigit() }

    /** 写暗码；空串表示清除，让计算器退回内置默认值。 */
    fun setTriggerCode(context: Context, code: String): Boolean {
        val clean = code.filter { it.isDigit() }
        return runCatching {
            exec(context, "mkdir -p /data/adb/ksu/state")
            val cmd = if (clean.isEmpty()) {
                "rm -f ${TRIGGER_FILE.q()}"
            } else {
                "printf '%s\\n' ${clean.q()} > ${TRIGGER_FILE.q()} && chmod 600 ${TRIGGER_FILE.q()}"
            }
            exec(context, cmd)
        }.getOrDefault(false)
    }

    /**
     * 把计算器加进 root 白名单。
     *
     * 读出现有条目再改 allowSu，而不是整条覆盖：这样不会把用户后来设的
     * 其他字段（mount、umount）一起清掉。
     */
    private fun grantRoot(context: Context, pkg: String) {
        runCatching {
            val pm = context.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(pkg, 0)
            }
            val profile = Natives.getAppProfile(pkg, info.uid)
            Natives.setAppProfile(profile.copy(allowSu = true))
            val granted = runCatching { Natives.getAppProfile(pkg, info.uid).allowSu }.getOrDefault(false)
            if (!granted) {
                exec(context, "/data/adb/ksud app grant ${pkg.q()} ${info.uid}")
            }
        }
    }
}
