package io.github.rgoogoonani.wgclient.util

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.edit
import androidx.core.os.LocaleListCompat

/**
 * The app's own language (Persian or English), one place for the UI,
 * notifications, the widget and game names.
 *
 * Android 13+ keeps per-app languages in the system LocaleManager, which works
 * from any context. On older versions AppCompat only knows the choice once an
 * activity exists, so the choice is mirrored in preferences as well.
 */
object AppLanguage {
    private const val PREFS = "app_language"
    private const val KEY_TAG = "tag"
    private const val KEY_DEFAULTED = "defaulted"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The per-app languages; empty means "follow the phone". */
    fun locales(ctx: Context): LocaleListCompat {
        if (Build.VERSION.SDK_INT >= 33) {
            val lm = ctx.getSystemService(LocaleManager::class.java) ?: return LocaleListCompat.getEmptyLocaleList()
            return LocaleListCompat.wrap(lm.applicationLocales)
        }
        AppCompatDelegate.getApplicationLocales().takeUnless { it.isEmpty }?.let { return it }
        val saved = prefs(ctx).getString(KEY_TAG, null)
        return if (saved.isNullOrEmpty()) LocaleListCompat.getEmptyLocaleList() else LocaleListCompat.forLanguageTags(saved)
    }

    /** "fa" or "en": the language the app is showing. */
    fun current(ctx: Context): String {
        val list = locales(ctx).takeUnless { it.isEmpty } ?: LocaleListCompat.getAdjustedDefault()
        return if (list[0]?.language == "fa") "fa" else "en"
    }

    fun set(ctx: Context, tag: String) {
        prefs(ctx).edit { putString(KEY_TAG, tag) }
        if (Build.VERSION.SDK_INT >= 33) {
            ctx.getSystemService(LocaleManager::class.java)?.applicationLocales = LocaleList.forLanguageTags(tag)
        } else {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
        }
    }

    /** At every start of the process. Persian until the user picks a language. */
    fun applyDefault(ctx: Context) {
        val p = prefs(ctx)
        // AppCompat forgets a language set while no window was open (a start by the system),
        // and the screens would then differ from the notifications.
        val saved = p.getString(KEY_TAG, null)
        if (Build.VERSION.SDK_INT < 33 && !saved.isNullOrEmpty()) {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(saved))
        }
        if (p.getBoolean(KEY_DEFAULTED, false)) return
        p.edit { putBoolean(KEY_DEFAULTED, true) }
        if (locales(ctx).isEmpty) set(ctx, "fa")
    }

    /** A context that speaks the app language (services and widgets on Android 12 and older). */
    fun wrap(ctx: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return ctx
        val list = locales(ctx).takeUnless { it.isEmpty } ?: return ctx
        val conf = Configuration(ctx.resources.configuration)
        conf.setLocales(LocaleList.forLanguageTags(list.toLanguageTags()))
        return ctx.createConfigurationContext(conf)
    }
}
