package com.muaskar.focus.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.muaskar.focus.databinding.ItemAppRowBinding
import com.muaskar.focus.model.AppEntry

class AppListAdapter(
    private val onToggle: (String, Boolean) -> Unit,
    private val onFilteredCountChanged: (Int) -> Unit
) : RecyclerView.Adapter<AppListAdapter.VH>() {

    private var allItems: List<AppEntry> = emptyList()
    private var visibleItems: List<AppEntry> = emptyList()
    private var selected: MutableSet<String> = mutableSetOf()
    private var currentQuery: String = ""
    private var selectedOnly: Boolean = false

    fun submit(items: List<AppEntry>, selectedPackages: Set<String>) {
        allItems = items
        selected = selectedPackages.toMutableSet()
        rebuildVisible()
    }

    fun setSelectedPackages(selectedPackages: Set<String>) {
        selected = selectedPackages.toMutableSet()
        rebuildVisible()
    }

    fun applyFilter(query: String) {
        currentQuery = query.trim().lowercase()
        rebuildVisible()
    }

    fun setSelectedOnly(only: Boolean) {
        selectedOnly = only
        rebuildVisible()
    }

    fun getSelectedPackages(): Set<String> = selected.toSet()

    private fun rebuildVisible() {
        visibleItems = allItems
            .filter { entry ->
                val matchesSelected = !selectedOnly || selected.contains(entry.packageName)
                val matchesQuery = currentQuery.isEmpty() ||
                    entry.label.lowercase().contains(currentQuery) ||
                    entry.packageName.lowercase().contains(currentQuery) ||
                    (entry.badgeLabel?.lowercase()?.contains(currentQuery) == true)
                matchesSelected && matchesQuery
            }
            .sortedWith(
                compareByDescending<AppEntry> { selected.contains(it.packageName) }
                    .thenByDescending { it.isWebApp }
                    .thenBy { it.label.lowercase() }
            )
        notifyDataSetChanged()
        onFilteredCountChanged(visibleItems.size)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemAppRowBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(visibleItems[position])
    }

    override fun getItemCount(): Int = visibleItems.size

    inner class VH(private val b: ItemAppRowBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(entry: AppEntry) {
            b.tvAppName.text = entry.label
            b.tvAppPkg.text = entry.packageName
            if (!entry.badgeLabel.isNullOrBlank()) {
                b.tvAppBadge.visibility = android.view.View.VISIBLE
                b.tvAppBadge.text = entry.badgeLabel
            } else {
                b.tvAppBadge.visibility = android.view.View.GONE
            }
            b.ivAppIcon.setImageDrawable(entry.icon)
            b.cbSelected.isChecked = selected.contains(entry.packageName)

            b.root.setOnClickListener {
                val nowChecked = !selected.contains(entry.packageName)
                if (nowChecked) {
                    selected.add(entry.packageName)
                } else {
                    selected.remove(entry.packageName)
                }
                b.cbSelected.isChecked = nowChecked
                onToggle(entry.packageName, nowChecked)
                if (selectedOnly && !nowChecked) {
                    rebuildVisible()
                }
            }
        }
    }
}
