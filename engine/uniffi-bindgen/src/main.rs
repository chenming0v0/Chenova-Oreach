// SPDX-License-Identifier: AGPL-3.0-or-later

//! UniFFI 绑定生成器入口，CI 用它从 cdylib 生成 Kotlin 绑定。

fn main() {
    uniffi::uniffi_bindgen_main()
}
