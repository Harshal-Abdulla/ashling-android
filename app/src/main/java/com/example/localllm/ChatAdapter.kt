package com.example.localllm

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView

// RecyclerView.Adapter = the "engine" that powers the scrolling chat list.
// Think of it like a Python generator that produces views on demand.
// It only creates as many chat bubbles as fit on screen, then REUSES them
// as you scroll (that's the "Recycler" part, efficient on memory).
//
// Our adapter handles TWO types of bubbles:
//   VIEW_TYPE_USER = purple bubble on the right
//   VIEW_TYPE_AI   = plain bubble on the left
class ChatAdapter(
    private val onLongPress: (View, ChatMessage) -> Unit
) : RecyclerView.Adapter<ChatAdapter.MessageViewHolder>() {

    private companion object {
        const val VIEW_TYPE_USER = 1
        const val VIEW_TYPE_AI = 2
    }

    private var messages: List<ChatMessage> = emptyList()

    /**
     * Swaps in a new list, redrawing as little as possible. While a reply is
     * being written only the last bubble changes, many times a second, and
     * redrawing the whole chat each time would stutter.
     */
    fun show(new: List<ChatMessage>) {
        val old = messages
        messages = new
        val same = old.zip(new).takeWhile { (a, b) -> a == b }.size
        when {
            same == old.size && same == new.size -> Unit
            same == old.size -> notifyItemRangeInserted(same, new.size - same)
            old.size == new.size && same == new.size - 1 -> notifyItemChanged(same)
            else -> notifyDataSetChanged()
        }
    }

    // ViewHolder = a small object that holds references to the views in ONE chat bubble.
    // Without this, Android would call findViewById() on every scroll, which is very slow.
    class MessageViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvMessage: TextView = view.findViewById(R.id.tvMessage)
    }

    // Called for each item, tells the RecyclerView which layout to use
    override fun getItemViewType(position: Int): Int =
        if (messages[position].isUser) VIEW_TYPE_USER else VIEW_TYPE_AI

    // "Inflate" = read the XML layout and turn it into actual View objects in memory
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MessageViewHolder {
        val layoutId =
            if (viewType == VIEW_TYPE_USER) R.layout.item_user_message else R.layout.item_ai_message
        return MessageViewHolder(LayoutInflater.from(parent.context).inflate(layoutId, parent, false))
    }

    // Called when a bubble is being shown, so fill it with the actual message text
    // This is like binding data to a template in Python's Jinja2
    override fun onBindViewHolder(holder: MessageViewHolder, position: Int) {
        val message = messages[position]
        val context = holder.itemView.context
        holder.tvMessage.text = when {
            message.isUser -> message.text
            message.text.isEmpty() ->
                listOf(context.getString(R.string.thinking), message.thinking).filter { it.isNotEmpty() }.joinToString("\n")
            else -> Markdown.render(message.text, ContextCompat.getColor(context, R.color.surface_sunken))
        }
        holder.tvMessage.alpha = if (message.text.isEmpty()) 0.6f else 1f
        holder.tvMessage.setOnLongClickListener {
            if (message.text.isNotEmpty()) onLongPress(it, message)
            true
        }
    }

    // Total number of messages, like len(messages) in Python
    override fun getItemCount() = messages.size
}
