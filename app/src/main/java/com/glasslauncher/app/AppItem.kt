package com.glasslauncher.app

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable

data class AppItem(
    val label: String,
    val pkg: String,
    val activity: String,
    val icon: Drawable
) {
    /** Cada ImageView precisa da sua propria copia do drawable (os bounds sao por view). */
    fun newIcon(): Drawable = icon.constantState?.newDrawable()?.mutate() ?: icon
}

object AppLoader {
    @Suppress("DEPRECATION")
    fun load(pm: PackageManager, self: String): List<AppItem> {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(i, 0)
            .filter { it.activityInfo.packageName != self }
            .map {
                AppItem(
                    it.loadLabel(pm).toString(),
                    it.activityInfo.packageName,
                    it.activityInfo.name,
                    it.loadIcon(pm)
                )
            }
            .sortedBy { it.label.lowercase() }
    }
}
