package org.bakasu.bakasu.ui.util

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.topjohnwu.superuser.ShellUtils
import java.io.File
import org.bakasu.bakasu.Natives
import org.bakasu.bakasu.data.shell.KsuCliRepository

/**
 * 把网页端入口藏进 Via 浏览器。
 *
 * 和计算器不同，Via 用的是固定包名 `mark.via`：主页 Logo 双击弹密码框，
 * 输对了才拉起 ksud 的网页端。包名固定意味着不能像计算器那样靠等长改名换个身份，
 * 所以这里只负责装上去（覆盖旧版）并把 root 一并授权好 —— 等管理器被删掉以后，
 * 就没有谁还能替它点「允许」了。
 */
object ViaLauncher {
    /** 固定包名，不做随机化。 */
    const val PACKAGE = "mark.via"

    private const val ASSET = "via.apk"
    private const val STAGED_APK = "/data/local/tmp/via-stage.apk"

    /** ColorOS 安全中心会把 root 静默安装判成攻击，装的时候要暂时让开。 */
    private const val GUARD_PACKAGE = "com.coloros.securityguard"

    private fun shell(context: Context) = KsuCliRepository(context).getRootShell()

    private fun String.q(): String = "'" + replace("'", "'\\''") + "'"

    fun isInstalled(context: Context): Boolean = runCatching {
        ShellUtils.fastCmd(shell(context), "pm path ${PACKAGE.q()}").contains("package:")
    }.getOrDefault(false)

    /** 装上内置的 Via，覆盖同签名的旧版。 */
    fun install(context: Context): Boolean = runCatching {
        val staged = File(context.cacheDir, ASSET)
        context.assets.open(ASSET).use { input ->
            staged.outputStream().use { output -> input.copyTo(output) }
        }

        // pm 读不到应用私有缓存，先挪到能读的地方。
        ShellUtils.fastCmd(
            shell(context),
            "cp ${staged.absolutePath.q()} ${STAGED_APK.q()} && chmod 644 ${STAGED_APK.q()}",
        )

        val guardEnabled = ShellUtils.fastCmd(shell(context), "pm list packages -e $GUARD_PACKAGE")
            .contains(GUARD_PACKAGE)
        if (guardEnabled) {
            ShellUtils.fastCmd(shell(context), "pm disable-user --user 0 $GUARD_PACKAGE")
        }

        val output = try {
            var first = ShellUtils.fastCmd(shell(context), "pm install -r ${STAGED_APK.q()}")
            // 装的是官方签名版本时会撞签名，只能先卸掉再装；Via 自己的数据（书签、标签页）会丢。
            if (first.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE", ignoreCase = true) ||
                first.contains("INSTALL_FAILED_VERIFICATION_FAILURE", ignoreCase = true)
            ) {
                ShellUtils.fastCmd(shell(context), "pm uninstall ${PACKAGE.q()}")
                first = ShellUtils.fastCmd(shell(context), "pm install ${STAGED_APK.q()}")
            }
            first
        } finally {
            if (guardEnabled) {
                ShellUtils.fastCmd(shell(context), "pm enable $GUARD_PACKAGE")
            }
            ShellUtils.fastCmd(shell(context), "rm -f ${STAGED_APK.q()} ${staged.absolutePath.q()}")
        }

        // pm 的输出以 "Success" 结尾；"Failure [INSTALL_FAILED_...]" 之类一律算失败。
        val ok = output.contains("Success", ignoreCase = true) &&
            !output.contains("Failure", ignoreCase = true)
        if (!ok) {
            // 装不上的时候别把授权留给一个不存在的包。
            return@runCatching false
        }
        grantRoot(context)
        true
    }.getOrDefault(false)

    fun uninstall(context: Context): Boolean = runCatching {
        // 先撤授权：uid 会被同名新包复用，allowlist 里留着一条就等于
        // 谁抢到 mark.via 这个名字，谁都能直接拿到 root。
        revokeRoot(context)
        val output = ShellUtils.fastCmd(shell(context), "pm uninstall ${PACKAGE.q()}")
        output.contains("Success", ignoreCase = true)
    }.getOrDefault(false)

    private fun revokeRoot(context: Context) {
        runCatching {
            val uid = ShellUtils.fastCmd(shell(context), "stat -c '%u' /data/data/${PACKAGE.q()}")
                .trim()
                .toIntOrNull()
                ?: return@runCatching
            val profile = Natives.getAppProfile(PACKAGE, uid)
            Natives.setAppProfile(profile.copy(allowSu = false))
        }
    }

    private fun grantRoot(context: Context) {
        runCatching {
            // 刚 pm install 完，本进程的 PackageManager 缓存还看不到新包，
            // 直接 getApplicationInfo 会抛 NameNotFound。uid 从 /data/data 的属主拿最稳。
            val uid = ShellUtils.fastCmd(shell(context), "stat -c '%u' /data/data/${PACKAGE.q()}")
                .trim()
                .toIntOrNull()
                ?: installedUid(context)
                ?: return@runCatching
            val profile = Natives.getAppProfile(PACKAGE, uid)
            Natives.setAppProfile(profile.copy(allowSu = true))
        }
    }

    private fun installedUid(context: Context): Int? = runCatching {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getApplicationInfo(
                PACKAGE,
                PackageManager.ApplicationInfoFlags.of(0),
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getApplicationInfo(PACKAGE, 0)
        }
        info.uid
    }.getOrNull()
}
