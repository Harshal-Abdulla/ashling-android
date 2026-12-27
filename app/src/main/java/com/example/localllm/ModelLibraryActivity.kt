package com.example.localllm

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.localllm.databinding.ActivityModelLibraryBinding
import com.example.localllm.databinding.DialogKaggleCredentialsBinding
import com.example.localllm.databinding.ItemModelBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

/** Pick, download and delete models. The downloading itself is in [Downloads]. */
class ModelLibraryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityModelLibraryBinding
    private val files by lazy { ModelFiles(this) }
    private val totalRam by lazy { ModelLibrary.totalRam(this) }
    private val adapter = ModelAdapter()

    // The notification is a nicety. If the answer is no, the download still runs.
    private val askNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityModelLibraryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val gap = resources.getDimensionPixelSize(R.dimen.gap)
            binding.root.updatePadding(left = bars.left, right = bars.right)
            binding.topBar.updatePadding(top = bars.top)
            binding.rvModels.updatePadding(bottom = bars.bottom + 2 * gap)
            insets
        }

        binding.btnBack.setOnClickListener { finish() }
        binding.rvModels.layoutManager = LinearLayoutManager(this)
        binding.rvModels.adapter = adapter
        binding.rvModels.itemAnimator = null
        updateSummary()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                Downloads.states.collect { adapter.show(it) }
            }
        }
    }

    private fun updateSummary() {
        val ram = Math.round(totalRam / (1024.0 * 1024 * 1024))
        val free = (files.dir?.usableSpace ?: 0) / 1e9
        binding.tvPhone.text = getString(R.string.phone_summary, ram, free)
    }

    // ── Actions ────────────────────────────────────────────────────────────

    private fun use(model: ModelInfo) {
        files.active = model.fileName
        finish() // The chat screen notices the change and loads it.
    }

    private fun download(model: ModelInfo) {
        if (model.needsKaggle && (files.kaggleUser.isEmpty() || files.kaggleKey.isEmpty())) {
            askForKaggle(model)
            return
        }
        val warnings = buildList {
            if (getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered) {
                add(getString(R.string.warn_metered, model.sizeLabel))
            }
            if (ModelLibrary.fit(model, totalRam) == Fit.TOO_BIG) add(getString(R.string.warn_too_big))
        }
        if (warnings.isEmpty()) {
            begin(model)
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.download_question, model.displayName))
            .setMessage(warnings.joinToString("\n\n"))
            .setPositiveButton(R.string.download) { _, _ -> begin(model) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun begin(model: ModelInfo) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        Downloads.start(this, model)
    }

    private fun confirmDelete(model: ModelInfo) {
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.delete_model_question, model.displayName))
            .setMessage(getString(R.string.delete_model_message, files.spaceUsed(model) / 1e9))
            .setPositiveButton(R.string.delete) { _, _ ->
                files.delete(model)
                adapter.notifyDataSetChanged()
                updateSummary()
            }
            .setNegativeButton(R.string.keep, null)
            .show()
    }

    private fun askForKaggle(model: ModelInfo) {
        val form = DialogKaggleCredentialsBinding.inflate(layoutInflater)
        form.etKaggleUsername.setText(files.kaggleUser)
        form.etKaggleApiKey.setText(files.kaggleKey)
        form.btnLicence.setOnClickListener { model.kagglePage?.let(::openPage) }
        form.btnToken.setOnClickListener { openPage("https://www.kaggle.com/settings/account") }

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.kaggle_title)
            .setView(form.root)
            .setPositiveButton(R.string.save_and_download, null)
            .setNegativeButton(R.string.cancel, null)
            .show()
        // Set here rather than above, because a button given its action above
        // always closes the dialog, even when something was left blank.
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val user = form.etKaggleUsername.text.toString().trim()
            val key = form.etKaggleApiKey.text.toString().trim()
            if (user.isEmpty() || key.isEmpty()) {
                Toast.makeText(this, R.string.fill_both, Toast.LENGTH_SHORT).show()
            } else {
                files.kaggleUser = user
                files.kaggleKey = key
                dialog.dismiss()
                download(model)
            }
        }
    }

    private fun openPage(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, url, Toast.LENGTH_LONG).show()
        }
    }

    // ── List ───────────────────────────────────────────────────────────────

    private inner class ModelAdapter : RecyclerView.Adapter<ModelHolder>() {

        private val models = ModelLibrary.models
        private val recommended by lazy { ModelLibrary.recommended(totalRam) }
        private var states: Map<String, DownloadState> = emptyMap()

        fun show(new: Map<String, DownloadState>) {
            val old = states
            states = new
            models.forEachIndexed { i, m ->
                if (old[m.fileName] != new[m.fileName]) notifyItemChanged(i)
            }
            // Another card may have just stopped or started being the one in use.
            if (old.keys != new.keys) {
                notifyDataSetChanged()
                updateSummary()
            }
        }

        override fun getItemCount() = models.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            ModelHolder(ItemModelBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: ModelHolder, position: Int) {
            val model = models[position]
            holder.bind(model, states[model.fileName], model == recommended)
        }
    }

    private inner class ModelHolder(private val v: ItemModelBinding) : RecyclerView.ViewHolder(v.root) {

        fun bind(model: ModelInfo, state: DownloadState?, recommended: Boolean) {
            val downloaded = files.isDownloaded(model)
            val inUse = downloaded && files.active == model.fileName
            val running = state as? DownloadState.Running
            val failed = state as? DownloadState.Failed
            val partial = !downloaded && running == null && files.partial(model).length() > 0

            v.tvModelName.text = model.displayName
            v.tvRecommended.isVisible = recommended
            v.tvModelDescription.text = model.description
            v.tvModelSize.text = getString(R.string.model_needs, model.sizeLabel, model.storageLabel, model.minRamGb)
            v.tvModelLicense.text = getString(R.string.licence, model.license)
            v.tvModelLicense.setOnClickListener { openPage(model.licenseUrl) }

            // Measured against this phone, rather than a guess about "most phones".
            val (fitText, fitColour) = when (ModelLibrary.fit(model, totalRam)) {
                Fit.GOOD -> R.string.fit_good to R.color.good
                Fit.TIGHT -> R.string.fit_tight to R.color.warn
                Fit.TOO_BIG -> R.string.fit_too_big to R.color.bad
            }
            v.tvFit.setText(fitText)
            v.tvFit.setTextColor(ContextCompat.getColor(this@ModelLibraryActivity, fitColour))

            v.progress.isVisible = running != null
            v.tvState.isVisible = running != null || failed != null
            v.tvState.text = when {
                running != null -> getString(R.string.downloading, running.percent)
                else -> failed?.reason
            }
            v.tvState.setTextColor(
                ContextCompat.getColor(this@ModelLibraryActivity, if (failed != null) R.color.bad else R.color.brand)
            )
            running?.let { v.progress.progress = it.percent }

            v.btnMain.isEnabled = !inUse
            when {
                inUse -> v.btnMain.setText(R.string.in_use)
                running != null -> {
                    // Kaggle sends one compressed file, which cannot be picked up halfway.
                    v.btnMain.setText(if (model.needsKaggle) R.string.cancel else R.string.pause)
                    v.btnMain.setOnClickListener { Downloads.pause(model) }
                }
                downloaded -> {
                    v.btnMain.setText(R.string.use_model)
                    v.btnMain.setOnClickListener { use(model) }
                }
                else -> {
                    v.btnMain.setText(if (partial) R.string.resume_download else R.string.download)
                    v.btnMain.setOnClickListener { download(model) }
                }
            }

            v.btnDelete.isVisible = downloaded || partial
            v.btnDelete.contentDescription = getString(R.string.delete_model, model.displayName)
            v.btnDelete.setOnClickListener {
                if (downloaded) confirmDelete(model)
                else lifecycleScope.launch {
                    Downloads.discard(this@ModelLibraryActivity, model)
                    adapter.notifyDataSetChanged()
                    updateSummary()
                }
            }

            // Wrong Kaggle details used to be saved for good, with no way to
            // reach the form again from here.
            v.btnKaggle.isVisible = model.needsKaggle && !downloaded && running == null && files.kaggleKey.isNotEmpty()
            v.btnKaggle.setOnClickListener { askForKaggle(model) }
        }
    }
}
