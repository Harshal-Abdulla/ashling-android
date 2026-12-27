package com.example.localllm

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/** The list of saved chats in the side panel. */
class ChatListAdapter(
    private val onOpen: (Conversation) -> Unit,
    private val onDelete: (Conversation) -> Unit
) : RecyclerView.Adapter<ChatListAdapter.Holder>() {

    // Only what a row shows. The conversations themselves change many times a
    // second while a reply is written, and none of that is visible here.
    private data class Row(val id: String, val title: String, val open: Boolean)

    private var chats: List<Conversation> = emptyList()
    private var rows: List<Row> = emptyList()

    fun show(conversations: List<Conversation>, currentId: String) {
        chats = conversations
        val new = conversations.map { Row(it.id, it.title, it.id == currentId) }
        if (new == rows) return
        rows = new
        notifyDataSetChanged()
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.tvChatTitle)
        val delete: ImageButton = view.findViewById(R.id.btnDeleteChat)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_chat_row, parent, false))

    override fun getItemCount() = rows.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = rows[position]
        holder.title.text = row.title
        holder.itemView.isActivated = row.open
        holder.title.setOnClickListener { find(row)?.let(onOpen) }
        holder.delete.contentDescription = holder.itemView.context.getString(R.string.delete_chat, row.title)
        holder.delete.setOnClickListener { find(row)?.let(onDelete) }
    }

    private fun find(row: Row) = chats.firstOrNull { it.id == row.id }
}
