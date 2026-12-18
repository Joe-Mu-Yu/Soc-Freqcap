// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.mess1on.socfreqcap

internal fun MainActivity.loadPolicyPreset() {
    if(!ready)return
    fetch("读取芯片预设", { api("preset_get") }) { raw ->
        val p=fields(raw)
        check(p["none"]=="1" || p.keys.any{it.startsWith("bal_") || it.startsWith("sav_")}){"没有可用的预设信息"}
        policyData.preset=p
        render()
    }
}

internal fun MainActivity.loadPolicyKernel() {
    if(!ready)return
    fetch("读取内核能力", { api("cores") + "\n---KT---\n" + api("ktune_info") }) { raw ->
        policyData.kernel = raw.substringAfter("\n---KT---\n", "")
        policyData.cores = fields(raw.substringBefore("\n---KT---\n"))
        render()
    }
}
