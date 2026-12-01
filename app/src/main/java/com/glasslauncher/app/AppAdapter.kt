package com.glasslauncher.app

import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

class AppAdapter(
    private val onClick: (AppItem) -> Unit,
    private val onLong: (AppItem) -> Unit
) : RecyclerView.Adapter<AppAdapter.VH>() {

    var items: List<AppItem> = emptyList()
        private set

    fun submit(list: List<AppItem>) {
        if (list == items) return
        items = list
        notifyDataSetChanged()
    }

    class VH(val root: LinearLayout, val icon: ImageView, val label: TextView) :
        RecyclerView.ViewHolder(root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val c = parent.context
        // Icones maiores (60dp), 4 colunas.
        val icon = ImageView(c).apply {
            layoutParams = LinearLayout.LayoutParams(c.dpi(60f), c.dpi(60f))
        }
        val label = TextView(c).apply {
            setTextColor(Color.WHITE)
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setShadowLayer(c.dp(3f), 0f, c.dp(1f), 0x99000000.toInt())
            setPadding(c.dpi(2f), c.dpi(6f), c.dpi(2f), 0)
        }
        val root = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, c.dpi(9f), 0, c.dpi(9f))
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            addView(icon)
            addView(
                label,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        return VH(root, icon, label)
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        val a = items[position]
        h.icon.setImageDrawable(a.newIcon())
        h.label.text = a.label
        h.root.setOnClickListener { onClick(a) }
        h.root.setOnLongClickListener { onLong(a); true }
    }

    override fun getItemCount() = items.size
}
