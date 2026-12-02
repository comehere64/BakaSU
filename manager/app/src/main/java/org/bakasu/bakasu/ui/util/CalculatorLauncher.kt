package org.bakasu.bakasu.ui.util

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.topjohnwu.superuser.ShellUtils
import java.io.File
import org.bakasu.bakasu.Natives
import org.bakasu.bakasu.data.shell.KsuCliRepository

/**
 * Manages the calculator that doubles as the way into the web UI.
 *
 * 每次安装都换一个新的随机包名（模板 com.deskc.calcu 重写成 com.xxxxx.yyyyy，
 * 用 assets 里的 calculator-signing.jks 在设备上重签）。
 * 在计算器里输入 /data/adb/ksu/state/webui.trigger 的密码再按 = 就会打开网页端。
 */
object CalculatorLauncher {
    /** 把字符串包成 shell 单引号字面量，' 用 '"'"' 断开。 */
    private fun String.q(): String = "'" + replace("'", "'\\''") + "'"

    /** The name the template APK is built with; every install gets one generated from it. */
    private const val TEMPLATE_PACKAGE = "com.deskc.calcu"

    private const val ASSET = "calculator.apk"
    private const val STAGED_APK = "/data/local/tmp/calculator-stage.apk"
    private const val PREFS = "calculator_launcher"
    private const val PREF_PACKAGE = "installed_package"

    /**
     * Where the installed name is left for everyone else: the web UI's HMA one-click reads it to
     * hide this app from other apps. The name is generated per install, so nothing on the device
     * can work it out on its own.
     */
    private const val PACKAGE_FILE = "/data/adb/ksu/state/calculator.pkg"

    /** What the calculator compares what was typed against. Digits only. */
    private const val TRIGGER_FILE = "/data/adb/ksu/state/webui.trigger"

    /** Written by the old in-app autostart switch; it pins the server to a fixed port. */
    private const val LEGACY_AUTOSTART = "/data/adb/service.d/ksu-webui.sh"

    /**
     * ColorOS 的安全中心。它把 root 静默安装判成攻击行为并弹「安全警告」，
     * 安装伪装包期间需要临时禁用，否则装不上、装上了也会被清掉。
     */
    private const val GUARD_PACKAGE = "com.coloros.securityguard"

    private fun shell(context: Context) = KsuCliRepository(context).getRootShell()

    fun isInstalled(context: Context): Boolean = runCatching {
        val pkg = remembered(context) ?: return@runCatching false
        ShellUtils.fastCmd(shell(context), "pm path ${pkg.q()}").contains("package:")
    }.getOrDefault(false)

    /** Installs the bundled calculator, replacing whatever is there. */
    fun install(context: Context): Boolean = runCatching {
        val staged = File(context.cacheDir, ASSET)
        context.assets.open(ASSET).use { input ->
            staged.outputStream().use { output -> input.copyTo(output) }
        }

        // A fresh package name on every install, the way the launcher used to get one: the
        // template is rewritten and signed here, so two installs of this app are not the same app.
        val fresh = LauncherRenamer.randomPackageName()
        val patched = File(context.cacheDir, "calculator-patched.apk")
        val renamed = LauncherRenamer.rename(context, staged, patched, TEMPLATE_PACKAGE, fresh)
        val pkg = if (renamed) fresh else TEMPLATE_PACKAGE
        val apk = if (renamed) patched else staged

        // The previous identity goes first, so a re-install does not leave two calculators behind.
        remembered(context)?.let { old ->
            runCatching { ShellUtils.fastCmd(shell(context), "pm uninstall ${old.q()}") }
        }

        // pm cannot read the app's private cache dir, so park the APK somewhere readable.
        ShellUtils.fastCmd(
            shell(context),
            "cp ${apk.absolutePath.q()} ${STAGED_APK.q()} && chmod 644 ${STAGED_APK.q()}",
        )

        // 只在安装窗口内把它停掉，装完立刻恢复，不长期削弱系统防护。
        val guardEnabled = ShellUtils.fastCmd(shell(context), "pm list packages -e $GUARD_PACKAGE")
            .contains(GUARD_PACKAGE)
        if (guardEnabled) {
            ShellUtils.fastCmd(shell(context), "pm disable-user --user 0 $GUARD_PACKAGE")
        }
        val output = try {
            ShellUtils.fastCmd(
                shell(context),
                "pm install -r ${STAGED_APK.q()}; " +
                    "rm -f ${STAGED_APK.q()} ${staged.absolutePath.q()} ${patched.absolutePath.q()}",
            )
        } finally {
            if (guardEnabled) {
                ShellUtils.fastCmd(shell(context), "pm enable $GUARD_PACKAGE")
            }
        }

        // 装失败就什么都别记：记住一个装不上的包名，下一次「关闭」会去卸一个不存在的名字，
        // 而且还会白白轮换令牌、把网页端刚打开的地址作废。
        val ok = output.contains("Success", ignoreCase = true)
        if (!ok) {
            return@runCatching false
        }

        remember(context, pkg)
        ShellUtils.fastCmd(shell(context), "printf '%s\\n' ${pkg.q()} > ${PACKAGE_FILE.q()}")
        // The calculator starts the server through su, so authorise it up front: once the Manager
        // is gone there would be nothing left to approve the request.
        grantRoot(context, pkg)
        // Fresh token for the fresh install, so an address that leaked earlier is dead.
        rotateToken(context)
        ShellUtils.fastCmd(shell(context), "rm -f ${LEGACY_AUTOSTART.q()}")

        true
    }.getOrDefault(false)

