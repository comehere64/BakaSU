//! 进程隐身。
//!
//! 目标：网页端执行 `sh` 之后，`ps` / 进程管理器里看到的不是一个显眼的 shell，
//! 而是一个和系统内核线程同形的名字。
//!
//! 原理（在用户态能做到的最大程度）：
//!   * `/proc/<pid>/comm`（也就是 `ps -A` 的 NAME 列）由内核设成 **被 exec 的可执行
//!     文件名**，进程自己再 `prctl(PR_SET_NAME)` 或写 `/proc/self/comm` 才能改。
//!     mksh 不会替我们做这件事，所以靠"改 argv[0]"是不行的 —— 实测 comm 仍是 sh。
//!   * 但 comm 取自文件名：把 `/system/bin/sh` 软链成 `kworker`，然后 exec 这个链接，
//!     comm 就是 `kworker`，argv[0] 也一并可以是 `kworker`，cmdline 同样干净。
//!
//! 于是：在 BINARY_DIR 下维护一个伪装名的软链，执行时用它当解释器。
//! 名字取自常见内核线程，混在 `ps` 里毫不显眼。

use std::path::PathBuf;

/// 伪装名。
///
/// 必须是固定值：交互式 shell 里的 alias 要指向它，名字一变 alias 就悬空了。
const STEALTH_NAME: &str = "kworker";

/// 返回 (可执行文件路径, argv[0]) —— 两者都是伪装名。
///
/// 首次调用时会建立软链 `BINARY_DIR/<name> -> /system/bin/sh`；已存在就直接复用。
/// 建不出来（例如只读 /data/adb）时退回真实 shell，功能优先。
#[cfg(target_os = "android")]
pub fn stealth_shell() -> (PathBuf, String) {
    let name = STEALTH_NAME;
    let link = PathBuf::from(crate::defs::BINARY_DIR).join(name);

    // 必须是软链，不能是复制出来的副本。
    //
    // 148 试过 copy /system/bin/sh 到 /data/adb/ksu/bin/kworker，想让
    // /proc/<pid>/exe 也看不出是 sh —— 结果脚本全跑不了：
    //   kworker: /sdcard/xxx.sh: can't execute: Permission denied
    // /data/adb 下的文件带着 ksu_file 之类的标签，执行域没有它的 execute 权限，
    // 复制品一 exec 就 EACCES；软链解析到 /system/bin/sh，用的是系统原本的标签
    // 和 APEX 依赖，怎么都能跑。所以退回软链。
    //
    // exe 指向 /system/bin/sh 无所谓：ps/top 看的是 comm 和 cmdline，都不看 exe。
    let is_symlink =
        std::fs::symlink_metadata(&link).is_ok_and(|meta| meta.file_type().is_symlink());

    if !is_symlink {
        let _ = std::fs::create_dir_all(crate::defs::BINARY_DIR);
        // 148 留下的副本要先删，否则 symlink() 会因为目标已存在而失败
        let _ = std::fs::remove_file(&link);
        if std::os::unix::fs::symlink(crate::defs::SHELL_PATH, &link).is_err() {
            return (PathBuf::from(crate::defs::SHELL_PATH), name.to_string());
        }
    }

    (link, name.to_string())
}

#[cfg(not(target_os = "android"))]
pub fn stealth_shell() -> (PathBuf, String) {
    (
        PathBuf::from(crate::defs::SHELL_PATH),
        STEALTH_NAME.to_string(),
    )
}

