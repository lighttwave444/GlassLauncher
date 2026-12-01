package com.glasslauncher.app

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable

class AppItem(
    val label: String,
    val pkg: String,
    val activity: String
) {
    /** Os icones carregam depois da lista (em segundo plano), para o launcher abrir rapido. */
    @Volatile
    var icon: Drawable? = null

    /** Cada ImageView precisa da sua propria copia do drawable (os bounds sao por view). */
    fun newIcon(): Drawable? {
        val i = icon ?: return null
        return i.constantState?.newDrawable()?.mutate() ?: i
    }
}

object AppLoader {
    /** Lista rapida, SEM icones. */
    @Suppress("DEPRECATION")
    fun load(pm: PackageManager, self: String): List<AppItem> {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(i, 0)
            .filter { it.activityInfo.packageName != self }
            .map { AppItem(it.loadLabel(pm).toString(), it.activityInfo.packageName, it.activityInfo.name) }
            .sortedBy { it.label.lowercase() }
    }

    fun loadIcon(pm: PackageManager, a: AppItem) {
        try {
            a.icon = pm.getActivityIcon(ComponentName(a.pkg, a.activity))
        } catch (e: Exception) {
        }
    }
}