    fun uninstall(context: Context): Boolean = runCatching {
        val pkg = remembered(context) ?: TEMPLATE_PACKAGE
        // 同 Via：包名/uid 会被复用，卸载前先把 root 撤掉，别让 allowlist 留下可继承的坑。
        runCatching {
            val uid = ShellUtils.fastCmd(shell(context), "stat -c '%u' /data/data/${pkg.q()}")
                .trim()
                .toIntOrNull()
                ?: return@runCatching
            val profile = Natives.getAppProfile(pkg, uid)
            Natives.setAppProfile(profile.copy(allowSu = false))
        }
        val output = ShellUtils.fastCmd(shell(context), "pm uninstall ${pkg.q()}")
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(PREF_PACKAGE).apply()
        ShellUtils.fastCmd(shell(context), "rm -f $PACKAGE_FILE")
        output.contains("Success", ignoreCase = true)
    }.getOrDefault(false)

    /** The name generated at the last install, which is not the one the template carries. */
    private fun remembered(context: Context): String? = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(PREF_PACKAGE, null)

    private fun remember(context: Context, pkg: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(PREF_PACKAGE, pkg).apply()
    }

    /** The code in place now, or an empty string when none was ever set. */
    fun readTriggerCode(context: Context): String = runCatching {
        ShellUtils.fastCmd(shell(context), "cat ${TRIGGER_FILE.q()} 2>/dev/null")
    }.getOrDefault("").filter { it.isDigit() }

    /**
     * Writes the code the calculator watches for.
     *
     * Empty means "no code of its own": the file is removed and the calculator falls back to the
     * one baked into it at build time.
     */
    fun setTriggerCode(context: Context, code: String) {
        val clean = code.filter { it.isDigit() }.take(16)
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
            // 刚 pm install 完，本进程的 PackageManager 缓存还看不到新包，
            // 直接 getApplicationInfo 会抛 NameNotFound。uid 从 /data/data 的属主拿最稳。
            val uid = ShellUtils.fastCmd(shell(context), "stat -c '%u' /data/data/${pkg.q()}")
                .trim()
                .toIntOrNull()
                ?: installedUid(context, pkg)
                ?: return@runCatching
            val profile = Natives.getAppProfile(pkg, uid)
            Natives.setAppProfile(profile.copy(allowSu = true))
        }
    }

    private fun installedUid(context: Context, pkg: String): Int? = runCatching {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getApplicationInfo(
                pkg,
                PackageManager.ApplicationInfoFlags.of(0),
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getApplicationInfo(pkg, 0)
        }
        info.uid
    }.getOrNull()

    /**
     * 换一把令牌，让旧地址失效。
     */
    private fun rotateToken(context: Context) {
        runCatching {
            ShellUtils.fastCmd(
                shell(context),
                "${KsuCliRepository(context).getKsuDaemonPath()} webui --reset-token",
            )
        }
    }
}
