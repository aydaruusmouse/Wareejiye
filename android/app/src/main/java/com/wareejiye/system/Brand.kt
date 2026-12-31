package com.wareejiye.system

import android.content.Context

/**
 * The app's brand name, taken from the app_name string resource so each product flavour
 * (Wareejiye, Habeeye, …) shows its own name wherever the brand is mentioned in UI text.
 * app_name is not translated, so the application-context value is locale-safe.
 */
object Brand {
    fun name(ctx: Context): String = ctx.getString(R.string.app_name)
    val name: String get() = HageApplication.instance.getString(R.string.app_name)
}
