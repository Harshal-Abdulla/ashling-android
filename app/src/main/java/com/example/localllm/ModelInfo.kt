package com.example.localllm

import android.app.ActivityManager
import android.content.Context
import java.io.File
import java.io.IOException

data class ModelInfo(
    val displayName: String,
    val description: String,
    val fileName: String,
    val sizeBytes: Long,
    val minRamGb: Int,
    val license: String,
    val licenseUrl: String,
    /** Which chat template this model was trained with. */
    val promptFormat: PromptFormat,
    /** Set for models anyone can download. */
    val directUrl: String? = null,
    /** "owner/model/framework/variation/version", for the ones Google keeps on Kaggle. */
    val kagglePath: String? = null
) {
    val needsKaggle: Boolean get() = directUrl == null

    /**
     * What it takes up in the end. The first time a model loads, the engine
     * writes a second copy arranged to suit this phone's processor, and that is
     * about as big as the model.
     */
    val storageLabel: String
        get() = "%.1f GB".format(java.util.Locale.ROOT, sizeBytes * 2 / 1e9)

    val sizeLabel: String
        get() = if (sizeBytes < 1_000_000_000) "${sizeBytes / 1_000_000} MB"
        else "%.1f GB".format(java.util.Locale.ROOT, sizeBytes / 1e9)

    /** Page where you accept the licence, for Kaggle models. */
    val kagglePage: String?
        get() = kagglePath?.split("/")?.let { "https://www.kaggle.com/models/${it[0]}/${it[1]}" }
}

/** How well a model suits the phone the app is running on. */
enum class Fit { GOOD, TIGHT, TOO_BIG }

object ModelLibrary {

    private const val HF = "https://huggingface.co/litert-community"
    private const val GEMMA_TERMS = "https://ai.google.dev/gemma/terms"

