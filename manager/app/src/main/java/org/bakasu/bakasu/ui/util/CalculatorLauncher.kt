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
 * 每次安装都换一个新的随机包名（模板 com.deskc.calcu 重写成 com.xxxxx.yyyyy，
 * 用 assets 里的 calculator-signing.jks 在设备上重签），这样两次安装不是同一个 app。
 *
 * 安装顺序（按需求）：
 *   1. 读 /data/adb/ksu/state/calculator.pkg 里记的旧包名
 *   2. 旧包还在 → 先卸载，再删记录
 *   3. 写新包名 → 安装新 APK
 *   4. 授予 root（先 ksud，再 JNI 兜底）
 *   旧包不存在就直接跳到第 3 步。
 */
object CalculatorLauncher {
    private fun String.q(): String = "'" + replace("'", "'\\''") + "'"

    /** 模板 APK 自己声明的包名，随机包名在它基础上生成（长度必须一致）。 */
    private const val TEMPLATE_PACKAGE = "com.deskc.calcu"
    private const val ASSET = "calculator.apk"
    private const val STAGED_APK = "/data/local/tmp/calculator-stage.apk"
    private const val PREFS = "calculator_launcher"
    private const val PREF_PACKAGE = "installed_package"

    /** 当前安装的包名，网页端的一键隐藏会读这个文件。 */
    private const val PACKAGE_FILE = "/data/adb/ksu/state/calculator.pkg"
    /** 计算器比对的暗码。 */
    private const val TRIGGER_FILE = "/data/adb/ksu/state/webui.trigger"
    const val DEFAULT_TRIGGER_CODE = "1234"

    /** ColorOS 安全中心：root 静默安装会被判成恶意并在装完后清掉。 */
    private const val GUARD_PACKAGE = "com.coloros.securityguard"

    private fun shell(context: Context): Shell = KsuCliRepository(context).getRootShell()
    private fun fastCmd(context: Context, cmd: String): String = ShellUtils.fastCmd(shell(context), cmd)
    private fun exec(context: Context, cmd: String): Boolean = ShellUtils.fastCmdResult(shell(context), cmd)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun remembered(context: Context): String? = prefs(context).getString(PREF_PACKAGE, null)
    private fun remember(context: Context, pkg: String) {
        prefs(context).edit().putString(PREF_PACKAGE, pkg).apply()
    }

    fun isInstalled(context: Context): Boolean = runCatching {
        val pkg = remembered(context) ?: return@runCatching false
        fastCmd(context, "pm path ${pkg.q()}").contains("package:")
    }.getOrDefault(false)

    /** 装一个新的随机包名计算器；旧的那个先卸掉。 */
    fun install(context: Context): Boolean = runCatching {
        // 1) 清掉上一次的身份（有就卸，没有就跳过）
        remembered(context)?.takeIf { it.isNotBlank() }?.let { old ->
            if (fastCmd(context, "pm path ${old.q()}").contains("package:")) {
                exec(context, "pm uninstall ${old.q()}")
            }
            exec(context, "rm -f ${PACKAGE_FILE.q()}")
            prefs(context).edit().remove(PREF_PACKAGE).apply()
        }

        // 2) 生成新包名并重签模板
        val staged = File(context.cacheDir, ASSET)
        context.assets.open(ASSET).use { input ->
            staged.outputStream().use { output -> input.copyTo(output) }
        }
        val fresh = LauncherRenamer.randomPackageName()
        val patched = File(context.cacheDir, "calculator-patched.apk")
        val renamed = LauncherRenamer.rename(context, staged, patched, TEMPLATE_PACKAGE, fresh)
        val pkg = if (renamed) fresh else TEMPLATE_PACKAGE
        val apk = if (renamed) patched else staged

        // 3) pm 读不到应用私有 cache，先挪到可读位置
        exec(context, "cp ${apk.absolutePath.q()} ${STAGED_APK.q()} && chmod 644 ${STAGED_APK.q()}")

        // 4) ColorOS 安全中心在安装窗口内临时停用
        val guardEnabled = fastCmd(context, "pm list packages -e $GUARD_PACKAGE").contains(GUARD_PACKAGE)
        if (guardEnabled) exec(context, "pm disable-user --user 0 $GUARD_PACKAGE")
        val output = try {
            fastCmd(context, "pm install -r -d ${STAGED_APK.q()}")
        } finally {
            if (guardEnabled) exec(context, "pm enable $GUARD_PACKAGE")
        }

        val ok = !output.contains("Failure", ignoreCase = true)
        if (ok) {
            // 5) 先写包名，再授 root
            remember(context, pkg)
            exec(context, "mkdir -p /data/adb/ksu/state && printf '%s\\n' ${pkg.q()} > ${PACKAGE_FILE.q()}")
            grantRoot(context, pkg)
        }
        ok
    }.getOrDefault(false)

    fun uninstall(context: Context): Boolean = runCatching {
        val pkg = remembered(context) ?: return@runCatching false
        if (fastCmd(context, "pm path ${pkg.q()}").contains("package:")) {
            exec(context, "pm uninstall ${pkg.q()}")
        }
        exec(context, "rm -f ${PACKAGE_FILE.q()}")
        prefs(context).edit().remove(PREF_PACKAGE).apply()
        // 注意：不动 /data/adb/ksu/hide_manager，两者是独立开关
        true
    }.getOrDefault(false)

    fun readTriggerCode(context: Context): String = runCatching {
        fastCmd(context, "cat ${TRIGGER_FILE.q()} 2>/dev/null")
    }.getOrDefault("").filter { it.isDigit() }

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

    /** 刚装完 PackageManager 可能还没刷新，等它出现再取 uid。 */
    private fun awaitPackage(context: Context, pkg: String): android.content.pm.ApplicationInfo? {
        for (attempt in 0 until 10) {
            val info = runCatching {
                val pm = context.packageManager
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getApplicationInfo(pkg, 0)
                }
            }.getOrNull()
            if (info != null) return info
            Thread.sleep(200)
        }
        return null
    }

    private fun isGranted(pkg: String, uid: Int): Boolean =
        runCatching { Natives.getAppProfile(pkg, uid).allowSu }.getOrDefault(false)

    /**
     * 授予 root。
     *
     * 先走 ksud：它的 grant_app 会 fill_default_root_profile()，
     * 把 selinux_domain 写成 u:r:ksu:s0、flags=1。
     * 内核的 profile_valid() 要求 allow_su 时域必须非空，否则 -EINVAL，
     * 这条路能保证字段完整；JNI 那条只在 ksud 不生效时兜底。
     */
    private fun grantRoot(context: Context, pkg: String): Boolean {
        val info = awaitPackage(context, pkg) ?: return false
        val uid = info.uid
        exec(context, "/data/adb/ksud app grant ${pkg.q()} $uid")
        if (isGranted(pkg, uid)) return true
        runCatching { Natives.setAppProfile(Natives.getAppProfile(pkg, uid).copy(allowSu = true)) }
        return isGranted(pkg, uid)
    }
}
