package com.pagent.app.core

import android.content.Context

/**
 * 本地账号：只记录“这台手机是谁在用”，不做密码校验。
 * 数据本来就在本机，多一道密码只会挡住自己。
 */
class AuthStore(context: Context) {
    private val sp = context.getSharedPreferences("pa_auth", Context.MODE_PRIVATE)

    fun isRegistered(): Boolean = sp.getString("user", null) != null

    /** 注册：只需一个账号名，登记完即视为已登录 */
    fun register(user: String): Boolean {
        if (user.isBlank()) return false
        sp.edit()
            .putString("user", user)
            .putLong("created", System.currentTimeMillis())
            .putBoolean("loggedIn", true)
            .putBoolean("onboarded", false)
            .apply()
        return true
    }

    /** 已注册过的设备，直接进入 */
    fun enter() {
        sp.edit().putBoolean("loggedIn", true).apply()
    }

    fun isLoggedIn(): Boolean = sp.getBoolean("loggedIn", false)

    fun logout() { sp.edit().putBoolean("loggedIn", false).apply() }

    fun userName(): String = sp.getString("user", "").orEmpty()

    var onboarded: Boolean
        get() = sp.getBoolean("onboarded", false)
        set(v) { sp.edit().putBoolean("onboarded", v).apply() }
}
