package com.example.task_project.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.task_project.R
import com.example.task_project.model.ModelSpec

/**
 * Lightweight RecyclerView adapter listing the five bundled .glb models inside the
 * single-activity "Add model" picker overlay.
 */
class ModelPickerAdapter(
    private val models: List<ModelSpec>,
    private val onSelect: (ModelSpec) -> Unit
) : RecyclerView.Adapter<ModelPickerAdapter.ViewHolder>() {

    private var activeCounts: Map<String, Int> = emptyMap()

    fun updateActiveCounts(counts: Map<String, Int>) {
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
        holder.subtitle.text = spec.fileSizeLabel
        val count = activeCounts[spec.id] ?: 0
        if (count > 0) {
            holder.badge.visibility = View.VISIBLE
            holder.badge.text = if (count == 1) "Loaded" else "Loaded ×$count"
        } else {
            holder.badge.visibility = View.GONE
        }
        holder.itemView.setOnClickListener { onSelect(spec) }
    }

    override fun getItemCount(): Int = models.size

    class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val title: TextView = itemView.findViewById(R.id.tvModelTitle)
        val subtitle: TextView = itemView.findViewById(R.id.tvModelSize)
        val badge: TextView = itemView.findViewById(R.id.tvModelBadge)
    }
}
