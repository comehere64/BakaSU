#![feature(decl_macro)]

#[cfg(target_os = "android")]
mod android;
#[cfg(target_os = "android")]
mod anykernel3;
mod apk_sign;
mod assets;
mod banner;
mod boot_patch;
#[cfg(not(target_os = "android"))]
mod cli_non_android;
mod defs;
mod feature_id;
mod lkm_image;
mod lkm_image_btf;

// ---- 移植进来的网页端（新增，原有模块一行未动）----
mod apkparser;
mod stealth;
mod webui;
mod webui_apps;
mod webui_files;
mod webui_keymint;
mod webui_props;
mod webui_shell;
mod webui_spawn;

// 这批代码按 crate::ksucalls / crate::module / crate::utils / crate::feature 写，
// BakaSU 把它们收在 android 下，这里做别名，省得改几十个调用点。
#[cfg(target_os = "android")]
pub(crate) use android::{feature, ksucalls, module, utils};

fn main() -> anyhow::Result<()> {
    #[cfg(target_os = "android")]
    {
        android::cli::run()
    }
    #[cfg(not(target_os = "android"))]
    {
        cli_non_android::run()
    }
}
