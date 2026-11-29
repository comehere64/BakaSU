package org.bakasu.bakasu.ui.util

import android.content.Context
import android.os.Build
import com.topjohnwu.superuser.ShellUtils
import org.bakasu.bakasu.Natives
import java.io.File

/**
 * 计算器启动器：把网页端的入口藏进一个看起来普通的计算器里。
 *
 * 和「启动器随机包名」不同，这个 APK 每次安装都会重新生成一个包名再用内置
 * 计算器签名密钥重签 —— 所以两次安装的管理器挂的计算器不是同一个 app。
 * 在计算器里输入 /data/adb/ksu/state/webui.trigger 里的暗码再按 = 即可打开页面。
 */
object CalculatorLauncher {
    private fun String.q(): String = "'" + replace("'", "'\\''") + "'"

    private const val TEMPLATE_PACKAGE = "com.deskc.calcu"
    private const val ASSET = "calculator.apk"
    private const val STAGED_APK = "/data/local/tmp/calculator-stage.apk"
    private const val PREFS = "calculator_launcher"
    private const val PREF_PACKAGE = "installed_package"

    /** 已装包名，给网页端「一键隐藏应用列表」读。 */
    private const val PACKAGE_FILE = "/data/adb/ksu/state/calculator.pkg"

    /** 计算器比对的暗码，只认数字。 */
    private const val TRIGGER_FILE = "/data/adb/ksu/state/webui.trigger"

    /** ColorOS 安全中心：root 静默安装会被判成恶意并被清掉，安装窗口内临时停用。 */
    private const val GUARD_PACKAGE = "com.coloros.securityguard"

    private fun shell(context: Context) =
        org.bakasu.bakasu.data.shell.KsuCliRepository(context).getRootShell()

    fun isInstalled(context: Context): Boolean = runCatching {
        val pkg = remembered(context) ?: return@runCatching false
        ShellUtils.fastCmd(shell(context), "pm path ${pkg.q()}").contains("package:")
    }.getOrDefault(false)

    /** 安装内置计算器，替换已有的那个。 */
    fun install(context: Context): Boolean = runCatching {
        val staged = File(context.cacheDir, ASSET)
        context.assets.open(ASSET).use { input ->
            staged.outputStream().use { output -> input.copyTo(output) }
        }

        // 每次安装都换一个新包名：模板在这里被重写并重签，两次安装不是同一个 app。
        val fresh = LauncherRenamer.randomPackageName()
        val patched = File(context.cacheDir, "calculator-patched.apk")
        val renamed = LauncherRenamer.rename(context, staged, patched, TEMPLATE_PACKAGE, fresh)
        val pkg = if (renamed) fresh else TEMPLATE_PACKAGE
        val apk = if (renamed) patched else staged

        // 旧身份先卸掉，重装不会留下两个计算器。
        remembered(context)?.let { old ->
            runCatching { ShellUtils.fastCmd(shell(context), "pm uninstall ${old.q()}") }
        }

        val sh = shell(context)
        // pm 读不到应用私有 cache，先挪到可读位置。
        ShellUtils.fastCmd(sh, "cp ${apk.absolutePath.q()} ${STAGED_APK.q()} && chmod 644 ${STAGED_APK.q()}")

        val guardEnabled =
            ShellUtils.fastCmd(sh, "pm list packages -e $GUARD_PACKAGE").contains(GUARD_PACKAGE)
        if (guardEnabled) {
            ShellUtils.fastCmd(sh, "pm disable-user --user 0 $GUARD_PACKAGE")
        }
        val output = try {
            ShellUtils.fastCmd(sh, "pm install -r -d ${STAGED_APK.q()}")
        } finally {
            if (guardEnabled) {
                ShellUtils.fastCmd(sh, "pm enable $GUARD_PACKAGE")
            }
        }
        if (output.contains("Success", ignoreCase = true)) {
            remember(context, pkg)
            grantRoot(context, pkg)
            ShellUtils.fastCmd(sh, "mkdir -p /data/adb/ksu/state && printf '%s' ${pkg.q()} > ${PACKAGE_FILE.q()}")
            true
        } else {
            false
        }
    }.getOrDefault(false)

    fun uninstall(context: Context): Boolean = runCatching {
        val pkg = remembered(context) ?: TEMPLATE_PACKAGE
        val out = ShellUtils.fastCmd(shell(context), "pm uninstall ${pkg.q()}")
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(PREF_PACKAGE).apply()
        ShellUtils.fastCmd(shell(context), "rm -f $PACKAGE_FILE")
        out.contains("Success", ignoreCase = true)
    }.getOrDefault(false)

    private fun remembered(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(PREF_PACKAGE, null)

    private fun remember(context: Context, pkg: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(PREF_PACKAGE, pkg).apply()
    }

    /** 当前的暗码；没设过返回空串。 */
    fun readTriggerCode(context: Context): String = runCatching {
        ShellUtils.fastCmd(shell(context), "cat ${TRIGGER_FILE.q()} 2>/dev/null")
    }.getOrDefault("").filter { it.isDigit() }

    /** 写暗码。空串表示清除，计算器回退到内置默认值。 */
    fun setTriggerCode(context: Context, code: String) {
        val clean = code.filter { it.isDigit() }
        runCatching {
            if (clean.isEmpty()) {
                ShellUtils.fastCmd(shell(context), "rm -f ${TRIGGER_FILE.q()}")
            } else {
                ShellUtils.fastCmd(
                    shell(context),
                    "printf '%s\\n' ${clean.q()} > ${TRIGGER_FILE.q()} && chmod 600 ${TRIGGER_FILE.q()}",
                )
            }
        }
    }

    private fun grantRoot(context: Context, pkg: String) {
        runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getApplicationInfo(
                    pkg,
                    android.content.pm.PackageManager.ApplicationInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getApplicationInfo(pkg, 0)
            }
            val profile = Natives.getAppProfile(pkg, info.uid)
            Natives.setAppProfile(profile.copy(allowSu = true))
        }
    }
}
