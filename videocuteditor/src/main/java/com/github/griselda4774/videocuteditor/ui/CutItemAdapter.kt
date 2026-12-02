package com.github.griselda4774.videocuteditor.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.github.griselda4774.videocuteditor.R
import com.github.griselda4774.videocuteditor.databinding.ItemVideoCutBinding
import com.github.griselda4774.videocuteditor.model.VideoCut
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * RecyclerView adapter for the highlight cuts list using Data Binding,
 * supporting tap selection, swipe-left deletion, and long-press drag reordering.
 */
internal class CutItemAdapter(
    private val onSelectCut: (Int) -> Unit,
) : RecyclerView.Adapter<CutItemAdapter.CutViewHolder>() {

    private val items = mutableListOf<CutListItem>()
    private var compactRowHeightPx: Int? = null

    fun setRowHeightPx(heightPx: Int) {
        if (compactRowHeightPx == heightPx) return
        compactRowHeightPx = heightPx
        notifyDataSetChanged()
    }

    fun submitList(cuts: List<VideoCut>, selectedIndex: Int?) {
        items.clear()
        cuts.forEachIndexed { index, cut ->
            items += CutListItem(index = index, cut = cut, selected = index == selectedIndex)
        }
        notifyDataSetChanged()
    }

    fun updateRow(index: Int, cut: VideoCut, selected: Boolean) {
        if (index !in items.indices) return
        items[index] = CutListItem(index = index, cut = cut, selected = selected)
        notifyItemChanged(index)
    }

    fun moveItemLocally(fromPosition: Int, toPosition: Int) {
        if (fromPosition !in items.indices || toPosition !in items.indices) return
        val moved = items.removeAt(fromPosition)
        items.add(toPosition, moved)
        notifyItemMoved(fromPosition, toPosition)
    }

    fun removeItemLocally(position: Int) {
        if (position !in items.indices) return
        items.removeAt(position)
        notifyItemRemoved(position)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CutViewHolder {
        val binding = ItemVideoCutBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return CutViewHolder(binding)
    }

    override fun onBindViewHolder(holder: CutViewHolder, position: Int) {
        holder.bind(items[position], compactRowHeightPx, onSelectCut)
    }

    override fun getItemCount(): Int = items.size

    fun attachTouchGestures(
        recyclerView: RecyclerView,
        onDelete: (Int) -> Unit,
        onMove: (Int, Int) -> Unit,
        onDragFinished: () -> Unit,
    ): ItemTouchHelper {
        val density = recyclerView.resources.displayMetrics.density
        val deleteBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FF453A")
            style = Paint.Style.FILL
        }
        val trashIcon = ContextCompat.getDrawable(recyclerView.context, R.drawable.vce_ic_trash)
        val cornerRadius = 14f * density
        val topInset = 2f * density
        val bottomInset = 8f * density
        val iconMargin = (20f * density).roundToInt()
        val rect = RectF()

        val callback = object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            ItemTouchHelper.LEFT,
        ) {
            private var dragged = false

            override fun isLongPressDragEnabled(): Boolean = true

            override fun isItemViewSwipeEnabled(): Boolean = true

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder,
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                dragged = true
                moveItemLocally(from, to)
                onMove(from, to)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val position = viewHolder.bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) {
                    onDelete(position)
                }
            }

            override fun onChildDraw(
                c: Canvas,
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                dX: Float,
                dY: Float,
                actionState: Int,
                isCurrentlyActive: Boolean,
            ) {
                if (actionState == ItemTouchHelper.ACTION_STATE_SWIPE && dX < 0f) {
                    val itemView = viewHolder.itemView
                    rect.set(
                        (itemView.right + dX).coerceAtLeast(itemView.left.toFloat()),
                        itemView.top + topInset,
                        itemView.right.toFloat(),
                        itemView.bottom - bottomInset,
                    )
                    c.drawRoundRect(rect, cornerRadius, cornerRadius, deleteBgPaint)

                    if (trashIcon != null && abs(dX) > iconMargin) {
                        val iconSize = (24f * density).roundToInt()
                        val cardMidY = ((rect.top + rect.bottom) / 2f).roundToInt()
                        val right = itemView.right - iconMargin
                        val left = right - iconSize
                        val top = cardMidY - iconSize / 2
                        trashIcon.setBounds(left, top, right, top + iconSize)
                        trashIcon.draw(c)
                    }
                }
                super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
            }

            override fun clearView(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) {
                super.clearView(recyclerView, viewHolder)
                if (dragged) {
                    dragged = false
                    onDragFinished()
                }
            }
        }

        return ItemTouchHelper(callback).also { it.attachToRecyclerView(recyclerView) }
    }

    class CutViewHolder(
        private val binding: ItemVideoCutBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(
            item: CutListItem,
            rowHeightPx: Int?,
            onSelectCut: (Int) -> Unit,
        ) {
            if (rowHeightPx != null && binding.root.layoutParams.height != rowHeightPx) {
                binding.root.layoutParams = binding.root.layoutParams.apply { height = rowHeightPx }
            }
            binding.item = item
            binding.root.setOnClickListener {
                val adapterPos = bindingAdapterPosition
                if (adapterPos != RecyclerView.NO_POSITION) {
                    onSelectCut(adapterPos)
                }
            }
            binding.executePendingBindings()
        }
    }
}
