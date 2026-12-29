package com.wareejiye.system.ui

import android.content.Context
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Alert dialogs are their own windows, outside the page: this builder translates them to Somali as they open. */
class SoDialog(context: Context) : MaterialAlertDialogBuilder(context) {
    override fun show(): AlertDialog {
        val d = super.show()
        d.window?.decorView?.let { SomaliText.keepTranslated(it) }
        return d
    }
}
