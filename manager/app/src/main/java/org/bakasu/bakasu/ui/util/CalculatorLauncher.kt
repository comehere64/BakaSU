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
 *   4. 授予 root（JNI，与上游 KernelSU 同一条路径）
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
        val pkg = remembered(context) ?: readPackageFile(context) ?: return@runCatching false
        pkg.isNotBlank() && fastCmd(context, "pm path ${pkg.q()}").contains("package:")
    }.getOrDefault(false)

    /** 装一个新的随机包名计算器；旧的那个先卸掉。 */
    fun install(context: Context): Boolean = runCatching {
        // 1) 清掉上一次的身份（有就卸，没有就跳过）
        (remembered(context) ?: readPackageFile(context))?.takeIf { it.isNotBlank() }?.let { old ->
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

        val ok = output.contains("Success", ignoreCase = true) &&
            !output.contains("Failure", ignoreCase = true)
        if (ok) {
            // 5) 先写包名，再授 root
            remember(context, pkg)
            exec(context, "mkdir -p /data/adb/ksu/state && printf '%s\\n' ${pkg.q()} > ${PACKAGE_FILE.q()}")
            grantRoot(context, pkg)
        }
        ok
    }.getOrDefault(false)

    fun uninstall(context: Context): Boolean = runCatching {
        // prefs 可能没记录（清过应用数据/换了管理器），但 state 文件或包还在。
        // 以前这里直接 return false，结果是包卸不掉、文件也不清，开关看起来永远关不上。
        val pkg = remembered(context)
            ?: readPackageFile(context)
            ?: return@runCatching false
        var removed = true
        if (pkg.isNotBlank() && fastCmd(context, "pm path ${pkg.q()}").contains("package:")) {
            removed = !fastCmd(context, "pm uninstall ${pkg.q()}")
                .contains("Failure", ignoreCase = true)
        }
        exec(context, "rm -f ${PACKAGE_FILE.q()}")
        prefs(context).edit().remove(PREF_PACKAGE).apply()
        // 注意：不动 /data/adb/ksu/hide_manager，两者是独立开关
        removed
    }.getOrDefault(false)

    /** state 文件里记录的包名，prefs 丢了的时候用它兜底。 */
    private fun readPackageFile(context: Context): String? = runCatching {
        fastCmd(context, "cat ${PACKAGE_FILE.q()} 2>/dev/null").trim().ifEmpty { null }
    }.getOrNull()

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

    /**
     * 授予 root。先走和原版完全相同的 getAppProfile().copy(allowSu = true)，
     * 失败再显式构造一个字段齐全的 Profile（域写死 u:r:ksu:s0），两条都是 JNI。
     * 结果追加到 /data/adb/ksu/state/calculator.grant.log，方便排查。
     */
    private fun grantRoot(context: Context, pkg: String) {
        val info = awaitInstalled(context, pkg)
        if (info == null) {
            note(context, "pkg=$pkg notVisible")
            return
        }
        val uid = info.uid
        var detail = ""
        repeat(5) { attempt ->
            val byCopy = runCatching {
                val current = Natives.getAppProfile(pkg, uid)
                detail = "ctx=${current.context} before=${current.allowSu}"
                Natives.setAppProfile(current.copy(allowSu = true))
            }.getOrDefault(false)
            if (byCopy) {
                note(context, "pkg=$pkg uid=$uid attempt=$attempt copy=true $detail")
                return
            }
            val byExplicit = runCatching {
                Natives.setAppProfile(
                    Natives.Profile(
                        name = pkg,
                        currentUid = uid,
                        allowSu = true,
                        context = "u:r:ksu:s0",
                        flags = 1L,
                    ),
                )
            }.getOrDefault(false)
            note(context, "pkg=$pkg uid=$uid attempt=$attempt copy=false explicit=$byExplicit $detail")
            if (byExplicit) return
            Thread.sleep(300)
        }
        note(context, "pkg=$pkg uid=$uid giveup")
    }

    /** 诊断用：结果写进 state 目录，logcat 缓冲区留不住。 */
    private fun note(context: Context, line: String) {
        val ts = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
            .format(java.util.Date())
        val payload = "$ts $line"
        runCatching {
            fastCmd(
                context,
                "mkdir -p /data/adb/ksu/state && printf '%s\\n' " + payload.q() +
                    " >> /data/adb/ksu/state/calculator.grant.log",
            )
        }
    }

    /** 等 PackageManager 认得这个刚装上的包。 */
    private fun awaitInstalled(context: Context, pkg: String): android.content.pm.ApplicationInfo? {
        repeat(10) {
            val info = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.packageManager.getApplicationInfo(
                        pkg,
                        PackageManager.ApplicationInfoFlags.of(0),
                    )
                } else {
                    @Suppress("DEPRECATION")
                    context.packageManager.getApplicationInfo(pkg, 0)
                }
            }.getOrNull()
            if (info != null) return info
            Thread.sleep(200)
        }
        return null
    }
}
