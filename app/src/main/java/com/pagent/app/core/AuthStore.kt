package com.pagent.app.core

import android.content.Context
import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom

class AuthStore(context: Context) {
    private val sp = context.getSharedPreferences("pa_auth", Context.MODE_PRIVATE)

    fun isRegistered(): Boolean = sp.getString("hash", null) != null

    fun register(user: String, password: String): Boolean {
        if (user.isBlank() || password.length < 6) return false
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        sp.edit()
            .putString("user", user)
            .putString("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString("hash", hash(password, salt))
            .putLong("created", System.currentTimeMillis())
            .putBoolean("loggedIn", true)
            .putBoolean("onboarded", false)
            .apply()
        return true
    }

    fun login(user: String, password: String): Boolean {
        val savedUser = sp.getString("user", "").orEmpty()
        if (savedUser != user) return false
        val salt = Base64.decode(sp.getString("salt", "").orEmpty(), Base64.NO_WRAP)
        val ok = hash(password, salt) == sp.getString("hash", "")
        if (ok) sp.edit().putBoolean("loggedIn", true).apply()
        return ok
    }

    fun isLoggedIn(): Boolean = sp.getBoolean("loggedIn", false)

    fun logout() { sp.edit().putBoolean("loggedIn", false).apply() }

    fun userName(): String = sp.getString("user", "").orEmpty()

    var onboarded: Boolean
        get() = sp.getBoolean("onboarded", false)
        set(v) { sp.edit().putBoolean("onboarded", v).apply() }

    private fun hash(password: String, salt: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(salt)
        md.update(password.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(md.digest(), Base64.NO_WRAP)
    }
}
