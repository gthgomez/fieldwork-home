package com.android.launcher3.model.data

data class AppInfo(val targetPackage: String?, val component: String) {
    fun toComponentKey() = component
    val appInfoFlags = 0
    val appCategory = -1
}