    val models = listOf(
        ModelInfo(
            displayName = "Qwen 2.5 1.5B",
            description = "The best balance here. Answers real questions properly, writes well and is quick on a recent phone.",
            fileName = "qwen2.5-1.5b-q8.task",
            sizeBytes = 1_597_913_616,
            minRamGb = 4,
            license = "Apache 2.0",
            licenseUrl = "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct",
            promptFormat = PromptFormat.CHATML,
            directUrl = "$HF/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task"
        ),
        ModelInfo(
            displayName = "Qwen 2.5 0.5B",
            description = "A third of the download and good for older phones. Handles simple questions and short writing, but gets facts wrong more often.",
            fileName = "qwen2.5-0.5b-q8.task",
            sizeBytes = 546_660_344,
            minRamGb = 2,
            license = "Apache 2.0",
            licenseUrl = "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct",
            promptFormat = PromptFormat.CHATML,
            directUrl = "$HF/Qwen2.5-0.5B-Instruct/resolve/main/Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task"
        ),
        ModelInfo(
            displayName = "DeepSeek R1 1.5B",
            description = "Works through the problem before answering, so it is slower but better at maths and logic.",
            fileName = "deepseek-r1-1.5b-q8.task",
            sizeBytes = 1_860_686_856,
            minRamGb = 4,
            license = "MIT",
            licenseUrl = "https://huggingface.co/deepseek-ai/DeepSeek-R1-Distill-Qwen-1.5B",
            promptFormat = PromptFormat.DEEPSEEK,
            directUrl = "$HF/DeepSeek-R1-Distill-Qwen-1.5B/resolve/main/deepseek_q8_ekv1280.task"
        ),
        ModelInfo(
            displayName = "Phi-4 Mini 3.8B",
            description = "Microsoft's model and the most capable one here. Only for recent flagship phones.",
            fileName = "phi-4-mini-q8.task",
            sizeBytes = 3_944_275_882,
            minRamGb = 8,
            license = "MIT",
            licenseUrl = "https://huggingface.co/microsoft/Phi-4-mini-instruct",
            promptFormat = PromptFormat.PHI,
            directUrl = "$HF/Phi-4-mini-instruct/resolve/main/Phi-4-mini-instruct_multi-prefill-seq_q8_ekv1280.task"
        ),
        ModelInfo(
            displayName = "TinyLlama 1.1B",
            description = "An older small chat model. Qwen 0.5B is half the size and usually answers better.",
            fileName = "tinyllama-1.1b-q8.task",
            sizeBytes = 1_148_331_545,
            minRamGb = 3,
            license = "Apache 2.0",
            licenseUrl = "https://huggingface.co/TinyLlama/TinyLlama-1.1B-Chat-v1.0",
            promptFormat = PromptFormat.ZEPHYR,
            directUrl = "$HF/TinyLlama-1.1B-Chat-v1.0/resolve/main/TinyLlama-1.1B-Chat-v1.0_multi-prefill-seq_q8_ekv1280.task"
        ),
        ModelInfo(
            displayName = "SmolLM 135M",
            description = "Tiny. Downloads in a minute and runs on anything, but the answers are rough. Good for checking the app works.",
            fileName = "smollm-135m-q8.task",
            sizeBytes = 166_754_726,
            minRamGb = 1,
            license = "Apache 2.0",
            licenseUrl = "https://huggingface.co/HuggingFaceTB/SmolLM-135M-Instruct",
            promptFormat = PromptFormat.CHATML,
            directUrl = "$HF/SmolLM-135M-Instruct/resolve/main/SmolLM-135M-Instruct_multi-prefill-seq_q8_ekv1280.task"
        ),
        // Two Gemma 2 entries used to be here with paths that do not exist on
        // Kaggle, so they could only ever answer 404. These paths do exist.
        ModelInfo(
            displayName = "Gemma 3 1B",
            description = "Google's newer small model. Needs a free Kaggle account.",
            fileName = "gemma3-1b-it-int4.task",
            sizeBytes = 1_104_632_971,
            minRamGb = 3,
            license = "Gemma Terms of Use",
            licenseUrl = GEMMA_TERMS,
            promptFormat = PromptFormat.GEMMA,
            kagglePath = "google/gemma-3/tfLite/gemma3-1b-it-int4/1"
        ),
        ModelInfo(
            displayName = "Gemma 2 2B",
            description = "Bigger and slower than Gemma 3 1B. Needs a free Kaggle account.",
            fileName = "gemma2-2b-it-cpu-int8.task",
            sizeBytes = 3_201_880_210,
            minRamGb = 6,
            license = "Gemma Terms of Use",
            licenseUrl = GEMMA_TERMS,
            promptFormat = PromptFormat.GEMMA,
            kagglePath = "google/gemma-2/tfLite/gemma2-2b-it-cpu-int8/1"
        ),
        ModelInfo(
            displayName = "Gemma 1.1 2B",
            description = "The first model this app ran. Kept for anyone who already has it.",
            fileName = "gemma-1.1-2b-it-cpu-int4.bin",
            sizeBytes = 1_346_427_328,
            minRamGb = 3,
            license = "Gemma Terms of Use",
            licenseUrl = GEMMA_TERMS,
            promptFormat = PromptFormat.GEMMA,
            kagglePath = "google/gemma/tfLite/gemma-1.1-2b-it-cpu-int4/1"
        ),
        ModelInfo(
            displayName = "Gemma 2B (original)",
            description = "The first Gemma release. Kept for anyone who already has it.",
            fileName = "gemma-2b-it-cpu-int4.bin",
            sizeBytes = 1_346_559_040,
            minRamGb = 3,
            license = "Gemma Terms of Use",
            licenseUrl = GEMMA_TERMS,
            promptFormat = PromptFormat.GEMMA,
            kagglePath = "google/gemma/tfLite/gemma-2b-it-cpu-int4/1"
        )
    )

    fun find(fileName: String?): ModelInfo? = models.firstOrNull { it.fileName == fileName }

    /**
     * Phones report a bit less memory than the box says, because some is set
     * aside for the hardware. An "8 GB" phone reports about 7.5, so the exact
     * number would mark models as too big for phones they run fine on.
     */
    fun fit(model: ModelInfo, totalRamBytes: Long): Fit {
        val gb = totalRamBytes / (1024.0 * 1024 * 1024)
        return when {
            gb >= model.minRamGb * 0.88 -> Fit.GOOD
            gb >= model.minRamGb * 0.7 -> Fit.TIGHT
            else -> Fit.TOO_BIG
        }
    }