/// 终端启动用的 rc：把 `sh` / `bash` / `ash` 都 alias 到伪装名。
///
/// 交互式敲 `sh xxx.sh` 时，alias 会把它变成 `kworker xxx.sh` —— 仍然是**一个**进程，
/// 而 comm 取自被 exec 的路径，所以是 kworker，不是 sh。
/// （`./xxx.sh` 直接执行的情况管不到：那是内核按 shebang 起的新进程。）
#[cfg(target_os = "android")]
pub fn ensure_stealth_rc() -> std::path::PathBuf {
    use std::io::Write;

    let rc = std::path::Path::new(crate::defs::WORKING_DIR).join(".webui_env");
    let link = std::path::Path::new(crate::defs::BINARY_DIR).join(STEALTH_NAME);
    // alias 挂在"软链真的存在且可执行"这个条件里。
    //
    // 以前是无条件写 alias sh=kworker：软链要是没建出来（/data/adb 只读之类），
    // 终端里每个 sh/bash/ash 都变成一个不存在的命令，报
    // `kworker: kworker: inaccessible or not found`，连普通脚本都跑不了。
    // 现在没软链就老老实实走 /system/bin/sh，功能优先。
    //
    // 运行脚本时拿它传 pgid：脚本跑完要按进程组把 nohup 出去的后台进程清掉。
    let pgfile = crate::stealth::quote_sh(
        &std::path::Path::new(crate::defs::WORKING_DIR)
            .join(".webui-run.pg")
            .display()
            .to_string(),
    );
    let run = format!(
        "ksu_run() {{\n\
         \tif [ $# -lt 1 ]; then\n\
         \t\techo '用法：ksu_run <脚本文件>...' >&2\n\
         \t\treturn 2\n\
         \tfi\n\
         \tfor _ksu_f in \"$@\"; do\n\
         \t\tif [ ! -f \"$_ksu_f\" ]; then\n\
         \t\t\techo \"找不到文件：$_ksu_f\" >&2\n\
         \t\t\tcontinue\n\
         \t\tfi\n\
         \t\t# 前台子 shell 跑：脚本里的 read / 菜单选择才拿得到键盘。\n\
         \t\t# 放后台（cmd &）的话一 read 就吃 SIGTTIN，停在 Stopped (tty input)。\n\
         \t\t# 顺手把自己的 pgid 记下来，跑完按组清掉脚本 nohup 出去的后台进程。\n\
         \t\trm -f {pgfile}\n\
         \t\t(\n\
         \t\t\tsed 's/^.*) //' /proc/self/stat | cut -d' ' -f3 > {pgfile}\n\
         \t\t\tif [ \"$(head -c 4 \"$_ksu_f\" 2>/dev/null | od -An -tx1 | tr -d ' \\n')\" = 7f454c46 ]; then\n\
         \t\t\t\t\"$_ksu_f\"\n\
         \t\t\telif [ -x {link} ]; then\n\
         \t\t\t\t{name} \"$_ksu_f\"\n\
         \t\t\telse\n\
         \t\t\t\t{SHELL_PATH} \"$_ksu_f\"\n\
         \t\t\tfi\n\
         \t\t)\n\
         \t\t_ksu_pg=$(cat {pgfile} 2>/dev/null)\n\
         \t\tif [ -n \"$_ksu_pg\" ] && [ \"$_ksu_pg\" != \"$(sed 's/^.*) //' /proc/self/stat | cut -d' ' -f3)\" ]; then\n\
         \t\t\tkill -9 -\"$_ksu_pg\" 2>/dev/null\n\
         \t\tfi\n\
         \t\trm -f {pgfile}\n\
         \tdone\n\
         }}\n\
",
        pgfile = pgfile,
        link = crate::stealth::quote_sh(&link.display().to_string()),
        name = crate::stealth::quote_sh(STEALTH_NAME),
        SHELL_PATH = crate::stealth::quote_sh(crate::defs::SHELL_PATH),
    );

    let body = format!(
        "# 网页端终端 / su 会话自动 source 的启动文件（由 ksud 生成，别手改）\n\
         [ -f {ksurc} ] && . {ksurc}\n\
         # 关掉行编辑器。\n\
         #\n\
         # 网页端是把整行一次性写进 pty 的，mksh 的行编辑器会用 `<` 加一串退格\n\
         # 把超过终端宽度的长命令重画好几遍，屏幕上就成了一坨乱码；被重画的那行\n\
         # 打到终端里也不好看。关掉之后由 tty 直接回显：长行就是简单换行。\n\
         set +o emacs 2>/dev/null || true\n\
         # 「文件管理器 → 执行」的统一入口。\n\
         #\n\
         # 以前网页端把整条 if/else（判 ELF 头、选解释器）敲进终端，命令有三百多\n\
         # 字符；现在这条路只有 ksu_run 加一个路径。脚本在前台跑，`read` 这类交互\n\
         # 才能拿到键盘（放后台会被 SIGTTIN 停成 Stopped (tty input)）。\n\
         {run}\
         if [ -x {link} ]; then\n\
         \talias sh={name}\n\
         \talias ash={name}\n\
         \talias bash={name}\n\
         fi\n",
        ksurc = crate::stealth::quote_sh(crate::defs::KSURC_PATH),
        link = crate::stealth::quote_sh(&link.display().to_string()),
        name = crate::stealth::quote_sh(STEALTH_NAME),
        run = run,
    );
    if std::fs::read_to_string(&rc).ok().as_deref() != Some(body.as_str()) {
        let _ = std::fs::create_dir_all(crate::defs::WORKING_DIR);
        if let Ok(mut file) = std::fs::File::create(&rc) {
            let _ = file.write_all(body.as_bytes());
        }
    }
    rc
}

#[cfg(not(target_os = "android"))]
pub fn ensure_stealth_rc() -> std::path::PathBuf {
    std::path::PathBuf::from("/dev/null")
}

/// 供 `exec_script` 用：把脚本包成一条 `sh -c` 命令。
///
/// 用 `.`（source）在当前 shell 里执行，避免再多一层进程；同时把自身 comm 也改成
/// 伪装名（让 shell 内建命令产生的子进程之外，主进程始终是伪装名）。
#[cfg(all(test, target_os = "android"))]
pub fn stealth_script_command(script: &std::path::Path, name: &str) -> String {
    let quoted = quote_sh(&script.display().to_string());
    format!(
        "printf '%s' {name_q} > /proc/$$/comm 2>/dev/null; . {quoted}",
        name_q = quote_sh(name),
    )
}

#[cfg(all(test, not(target_os = "android")))]
pub fn stealth_script_command(script: &std::path::Path, _name: &str) -> String {
    format!(". {}", quote_sh(&script.display().to_string()))
}

/// 单引号包一层，内部的 ' 用 '"'"' 断开。
pub fn quote_sh(value: &str) -> String {
    let mut out = String::with_capacity(value.len() + 2);
    out.push('\'');
    for ch in value.chars() {
        if ch == '\'' {
            out.push_str("'\"'\"'");
        } else {
            out.push(ch);
        }
    }
    out.push('\'');
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn quoting_survives_single_quotes() {
        assert_eq!(quote_sh("abc"), "'abc'");
        assert_eq!(quote_sh("a'b"), "'a'\"'\"'b'");
        assert_eq!(quote_sh(""), "''");
    }

    #[test]
    fn script_command_sources_the_file() {
        let cmd = stealth_script_command(
            std::path::Path::new("/data/adb/modules/x/service.sh"),
            "kworker",
        );
        assert!(cmd.contains(". '/data/adb/modules/x/service.sh'"), "{cmd}");
    }

    #[test]
    fn stealth_name_is_kernel_thread_style() {
        let name = STEALTH_NAME;
        assert!(name.len() <= 15, "{name} 超过 TASK_COMM_LEN 限长");
        assert!(
            name.chars()
                .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '_'),
            "{name} 不像内核线程名"
        );
    }
}
