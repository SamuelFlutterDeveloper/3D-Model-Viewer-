package com.example.task_project.ui

import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.task_project.R
import com.example.task_project.model.ModelSpec

/**
 * Polished RecyclerView adapter listing bundled and user-imported `.glb` models
 * inside the single-activity "Add model" picker overlay.
 */
class ModelPickerAdapter(
    private val onSelect: (ModelSpec) -> Unit,
    private val onDeleteImported: (ModelSpec) -> Unit
) : RecyclerView.Adapter<ModelPickerAdapter.ViewHolder>() {

    private var models: List<ModelSpec> = emptyList()
    private var activeCounts: Map<String, Int> = emptyMap()

    fun submit(list: List<ModelSpec>, counts: Map<String, Int>) {
        models = list
        activeCounts = counts
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_model_picker, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val spec = models[position]
        holder.title.text = spec.displayName
        holder.subtitle.text = if (spec.labelCount > 0) {
            "${spec.categoryLabel} · ${spec.fileSizeLabel} · ${spec.labelCount} part labels"
        } else {
            "${spec.categoryLabel} · ${spec.fileSizeLabel}"
        }

        val tintBg = (spec.accentColor and 0x00FFFFFF) or 0x26000000
        val tintStroke = (spec.accentColor and 0x00FFFFFF) or 0x66000000
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(tintBg)
            setStroke((holder.itemView.resources.displayMetrics.density * 1f).toInt().coerceAtLeast(1), tintStroke)
        }
        holder.iconWrap.background = bg
        holder.icon.setColorFilter(spec.accentColor)

        val count = activeCounts[spec.id] ?: 0
        if (count > 0) {
            holder.badge.visibility = View.VISIBLE
            holder.badge.text = if (count == 1) "Loaded" else "×$count"
        } else {
            holder.badge.visibility = View.GONE
        }

        if (spec.isImported) {
            holder.btnDelete.visibility = View.VISIBLE
            holder.btnDelete.setOnClickListener { onDeleteImported(spec) }
        } else {
            holder.btnDelete.visibility = View.GONE
            holder.btnDelete.setOnClickListener(null)
        }

        holder.itemView.setOnClickListener { onSelect(spec) }
    }

    override fun getItemCount(): Int = models.size

    class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val iconWrap: FrameLayout = itemView.findViewById(R.id.iconWrap)
        val icon: ImageView = itemView.findViewById(R.id.ivModelIcon)
        val title: TextView = itemView.findViewById(R.id.tvModelTitle)
        val subtitle: TextView = itemView.findViewById(R.id.tvModelSize)
        val badge: TextView = itemView.findViewById(R.id.tvModelBadge)
        val btnDelete: ImageButton = itemView.findViewById(R.id.btnDeleteImported)
    }
}