    /** The first general-purpose model, best first, that this phone can hold. */
    fun recommended(totalRamBytes: Long): ModelInfo {
        val order = listOf("qwen2.5-1.5b-q8.task", "qwen2.5-0.5b-q8.task", "smollm-135m-q8.task")
            .mapNotNull { find(it) }
        return order.firstOrNull { fit(it, totalRamBytes) == Fit.GOOD } ?: order.last()
    }

    fun totalRam(context: Context): Long {
        val info = ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(info)
        return info.totalMem
    }
}

/** Where models live on the phone, and which one is in use. */
class ModelFiles(context: Context) {

    private val prefs = context.getSharedPreferences("localllm_prefs", Context.MODE_PRIVATE)
    private val cache = context.cacheDir
    val dir: File? = context.getExternalFilesDir(null)

    var active: String
        get() = prefs.getString("active_model", "") ?: ""
        set(value) = prefs.edit().putString("active_model", value).apply()

    /**
     * Name of the model being loaded right now. A model that is too big can take
     * the whole app down with it, and since the last model is loaded on launch,
     * the app would then crash every time it was opened. If this is still set at
     * startup, that is what happened. commit() because apply() might not reach
     * the disk before the crash.
     */
    var loading: String
        get() = prefs.getString("loading_model", "") ?: ""
        set(value) { prefs.edit().putString("loading_model", value).commit() }

    var kaggleUser: String
        get() = prefs.getString("kaggle_username", "") ?: ""
        set(value) = prefs.edit().putString("kaggle_username", value).apply()

    var kaggleKey: String
        get() = prefs.getString("kaggle_api_key", "") ?: ""
        set(value) = prefs.edit().putString("kaggle_api_key", value).apply()

    fun file(fileName: String) = File(dir, fileName)

    fun isDownloaded(model: ModelInfo) = file(model.fileName).exists()

    fun partial(model: ModelInfo) = File(dir, model.fileName + ModelDownloader.PARTIAL)

    fun delete(model: ModelInfo) {
        file(model.fileName).delete()
        discardPartial(model)
        converted(model.fileName).forEach { it.delete() }
        if (active == model.fileName) active = ""
    }

    /** Everything this model takes up, including the engine's own copy. */
    fun spaceUsed(model: ModelInfo): Long =
        file(model.fileName).length() + converted(model.fileName).sumOf { it.length() }

    /** The copy the engine makes on first load. See [ModelInfo.storageLabel]. */
    private fun converted(fileName: String): List<File> =
        cache.listFiles { f -> f.name.startsWith(fileName + CONVERTED) }.orEmpty().toList()

    /**
     * Call before loading. The engine does not report running out of storage
     * while writing its copy, it takes the whole app down, so that has to be
     * ruled out first.
     */
    fun prepareToLoad(fileName: String, lastLoadFailed: Boolean) {
        // Copies of models that are no longer here.
        cache.listFiles { f -> CONVERTED in f.name }.orEmpty()
            .filterNot { file(it.name.substringBefore(CONVERTED)).exists() }
            .forEach { it.delete() }
        // Probably only half written.
        if (lastLoadFailed) converted(fileName).forEach { it.delete() }

        if (converted(fileName).isEmpty()) {
            val short = file(fileName).length() + SPARE - cache.usableSpace
            if (short > 0) throw IOException(
                "The first time a model loads it needs as much free storage as its own size. " +
                    "Free up about ${short / 1_000_000 + 1} MB and tap here to try again."
            )
        }
    }

    fun discardPartial(model: ModelInfo) {
        partial(model).delete()
        File(dir, model.fileName + ModelDownloader.PARTIAL + ModelDownloader.HASH).delete()
    }

    private companion object {
        const val CONVERTED = ".xnnpack_cache"
        const val SPARE = 200_000_000L
    }
}
