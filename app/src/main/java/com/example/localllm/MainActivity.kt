package com.example.localllm

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.appcompat.widget.PopupMenu
import androidx.activity.OnBackPressedCallback
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.localllm.databinding.ActivityMainBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * The chat screen. Only draws things and passes taps on. What is being drawn,
 * and everything that takes time, lives in [ChatViewModel].
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val vm: ChatViewModel by viewModels()

    private val messageAdapter = ChatAdapter(::showMessageMenu)
    private val chatListAdapter = ChatListAdapter(
        onOpen = { vm.open(it); closeDrawer() },
        onDelete = ::confirmDelete
    )
    private var shownChat: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Tapping "Open" after installing and then the icon later can make
        // Android stack a second copy of this screen on top of the first. Two
        // copies would load the model twice and save over each other's chats,
        // so the extra one leaves and you see the one that was already there.
        if (!isTaskRoot && intent.action == Intent.ACTION_MAIN) {
            finish()
            return
        }

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyWindowInsets()
        setupList()
        setupButtons()
        setupDrawer()
        observe()
        showAccuracyWarningIfFirstLaunch()
    }

    // Called every time you come back to this screen, for example after picking
    // a different model.
    override fun onResume() {
        super.onResume()
        vm.refreshModel()
    }

    /**
     * Keeps the top bar under the status bar and the input row above the
     * keyboard.
     *
     * Phones differ a lot here: notches, punch holes, gesture bars, and on
     * some phones a bottom bar that is there and on others one that isn't.
     * Hard-coded padding that looks right on one device is wrong on the next,
     * so the system tells us the sizes and we use those. The keyboard counts as
     * an inset too.
     */
    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.drawerLayout) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime())
            val gap = resources.getDimensionPixelSize(R.dimen.gap)

            binding.content.updatePadding(left = bars.left, right = bars.right)
            binding.topBar.updatePadding(top = bars.top)
            // Whichever is taller: the keyboard when it is open, the gesture
            // bar when it is not.
            binding.inputBar.updatePadding(bottom = maxOf(bars.bottom, keyboard.bottom) + gap)
            binding.drawerPanel.updatePadding(
                left = bars.left + 2 * gap, top = bars.top + 2 * gap, bottom = bars.bottom + 2 * gap
            )
            // The note under the box is not worth the space while typing.
            binding.tvDisclaimer.isVisible = keyboard.bottom == 0
            insets
        }
    }

    private fun setupList() {
        binding.recyclerView.apply {
            adapter = messageAdapter
            // The default cross-fade makes every update of a growing reply flash.
            itemAnimator = null
            layoutManager = LinearLayoutManager(this@MainActivity).apply { stackFromEnd = true }
            // Follow the messages down when the keyboard opens.
            addOnLayoutChangeListener { _, _, _, _, bottom, _, _, _, oldBottom ->
                if (bottom < oldBottom) post { scrollToEnd() }
            }
        }
    }

    private fun setupButtons() {
        binding.btnChats.setOnClickListener { binding.drawerLayout.openDrawer(binding.drawerPanel) }
        binding.titleBlock.setOnClickListener { openModels() }
        binding.btnNew.setOnClickListener { vm.newChat() }
        binding.btnMore.setOnClickListener { showChatMenu() }
        binding.btnGetModel.setOnClickListener { openModels() }
        binding.tvStatus.setOnClickListener {
            if (vm.status.value is ModelStatus.Problem) vm.refreshModel(retry = true) else openModels()
        }

        binding.etMessage.doAfterTextChanged { updateSendButton() }
        binding.btnSend.setOnClickListener {
            if (vm.answering.value != null) {
                vm.stop()
                return@setOnClickListener
            }
            val text = binding.etMessage.text.toString().trim()
            if (text.isNotEmpty() && vm.canSend) {
                binding.etMessage.setText("")
                vm.send(text)
            }
        }

        for (chip in listOf(binding.suggestion1, binding.suggestion2, binding.suggestion3)) {
            chip.setOnClickListener { vm.send(chip.text.toString()) }
        }
    }

    private fun setupDrawer() {
        binding.rvChats.layoutManager = LinearLayoutManager(this)
        binding.rvChats.adapter = chatListAdapter
        binding.btnNewChat.setOnClickListener { vm.newChat(); closeDrawer() }

        // Back closes the panel first, and only then leaves the app.
        val closeFirst = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() = closeDrawer()
        }
        onBackPressedDispatcher.addCallback(this, closeFirst)
        binding.drawerLayout.addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerOpened(drawerView: View) { closeFirst.isEnabled = true }
            override fun onDrawerClosed(drawerView: View) { closeFirst.isEnabled = false }
        })
        // After a rotation the panel may come back already open.
        binding.drawerLayout.post {
            closeFirst.isEnabled = binding.drawerLayout.isDrawerOpen(binding.drawerPanel)
        }
    }

    private fun observe() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    combine(vm.current, vm.status, vm.answering) { chat, status, _ -> chat to status }
                        .collect { (chat, status) -> draw(chat, status) }
                }
                launch {
                    combine(vm.conversations, vm.current) { all, chat -> all to chat.id }
                        .collect { (all, id) -> chatListAdapter.show(all, id) }
                }
                launch { vm.notices.collect { Snackbar.make(binding.content, it, Snackbar.LENGTH_LONG).setAnchorView(binding.inputBar).show() } }
                // A first model that finishes downloading while this is on
                // screen should just start working.
                launch { Downloads.states.collect { vm.refreshModel() } }
            }
        }
    }

    private fun draw(chat: Conversation, status: ModelStatus) {
        // Follow a growing reply, unless you have scrolled up to read something.
        val switched = shownChat != chat.id
        val follow = switched || !binding.recyclerView.canScrollVertically(1) ||
            chat.messages.size > messageAdapter.itemCount
        shownChat = chat.id
        messageAdapter.show(chat.messages)
        if (follow) scrollToEnd()

        binding.tvModel.text = when (status) {
            is ModelStatus.NoneChosen -> getString(R.string.choose_model)
            is ModelStatus.Loading -> getString(R.string.loading_model, status.name)
            is ModelStatus.Ready -> status.name
            is ModelStatus.Problem -> getString(R.string.model_not_loaded)
        }
        binding.loading.isVisible = status is ModelStatus.Loading

        val empty = chat.messages.isEmpty()
        val noModel = status is ModelStatus.NoneChosen
        // An empty chat already has a big button for picking a model.
        binding.tvStatus.isVisible = status is ModelStatus.Problem || (noModel && !empty)
        binding.tvStatus.text =
            if (status is ModelStatus.Problem) status.message else getString(R.string.no_model_banner)
        binding.emptyState.isVisible = empty
        binding.tvEmptyText.setText(if (noModel) R.string.empty_no_model else R.string.empty_ready)
        binding.btnGetModel.isVisible = noModel
        binding.suggestions.isVisible = status is ModelStatus.Ready
        updateSendButton()
    }

    private fun updateSendButton() {
        val answering = vm.answering.value != null
        binding.btnSend.setIconResource(if (answering) R.drawable.ic_stop else R.drawable.ic_send)
        binding.btnSend.contentDescription = getString(if (answering) R.string.stop else R.string.send)
        binding.btnSend.isEnabled = answering || (vm.canSend && !binding.etMessage.text.isNullOrBlank())
    }

    /** To the bottom of the last message, not its top, since a reply can be taller than the screen. */
    private fun scrollToEnd() {
        val last = messageAdapter.itemCount - 1
        if (last < 0) return
        binding.recyclerView.scrollToPosition(last)
        binding.recyclerView.post { binding.recyclerView.scrollBy(0, 100_000) }
    }

    private fun closeDrawer() = binding.drawerLayout.closeDrawer(binding.drawerPanel)

    private fun openModels() = startActivity(Intent(this, ModelLibraryActivity::class.java))

    // ── Menus ──────────────────────────────────────────────────────────────

    private fun showChatMenu() {
        val hasMessages = vm.current.value.messages.isNotEmpty()
        PopupMenu(this, binding.btnMore).apply {
            menu.add(0, 1, 0, R.string.models)
            menu.add(0, 2, 1, R.string.share_chat).isEnabled = hasMessages
            menu.add(0, 3, 2, R.string.delete_this_chat).isEnabled = hasMessages
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> openModels()
                    2 -> share(ChatStore.asText(vm.current.value))
                    3 -> confirmDelete(vm.current.value)
                }
                true
            }
        }.show()
    }

    private fun showMessageMenu(anchor: View, message: ChatMessage) {
        val text = if (message.isUser) message.text else Markdown.parse(message.text).text
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, R.string.copy)
            menu.add(0, 2, 1, R.string.share)
            setOnMenuItemClickListener {
                if (it.itemId == 1) copy(text) else share(text)
                true
            }
        }.show()
    }

    private fun copy(text: String) {
        getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), text))
        // Android 13 and up shows its own confirmation.
        if (Build.VERSION.SDK_INT < 33) {
            Snackbar.make(binding.content, R.string.copied, Snackbar.LENGTH_SHORT).setAnchorView(binding.inputBar).show()
        }
    }

    private fun share(text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(send, null))
    }

    private fun confirmDelete(chat: Conversation) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_chat_question)
            .setMessage(chat.title)
            .setPositiveButton(R.string.delete) { _, _ -> vm.delete(chat) }
            .setNegativeButton(R.string.keep, null)
            .show()
    }

    // SharedPreferences stores a flag "warning_shown" = true after first launch
    // So this dialog only appears once ever
    private fun showAccuracyWarningIfFirstLaunch() {
        val prefs = getSharedPreferences("localllm_prefs", MODE_PRIVATE)
        if (prefs.getBoolean("warning_shown", false)) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.accuracy_warning_title)
            .setMessage(R.string.accuracy_warning_message)
            .setPositiveButton(R.string.i_understand) { _, _ ->
                prefs.edit().putBoolean("warning_shown", true).apply()
            }
            .setCancelable(false) // user MUST tap "I understand" to continue
            .show()
    }
}
