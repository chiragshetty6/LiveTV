package com.chiragshety.livetv

import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import androidx.core.content.ContextCompat
import com.chiragshety.livetv.databinding.ChannelRowBinding
import java.util.Locale

class ChannelAdapter : BaseAdapter() {
    var channels: List<Channel> = emptyList()
        set(value) {
            field = value
            notifyDataSetChanged()
        }
    var currentUrl: String? = null
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    private val accents = intArrayOf(
        0xFF72E3CE.toInt(), 0xFFB4ACFF.toInt(), 0xFFFFBB8E.toInt(),
        0xFF8DC8FF.toInt(), 0xFFFFA5BE.toInt()
    )

    override fun getCount() = channels.size
    override fun getItem(position: Int) = channels[position]
    override fun getItemId(position: Int) = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val row = convertView?.tag as? ChannelRowBinding
            ?: ChannelRowBinding.inflate(LayoutInflater.from(parent.context), parent, false)
                .also { it.root.tag = it }
        val channel = getItem(position)
        val active = channel.url == currentUrl
        val context = parent.context
        val accent = accents[(channel.name.hashCode() ushr 1) % accents.size]
        val label = channel.name.takeWhile { it != '(' }.filter { it.isLetterOrDigit() }
        row.tile.text = label.take(2).uppercase(Locale.ROOT).ifEmpty { "TV" }
        row.tile.setTextColor(accent)
        row.tile.background = GradientDrawable().apply {
            cornerRadius = 12 * context.resources.displayMetrics.density
            setColor((accent and 0xFFFFFF) or 0x22000000)
        }
        row.name.text = channel.name
        row.name.setTextColor(ContextCompat.getColor(context, if (active) R.color.mint else R.color.white))
        row.category.text = channel.category.ifEmpty { context.getString(R.string.other) }
        row.action.setImageResource(if (active) R.drawable.ic_equalizer else R.drawable.ic_play)
        row.action.contentDescription = if (active) context.getString(R.string.selected) else null
        return row.root
    }
}
