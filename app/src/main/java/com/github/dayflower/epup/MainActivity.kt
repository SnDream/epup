package com.github.dayflower.epup

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.TagLostException
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.GridView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class MainActivity : Activity() {
    private enum class Screen { IDENTIFY, GALLERY, DETAIL, EDIT, CROP, SETTINGS, TRANSFER, ABOUT }

    private sealed interface UploadState {
        data object Preparing : UploadState

        data object Waiting : UploadState

        data object Checking : UploadState

        data class Running(
            val progress: Progress,
        ) : UploadState

        data class Failed(
            val message: String,
            val refreshUnconfirmed: Boolean = false,
        ) : UploadState
    }

    private sealed interface Scan {
        data object Identify : Scan

        data class Upload(
            val transfer: PreparedTransfer,
        ) : Scan
    }

    private data class Selection(
        val entry: GalleryEntry,
        val image: PreparedImage,
        val reduction: Reduction?,
        val original: Bitmap?,
    )

    private data class ReeditData(
        val original: Bitmap,
        val reduction: Reduction,
        val options: ReductionOptions,
        val adjustments: ImageAdjustments,
    )

    private val worker = Executors.newSingleThreadExecutor()
    private val thumbnails = GalleryThumbnails()
    private val ui = Handler(Looper.getMainLooper())
    private val updateRefreshBar = Runnable { updateTransferBar() }
    private val backCallback by lazy { OnBackInvokedCallback { goBack() } }
    private var backRegistered = false
    private val nfc by lazy { NfcAdapter.getDefaultAdapter(this) }
    private val gallery by lazy { Gallery(File(filesDir, "gallery")) }
    private var screen = Screen.IDENTIFY
    private var scan: Scan? = Scan.Identify
    private var readerEnabled = false
    private var readerPresenceDelay: Int? = null
    private var readerSession = -1
    private var foreground = false

    @Volatile private var nfcSession = 0
    private var working = false
    private var keychain: Keychain? = null
    private var identified: Keychain? = null
    private var identificationReturn: Screen? = null
    private var source: Bitmap? = null
    private var prepared: PreparedImage? = null
    private var editingEntry: GalleryEntry? = null
    private var crop: CropRegion? = null
    private var cropDraft: CropRegion? = null
    private var showReductionOptions = false
    private var showAdjustments = false
    private var adjustments = ImageAdjustments()
    private var imageOffset = ImageOffset()
    private var showTagDetails = false
    private var saveFailed = false
    private var entries = listOf<GalleryEntry>()
    private var selected: Selection? = null
    private var selectedEntries: Set<GalleryEntry>? = null
    private var grid: GridView? = null
    private var gridPosition = 0
    private var gridOffset = 0
    private var resize = Resize.CROP
    private var reduction = Reduction.NEAREST
    private var reductionOptions = ReductionOptions()
    private val diffusionStrengths = (0..100 step 10).toList()
    private var policy = LzoPolicy.WHEN_SMALLER
    private var notice = ""
    private var uploadState: UploadState = UploadState.Preparing
    private var refreshEstimate = 0L
    private lateinit var content: LinearLayout
    private lateinit var footer: LinearLayout
    private var editPreviewHost: LinearLayout? = null
    private var editScrollView: ScrollView? = null
    private var editScrollY = 0
    private var transferLabel: TextView? = null
    private var transferBar: ProgressBar? = null
    private var nightMode = false
    private var confirmation: AlertDialog? = null
    private var showConfirmationAgain: (() -> Unit)? = null
    private val editable get() = keychain?.palette != null

    override fun attachBaseContext(newBase: Context) {
        val tag = newBase.getSharedPreferences("uiPreferences", MODE_PRIVATE).getString("languageTag", "").orEmpty()
        if (tag.isEmpty()) {
            super.attachBaseContext(newBase)
            return
        }
        val locale = Locale.forLanguageTag(tag)
        Locale.setDefault(locale)
        val configuration = Configuration(newBase.resources.configuration)
        configuration.setLocale(locale)
        super.attachBaseContext(newBase.createConfigurationContext(configuration))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        nightMode = isNightMode(resources.configuration)
        val prefs = getPreferences(MODE_PRIVATE)
        policy = LzoPolicy.entries.firstOrNull { it.name == prefs.getString("lzoPolicy", null) }
            ?: LzoPolicy.WHEN_SMALLER
        restoreLastKeychain()?.let { device ->
            val profile = device.profile
            if (profile != null && device.palette != null) {
                keychain = device
                identified = device
                scan = null
                screen = Screen.IDENTIFY
            }
        }
        worker.execute {
            // Queue the samples before the first tag identification can open a gallery.
            for (profile in Profile.entries) {
                val sample =
                    when (profile) {
                        Profile.FOUR -> R.raw.gallery_sample_four
                        Profile.SIX -> R.raw.gallery_sample_six
                        Profile.EINKY_3S -> R.raw.gallery_sample_einky3s
                    }
                runCatching {
                    gallery.installStarterSample(profile) { resources.openRawResource(sample) }
                }.onFailure { Log.w("epup", "Could not install the ${profile.name} gallery sample.", it) }
            }
        }
        render()
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        updateReader()
        render()
    }

    override fun onPause() {
        foreground = false
        ui.removeCallbacks(updateRefreshBar)
        nfcSession++
        updateReader()
        super.onPause()
    }

    override fun onDestroy() {
        confirmation?.dismiss()
        worker.shutdownNow()
        thumbnails.close()
        ui.removeCallbacks(updateRefreshBar)
        if (Build.VERSION.SDK_INT >= 33 && backRegistered) {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(backCallback)
        }
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val dark = isNightMode(newConfig)
        if (dark == nightMode) return
        nightMode = dark

        // Retheme the views without interrupting editing or an active NFC exchange.
        if (Build.VERSION.SDK_INT >= 29) theme.rebase() else theme.applyStyle(R.style.AppTheme, true)
        window.setBackgroundDrawableResource(R.color.window_background)
        if (Build.VERSION.SDK_INT >= 30) {
            val lightBars =
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (dark) 0 else lightBars, lightBars)
        } else {
            @Suppress("DEPRECATION")
            with(window.decorView) {
                val lightBars = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                systemUiVisibility = (systemUiVisibility and lightBars.inv()) or (if (dark) 0 else lightBars)
            }
        }

        val reopenConfirmation = showConfirmationAgain?.takeIf { confirmation?.isShowing == true }
        confirmation?.dismiss()
        render()
        reopenConfirmation?.invoke()
    }

    private fun isNightMode(config: Configuration) = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    // Android 13 and later dispatch through the callback registered in render().
    @SuppressLint("GestureBackNavigation")
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (screen == Screen.IDENTIFY && identificationReturn == null && !working) super.onBackPressed() else goBack()
    }

    private fun updateReader() {
        // Keep reader mode registered for the entire foreground session, even when no
        // scan is pending. Otherwise Android hands the tag back to its normal dispatch
        // and may show an unhandled-tag prompt while the app is merely showing its UI.
        val shouldListen = foreground && nfc?.isEnabled == true
        if (shouldListen) {
            val upload = scan as? Scan.Upload
            val presenceDelay =
                if (
                    upload
                        ?.transfer
                        ?.image
                        ?.profile
                        ?.isSixColor == true
                ) {
                    // Let the first DE request run before the platform checks tag presence.
                    5000
                } else {
                    null
                }
            if (!readerEnabled || readerPresenceDelay != presenceDelay || readerSession != nfcSession) {
                if (readerEnabled) nfc?.disableReaderMode(this)
                val session = nfcSession
                val options =
                    presenceDelay?.let { delay ->
                        Bundle().apply { putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, delay) }
                    }
                nfc?.enableReaderMode(
                    this,
                    { tag ->
                        runOnUiThread {
                            if (foreground && nfcSession == session && !working) {
                                scan?.let { handleTag(tag, it, session) }
                            }
                        }
                    },
                    NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
                        NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK or NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS,
                    options,
                )
                readerEnabled = true
                readerPresenceDelay = presenceDelay
                readerSession = session
            }
        } else if (readerEnabled && !working) {
            nfc?.disableReaderMode(this)
            readerEnabled = false
            readerPresenceDelay = null
            readerSession = -1
        }
        if (foreground && (scan != null || (working && screen == Screen.TRANSFER))) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun handleTag(
        tag: Tag,
        action: Scan,
        session: Int,
    ) {
        scan = null
        working = true
        notice = if (action == Scan.Identify) "Reading keychain…" else ""
        if (action is Scan.Upload) uploadState = UploadState.Checking
        render()
        when (action) {
            Scan.Identify ->
                worker.execute {
                    val result =
                        runCatching {
                            AndroidNfc(tag) { nfcSession == session }.use {
                                it.connect()
                                Transfer.identify(it)
                            }
                        }
                    finishWork {
                        result
                            .onSuccess { device ->
                                identified = device
                                notice = ""
                                if (device.profile != null && device.palette != null) saveLastKeychain(device)
                            }.onFailure {
                                notice = "Could not read the keychain. ${it.message.orEmpty()}"
                            }
                    }
                }
            is Scan.Upload ->
                worker.execute {
                    val result =
                        runCatching {
                            AndroidNfc(tag) { nfcSession == session }.use { connection ->
                                connection.connect()
                                val transport =
                                    if (BuildConfig.DEBUG) {
                                        TransferLog.log(connection, action.transfer)
                                    } else {
                                        connection
                                    }
                                Transfer(SystemClock::elapsedRealtime, Thread::sleep).upload(transport, action.transfer) { progress ->
                                    runOnUiThread {
                                        if (isDestroyed) return@runOnUiThread
                                        if (progress is Progress.Completed) {
                                            getPreferences(MODE_PRIVATE)
                                                .edit()
                                                .putLong(
                                                    refreshKey(action.transfer.image.profile),
                                                    progress.refreshMillis,
                                                ).apply()
                                            keychain?.let(::saveLastKeychain)
                                        }
                                        uploadState = UploadState.Running(progress)
                                        updateTransferStatus()
                                    }
                                }
                            }
                        }
                    finishWork {
                        result.onFailure {
                            uploadState = UploadState.Failed(uploadError(it), (it as? TransferError)?.phase == TransferPhase.REFRESH)
                        }
                    }
                }
        }
    }

    private fun finishWork(action: () -> Unit) {
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            working = false
            // Reset Reader Mode after closing the connection, so a second tap starts a fresh exchange.
            nfcSession++
            action()
            updateReader()
            render()
        }
    }

    private fun navigate(destination: Screen) {
        rememberGridPosition()
        grid = null
        screen = destination
        notice = ""
        updateReader()
        render()
    }

    private fun startIdentification() {
        if (screen != Screen.IDENTIFY) identificationReturn = screen
        identified = null
        showTagDetails = false
        scan = Scan.Identify
        navigate(Screen.IDENTIFY)
    }

    private fun openGallery(device: Keychain) {
        val profile = device.profile ?: return
        rememberGridPosition()
        grid = null
        if (keychain?.profile != profile) {
            gridPosition = 0
            gridOffset = 0
        }
        keychain = device
        imageOffset = loadOffset(profile)
        identificationReturn = null
        selected = null
        selectedEntries = null
        entries = gallery.list(profile)
        navigate(Screen.GALLERY)
    }

    private fun goBack() {
        if (working) return
        when (screen) {
            Screen.IDENTIFY ->
                identificationReturn?.let { previous ->
                    identificationReturn = null
                    identified = keychain
                    scan = null
                    navigate(previous)
                }
            Screen.GALLERY ->
                if (selectedEntries != null) {
                    selectedEntries = null
                    render()
                } else {
                    navigate(Screen.IDENTIFY)
                }
            Screen.DETAIL -> {
                selected = null
                navigate(Screen.GALLERY)
            }
            Screen.EDIT -> leaveEditor()
            Screen.CROP -> navigate(Screen.EDIT)
            Screen.SETTINGS -> navigate(Screen.GALLERY)
            Screen.ABOUT -> navigate(Screen.SETTINGS)
            Screen.TRANSFER -> {
                scan = null
                navigate(Screen.DETAIL)
            }
        }
    }

    private fun pickPhoto() {
        val picker = if (Build.VERSION.SDK_INT >= 33) Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*") else null
        try {
            if (picker == null) throw ActivityNotFoundException()
            startActivityForResult(picker, 1)
        } catch (_: ActivityNotFoundException) {
            try {
                startActivityForResult(
                    Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .setType("image/*")
                        .addCategory(Intent.CATEGORY_OPENABLE),
                    1,
                )
            } catch (_: ActivityNotFoundException) {
                notice = "No system image picker is available."
                render()
            }
        }
    }

    @Deprecated("Uses the platform activity result API.")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?,
    ) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 1 || resultCode != RESULT_OK || !editable) return
        data?.data?.let { uri ->
            if (screen == Screen.GALLERY) navigate(Screen.EDIT)
            if (screen == Screen.EDIT) prepareImage(uri)
        }
    }

    private fun clearEditor() {
        source?.recycle()
        source = null
        prepared = null
        editingEntry = null
        crop = null
        cropDraft = null
        resize = Resize.CROP
        showReductionOptions = false
        showAdjustments = false
        adjustments = ImageAdjustments()
        editScrollView = null
        editScrollY = 0
        saveFailed = false
    }

    private fun leaveEditor() {
        if (source == null) {
            navigate(Screen.GALLERY)
            return
        }
        confirm("Discard this image?", "Keep editing", "Discard") {
            clearEditor()
            navigate(Screen.GALLERY)
        }
    }

    private fun prepareImage(
        uri: Uri? = null,
        requestedResize: Resize = resize,
        requestedCrop: CropRegion? = crop,
        quiet: Boolean = false,
    ) {
        val device = keychain ?: return
        val profile = device.profile ?: return
        val palette = device.palette ?: return
        val currentSource = source
        val previousPreview = prepared
        val resizeMode = if (uri == null) requestedResize else Resize.CROP
        val region = requestedCrop.takeIf { uri == null }
        val reductionMode = reduction
        val options = reductionOptions
        val adjustmentValues = adjustments
        working = true
        saveFailed = false
        if (!quiet) render()
        worker.execute {
            val result =
                runCatching {
                    val bitmap =
                        if (uri != null) {
                            ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
                                val scale =
                                    minOf(
                                        1.0,
                                        (maxOf(profile.width, profile.height) * 8.0) /
                                            maxOf(info.size.width, info.size.height),
                                    )
                                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                                decoder.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
                                decoder.setTargetSize(
                                    (info.size.width * scale).roundToInt().coerceAtLeast(1),
                                    (info.size.height * scale).roundToInt().coerceAtLeast(1),
                                )
                            }
                        } else {
                            checkNotNull(currentSource)
                        }
                    try {
                        val pixels = IntArray(bitmap.width * bitmap.height)
                        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                        bitmap to
                            ImagePreparation.prepare(
                                pixels,
                                bitmap.width,
                                bitmap.height,
                                profile,
                                palette.keys,
                                resizeMode,
                                reductionMode,
                                options,
                                region,
                                adjustmentValues,
                            )
                    } catch (e: Exception) {
                        if (uri != null) bitmap.recycle()
                        throw e
                    }
                }
            if (quiet) {
                ui.post {
                    if (isDestroyed) return@post
                    working = false
                    result
                        .onSuccess { (bitmap, image) ->
                            if (source !== bitmap) source?.recycle()
                            source = bitmap
                            crop = region
                            resize = resizeMode
                            prepared = image
                            notice = ""
                            renderEditPreviews()
                        }.onFailure {
                            notice = "Could not prepare the image. ${it.message.orEmpty()}"
                            render()
                        }
                }
            } else {
                finishWork {
                    result
                        .onSuccess { (bitmap, image) ->
                            if (source !== bitmap) source?.recycle()
                            source = bitmap
                            crop = region
                            resize = resizeMode
                            prepared = image
                            notice = ""
                        }.onFailure {
                            prepared = previousPreview.takeIf { uri != null || region != crop || resizeMode != resize }
                            notice = "Could not prepare the image. ${it.message.orEmpty()}"
                        }
                }
            }
        }
    }

    private fun renderVariants(
        photo: Bitmap,
        profile: Profile,
        palette: Set<Ink>,
        resizeMode: Resize,
        options: ReductionOptions,
        region: CropRegion?,
        adjustmentValues: ImageAdjustments,
    ): Map<Reduction, OverscanImage> {
        val pixels = IntArray(photo.width * photo.height)
        photo.getPixels(pixels, 0, photo.width, 0, 0, photo.width, photo.height)
        return Reduction.entries.associateWith { method ->
            ImagePreparation.prepareOverscan(
                pixels,
                photo.width,
                photo.height,
                profile,
                palette,
                resizeMode,
                method,
                options,
                region,
                adjustmentValues,
            )
        }
    }

    private fun saveImage(image: PreparedImage) {
        val photo = source ?: return
        val profile = image.profile
        val palette = keychain?.palette ?: return
        val resizeMode = resize
        val options = reductionOptions
        val region = crop
        val adjustmentValues = adjustments
        val default = reduction
        val existing = editingEntry
        working = true
        saveFailed = false
        notice = if (existing == null) "Saving image…" else "Updating saved image…"
        render()
        worker.execute {
            val result =
                runCatching {
                    val pixels = IntArray(photo.width * photo.height)
                    photo.getPixels(pixels, 0, photo.width, 0, 0, photo.width, photo.height)
                    val converted =
                        ImagePreparation.prepareOverscan(
                            pixels,
                            photo.width,
                            photo.height,
                            profile,
                            palette.keys,
                            resizeMode,
                            default,
                            options,
                            region,
                            adjustmentValues,
                        )
                    val original = ImagePreparation.previewRgb(pixels, photo.width, photo.height, profile, resizeMode, region)
                    if (existing == null) {
                        gallery.save(converted, default, options, adjustmentValues, original)
                    } else {
                        gallery.update(existing, converted, default, options, adjustmentValues, original)
                    }
                }
            finishWork {
                result
                    .onSuccess { entry ->
                        entries =
                            if (existing == null) {
                                listOf(entry) + entries
                            } else {
                                entries.map { if (it.directory == entry.directory) entry else it }
                            }
                        clearEditor()
                        gridPosition = 0
                        gridOffset = 0
                        navigate(Screen.GALLERY)
                        notice = if (existing == null) "Image saved to gallery." else "Image updated in gallery."
                    }.onFailure {
                        saveFailed = true
                        notice = "Could not save the image. ${it.message.orEmpty()}"
                    }
            }
        }
    }

    private fun previewAllReductions() {
        val photo = source ?: return
        val profile = keychain?.profile ?: return
        val palette = keychain?.palette ?: return
        val resizeMode = resize
        val options = reductionOptions
        val region = crop
        val adjustmentValues = adjustments
        val current = reduction
        working = true
        notice = "Rendering all reduction variants…"
        render()
        worker.execute {
            val result = runCatching { renderVariants(photo, profile, palette.keys, resizeMode, options, region, adjustmentValues) }
            finishWork {
                result
                    .onSuccess { variants ->
                        notice = ""
                        showReductionChooser(variants.mapValues { it.value.frame() }, current) { reduction, image ->
                            this.reduction = reduction
                            prepared = image
                            render()
                        }
                    }.onFailure { notice = "Could not preview reductions. ${it.message.orEmpty()}" }
            }
        }
    }

    private fun previewSavedReductions() {
        val selection = selected ?: return
        val profile = keychain?.profile ?: return
        working = true
        notice = "Loading saved reductions…"
        render()
        worker.execute {
            val result =
                runCatching {
                    gallery
                        .reductions(selection.entry)
                        .associateWith { gallery.load(selection.entry, profile, it) }
                }
            finishWork {
                result
                    .onSuccess { variants ->
                        notice = ""
                        showReductionChooser(variants, selection.reduction) { reduction, image ->
                            selected = Selection(selection.entry, image, reduction, selection.original)
                            render()
                        }
                    }.onFailure { notice = "Could not load reductions. ${it.message.orEmpty()}" }
            }
        }
    }

    private fun showReductionChooser(
        variants: Map<Reduction, PreparedImage>,
        current: Reduction?,
        onChoose: (Reduction, PreparedImage) -> Unit,
    ) {
        var dialog: Dialog? = null
        val root =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(4), dp(8), dp(4), dp(8))
            }
        for (row in variants.entries.chunked(2)) {
            val rowView = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for ((variant, image) in row) {
                val chosen = variant == current
                rowView.addView(
                    LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        setPadding(dp(3), dp(2), dp(3), dp(2))
                        addView(
                            TextView(this@MainActivity).apply {
                                text = tr(if (chosen) "✓ ${variant.label}" else variant.label)
                                textSize = 13f
                                gravity = Gravity.CENTER
                                setTextColor(getColor(if (chosen) R.color.gallery_tile_accent else R.color.body_text))
                                maxLines = 1
                            },
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                        )
                        addView(
                            ImageView(this@MainActivity).apply {
                                adjustViewBounds = true
                                scaleType = ImageView.ScaleType.FIT_CENTER
                                contentDescription = tr("Reduction preview: ${variant.label}")
                                setBackgroundColor(getColor(R.color.gallery_tile_background))
                                setImageBitmap(image.bitmap())
                            },
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                        )
                        setOnClickListener {
                            dialog?.dismiss()
                            onChoose(variant, image)
                        }
                    },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                )
            }
            repeat(2 - row.size) {
                rowView.addView(View(this), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            }
            root.addView(rowView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        dialog = Dialog(this)
        dialog.setContentView(
            ScrollView(this).apply { addView(root) },
            WindowManager.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        dialog.show()
    }

    private fun selectImage(entry: GalleryEntry) {
        val profile = keychain?.profile ?: return
        working = true
        notice = "Loading saved image…"
        render()
        worker.execute {
            val result =
                runCatching {
                    val reduction = gallery.defaultReduction(entry)
                    Triple(reduction, gallery.load(entry, profile, reduction), gallery.loadOriginal(entry, profile))
                }
            finishWork {
                result
                    .onSuccess { (reduction, image, original) ->
                        selected?.original?.recycle()
                        selected = Selection(entry, image, reduction, original)
                        navigate(Screen.DETAIL)
                    }.onFailure { notice = "Could not load the saved image. ${it.message.orEmpty()}" }
            }
        }
    }

    private fun prepareUpload(selection: Selection) {
        val active = keychain ?: return
        val image = selection.image
        val setting = policy
        val offset = imageOffset
        refreshEstimate = getPreferences(MODE_PRIVATE).getLong(refreshKey(image.profile), 0)
        working = true
        uploadState = UploadState.Preparing
        navigate(Screen.TRANSFER)
        worker.execute {
            val result =
                runCatching {
                    val overscan =
                        gallery.loadOverscan(selection.entry, image.profile, selection.reduction)
                            ?: OverscanImage.fromPrepared(image)
                    Transfer.prepare(overscan.frame(offset), active, setting)
                }
            finishWork {
                result
                    .onSuccess {
                        uploadState = UploadState.Waiting
                        scan = Scan.Upload(it)
                    }.onFailure { uploadState = UploadState.Failed(it.message ?: "Could not prepare the upload.") }
            }
        }
    }

    private fun render() {
        rememberGridPosition()
        if (screen == Screen.EDIT) editScrollView?.let { editScrollY = it.scrollY }
        editScrollView = null
        grid = null
        ui.removeCallbacks(updateRefreshBar)
        transferLabel = null
        transferBar = null
        if (Build.VERSION.SDK_INT >= 33) {
            val handleBack = screen != Screen.IDENTIFY || identificationReturn != null || working
            if (handleBack != backRegistered) {
                if (handleBack) {
                    onBackInvokedDispatcher.registerOnBackInvokedCallback(
                        OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                        backCallback,
                    )
                } else {
                    onBackInvokedDispatcher.unregisterOnBackInvokedCallback(backCallback)
                }
                backRegistered = handleBack
            }
        }

        val outer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        outer.addView(topBar())
        content =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(8), dp(16), dp(16))
            }
        footer =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), 0, dp(16), dp(8))
            }
        editPreviewHost = null
        val body: View =
            when (screen) {
                Screen.GALLERY -> content
                Screen.EDIT ->
                    LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        val previews =
                            LinearLayout(this@MainActivity).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER
                                setPadding(dp(16), dp(8), dp(16), dp(8))
                            }
                        editPreviewHost = previews
                        addView(
                            previews,
                            LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                            ),
                        )
                        val controls =
                            ScrollView(this@MainActivity).apply {
                                isFillViewport = true
                                addView(content)
                                setOnScrollChangeListener { _, _, scrollY, _, _ ->
                                    if (screen == Screen.EDIT) editScrollY = scrollY
                                }
                            }
                        editScrollView = controls
                        addView(
                            controls,
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
                        )
                    }
                else ->
                    ScrollView(this).apply {
                        isFillViewport = true
                        addView(content)
                    }
            }
        outer.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        outer.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(
                    insets.systemWindowInsetLeft,
                    insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight,
                    insets.systemWindowInsetBottom,
                )
            }
            insets
        }
        setContentView(outer)

        if (notice.isNotBlank()) label(notice).accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        when (screen) {
            Screen.IDENTIFY -> renderIdentification()
            Screen.GALLERY -> renderGallery()
            Screen.DETAIL -> renderDetail()
            Screen.EDIT -> {
                renderEditPreviews()
                renderEditor()
            }
            Screen.CROP -> renderCrop()
            Screen.SETTINGS -> renderSettings()
            Screen.TRANSFER -> renderTransfer()
            Screen.ABOUT -> renderAbout()
        }
        if (footer.childCount > 0) outer.addView(footer)
        if (screen == Screen.EDIT) {
            val target = editScrollY
            editScrollView?.post { if (screen == Screen.EDIT) editScrollView?.scrollTo(0, target) }
        }
    }

    private fun topBar(): LinearLayout =
        LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            val selection = selectedEntries
            val identifyingAnother = identificationReturn != null
            if (screen != Screen.IDENTIFY || identifyingAnother) {
                addView(
                    barButton(
                        if (selection != null) R.drawable.ic_close else R.drawable.ic_back,
                        if (selection != null) "Cancel selection" else "Back",
                    ) { goBack() },
                )
            }
            addView(
                TextView(this@MainActivity).apply {
                    text =
                        when (screen) {
                            Screen.IDENTIFY -> getString(if (identifyingAnother) R.string.identify_keychain else R.string.app_name)
                            Screen.GALLERY -> selection?.let { "${it.size} selected" } ?: "Gallery"
                            Screen.DETAIL -> "Image details"
                            Screen.EDIT -> "Edit photo"
                            Screen.CROP -> "Adjust photo"
                            Screen.SETTINGS -> "Settings"
                            Screen.TRANSFER -> "Transfer to keychain"
                            Screen.ABOUT -> "About"
                        }.let(::tr)
                    textSize = 20f
                    isAccessibilityHeading = true
                    if (selection != null) accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                    setPadding(dp(8), dp(4), dp(4), dp(4))
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            when (screen) {
                Screen.GALLERY ->
                    if (selection != null) {
                        addView(
                            barButton(R.drawable.ic_delete, "Delete selected images", !working && selection.isNotEmpty()) {
                                confirmDelete(selection.toList())
                            },
                        )
                    } else {
                        addView(
                            overflow(
                                "Read another tag" to ::startIdentification,
                                "Settings" to { navigate(Screen.SETTINGS) },
                                *if (entries.isNotEmpty()) {
                                    arrayOf(
                                        "Select images" to {
                                            selectedEntries = emptySet()
                                            render()
                                        },
                                    )
                                } else {
                                    emptyArray()
                                },
                            ),
                        )
                    }
                Screen.EDIT -> if (source != null) addView(overflow("Change photo" to ::pickPhoto))
                Screen.DETAIL ->
                    addView(
                        overflow(
                            "Delete" to {
                                selected?.let { confirmDelete(listOf(it.entry)) }
                            },
                        ),
                    )
                else -> Unit
            }
        }

    private fun barButton(
        icon: Int,
        description: String,
        enabled: Boolean = !working,
        action: (View) -> Unit,
    ) = ImageButton(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        val attrs = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackgroundBorderless))
        setBackgroundResource(attrs.getResourceId(0, 0))
        attrs.recycle()
        setImageResource(icon)
        contentDescription = tr(description)
        isEnabled = enabled
        alpha = if (enabled) 1f else 0.38f
        setOnClickListener { action(it) }
    }

    private fun overflow(vararg actions: Pair<String, () -> Unit>) =
        barButton(R.drawable.ic_more, "More options") { anchor ->
            PopupMenu(this, anchor).apply {
                actions.forEachIndexed { index, (title, _) -> menu.add(0, index, index, tr(title)) }
                setOnMenuItemClickListener {
                    actions[it.itemId].second()
                    true
                }
                show()
            }
        }

    private fun renderIdentification() {
        val active = identified
        if (active != null) {
            heading(active.assessment)
            val profile = active.profile
            if (profile != null) {
                label("${profile.width} × ${profile.height} pixels")
                label(Transfer.blockedReason(active) ?: "Ready to transfer")
                footer.addPrimary("Open gallery") { openGallery(active) }
                footer.addButton("Read another tag", action = ::startIdentification)
            } else {
                footer.addPrimary("Read another tag", action = ::startIdentification)
            }
            content.addButton(if (showTagDetails) "Hide tag details" else "Tag details") {
                showTagDetails = !showTagDetails
                render()
            }
            if (showTagDetails) {
                label("Compression: ${active.compression.name.lowercase()}")
                for (tag in listOf(0xc0, 0xa0, 0xd1, 0xe0)) {
                    val value = active.tlvs[tag]?.let { if (it.isEmpty()) "Empty" else it.hex() } ?: "Absent"
                    label("%02X   %s".format(tag, value))
                }
            }
        } else if (scan == Scan.Identify) {
            if (nfc?.isEnabled == true) {
                heading("Hold the keychain against the phone")
                label("Place it against the back of your phone to identify it.")
            } else {
                renderNfcAvailability()
            }
        } else if (!working) {
            footer.addPrimary("Try again", action = ::startIdentification)
        }
    }

    private fun renderEditPreviews() {
        val host = editPreviewHost ?: return
        host.removeAllViews()
        val photo = source
        val image = prepared
        if (photo == null || image == null) {
            host.visibility = View.GONE
            return
        }
        host.visibility = View.VISIBLE
        val profile = image.profile
        val pixels = IntArray(photo.width * photo.height)
        photo.getPixels(pixels, 0, photo.width, 0, 0, photo.width, photo.height)
        val original = ImagePreparation.previewRgb(pixels, photo.width, photo.height, profile, resize, crop)
        val originalBitmap = Bitmap.createBitmap(original, profile.width, profile.height, Bitmap.Config.ARGB_8888)
        val reducedBitmap = image.bitmap()
        host.addView(
            previewPair(originalBitmap, reducedBitmap, "Reduction: ${reduction.label}"),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
    }

    private fun renderEditor() {
        if (source == null) {
            if (!working) footer.addPrimary("Choose another photo", action = ::pickPhoto)
            return
        }
        if (editingEntry == null) label("Resize").isAccessibilityHeading = true
        val config = resources.configuration
        val optionsPerRow = if ((config.screenWidthDp - 32) / config.fontScale < 288) 2 else 4
        val resizeChoices = if (editingEntry == null) Resize.entries.chunked(optionsPerRow) else emptyList()
        for (modes in resizeChoices) {
            content.addView(
                LinearLayout(this).apply {
                    for (mode in modes) {
                        addView(
                            Button(this@MainActivity).apply {
                                text = tr(mode.label)
                                isAllCaps = false
                                isEnabled = !working
                                isSelected = resize == mode
                                minWidth = 0
                                minimumWidth = 0
                                minimumHeight = dp(48)
                                setPadding(dp(4), 0, dp(4), 0)
                                if (isSelected) {
                                    if (isEnabled) {
                                        backgroundTintList = ColorStateList.valueOf(getColor(R.color.gallery_tile_background))
                                        setTextColor(getColor(R.color.gallery_tile_accent))
                                    }
                                    setTypeface(typeface, Typeface.BOLD)
                                }
                                setOnClickListener {
                                    if (mode == Resize.ADJUST) {
                                        val photo = source ?: return@setOnClickListener
                                        val target = prepared?.profile ?: keychain?.profile ?: return@setOnClickListener
                                        cropDraft =
                                            crop ?: if (resize == Resize.CROP) {
                                                CropRegion.centered(photo.width, photo.height, target.aspect)
                                            } else {
                                                CropRegion.fit(photo.width, photo.height, target.aspect)
                                            }
                                        navigate(Screen.CROP)
                                    } else if (mode != resize || prepared == null) {
                                        prepareImage(requestedResize = mode)
                                    }
                                }
                            },
                            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                        )
                    }
                },
            )
        }
        choose("Reduction", Reduction.entries.map { it.label }, reduction.ordinal) {
            reduction = Reduction.entries[it]
            prepareImage(quiet = true)
        }
        if (reduction == Reduction.BAYER || ImagePreparation.usesErrorDiffusion(reduction)) {
            content.addButton(if (showReductionOptions) "Hide reduction options" else "Reduction options", !working) {
                showReductionOptions = !showReductionOptions
                render()
            }
            if (showReductionOptions) renderReductionOptions()
        }
        content.addButton(if (showAdjustments) "Hide image adjustments" else "Image adjustments", !working) {
            showAdjustments = !showAdjustments
            render()
        }
        if (showAdjustments) renderAdjustments()
        content.addButton("Preview all reductions", !working && prepared != null) {
            previewAllReductions()
        }
        val image = prepared
        footer.addPrimary(if (saveFailed) "Retry save" else "Save to gallery", !working && image != null) {
            image?.let(::saveImage)
        }
    }

    private fun renderAdjustments() {
        label("Colour controls are applied to the sampled image before the panel palette reduction.").textSize = 14f
        signedSlider(
            title = "Levels",
            value = adjustments.levels,
            range = -100..100,
            onChange = { adjustments = adjustments.copy(levels = it) },
        )
        signedSlider(
            title = "Brightness",
            value = adjustments.brightness,
            range = -100..100,
            onChange = { adjustments = adjustments.copy(brightness = it) },
        )
        signedSlider(
            title = "Saturation",
            value = adjustments.saturation,
            range = -100..100,
            onChange = { adjustments = adjustments.copy(saturation = it) },
        )
        content.addButton("Reset adjustments", adjustments != ImageAdjustments()) {
            adjustments = ImageAdjustments()
            prepareImage(quiet = true)
        }
    }

    private fun offsetKey(
        profile: Profile,
        axis: String,
    ) = "centerOffset.$axis.${profile.name}"

    private fun loadOffset(profile: Profile): ImageOffset {
        val prefs = getPreferences(MODE_PRIVATE)
        return ImageOffset(
            prefs.getInt(offsetKey(profile, "x"), 0).coerceIn(-ImageOffset.MAX_OFFSET, ImageOffset.MAX_OFFSET),
            prefs.getInt(offsetKey(profile, "y"), 0).coerceIn(-ImageOffset.MAX_OFFSET, ImageOffset.MAX_OFFSET),
        )
    }

    private fun saveOffset() {
        val profile = keychain?.profile ?: return
        getPreferences(MODE_PRIVATE)
            .edit()
            .putInt(offsetKey(profile, "x"), imageOffset.x)
            .putInt(offsetKey(profile, "y"), imageOffset.y)
            .apply()
    }

    private fun renderCentering() {
        label("Move the picture inside the visible panel area. Positive values move it right or down.").textSize = 14f
        val range = -ImageOffset.MAX_OFFSET..ImageOffset.MAX_OFFSET
        signedSlider(
            title = "Horizontal offset",
            value = imageOffset.x,
            range = range,
            onChange = { imageOffset = imageOffset.copy(x = it) },
            onFinished = { saveOffset() },
        )
        signedSlider(
            title = "Vertical offset",
            value = imageOffset.y,
            range = range,
            onChange = { imageOffset = imageOffset.copy(y = it) },
            onFinished = { saveOffset() },
        )
        content.addButton("Reset centering", imageOffset.x != 0 || imageOffset.y != 0) {
            imageOffset = ImageOffset()
            saveOffset()
        }
    }

    @SuppressLint("SetTextI18n")
    private fun signedSlider(
        title: String,
        value: Int,
        range: IntRange,
        onChange: (Int) -> Unit,
        onFinished: () -> Unit = { prepareImage(quiet = true) },
    ) {
        fun format(number: Int) = if (number > 0) "+$number" else number.toString()
        val caption = label("${tr(title)}: ${format(value)}")
        caption.labelFor = View.generateViewId()
        val bar =
            SeekBar(this).apply {
                id = caption.labelFor
                max = range.last - range.first
                progress = value - range.first
                minimumHeight = dp(48)
                contentDescription = tr(title)
            }
        bar.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(
                    seekBar: SeekBar,
                    progress: Int,
                    fromUser: Boolean,
                ) {
                    if (!fromUser) return
                    val next = progress + range.first
                    caption.text = "${tr(title)}: ${format(next)}"
                    onChange(next)
                }

                override fun onStartTrackingTouch(seekBar: SeekBar) = Unit

                override fun onStopTrackingTouch(seekBar: SeekBar) {
                    onFinished()
                }
            },
        )
        content.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun renderReductionOptions() {
        if (reduction == Reduction.BAYER) {
            choose("Bayer matrix size", BayerSize.entries.map { it.label }, reductionOptions.bayerSize.ordinal) {
                reductionOptions = reductionOptions.copy(bayerSize = BayerSize.entries[it])
                prepareImage(quiet = true)
            }
        } else {
            choose("Scan direction", ScanDirection.entries.map { it.label }, reductionOptions.scanDirection.ordinal) {
                reductionOptions = reductionOptions.copy(scanDirection = ScanDirection.entries[it])
                prepareImage(quiet = true)
            }
            choose(
                "Error diffusion strength",
                diffusionStrengths.map { "$it%" },
                diffusionStrengths.indexOf(reductionOptions.diffusionStrength),
            ) {
                reductionOptions = reductionOptions.copy(diffusionStrength = diffusionStrengths[it])
                prepareImage(quiet = true)
            }
        }
    }

    private fun rotatedSource(
        clockwise: Boolean = false,
        mirror: Boolean = false,
    ): Bitmap {
        val photo = checkNotNull(source)
        val matrix = Matrix()
        if (mirror) matrix.postScale(-1f, 1f)
        if (clockwise) matrix.postRotate(90f)
        return Bitmap.createBitmap(photo, 0, 0, photo.width, photo.height, matrix, false)
    }

    private fun rotateSourceClockwise() {
        if (working || source == null) return
        val old = checkNotNull(source)
        val rotated = rotatedSource(clockwise = true)
        source = rotated
        old.recycle()
        crop = null
        val aspect = keychain?.profile?.aspect ?: 1.0
        cropDraft = CropRegion.fit(rotated.width, rotated.height, aspect)
        prepareImage(requestedResize = Resize.ADJUST, requestedCrop = cropDraft)
    }

    private fun mirrorSourceHorizontally() {
        if (working || source == null) return
        val old = checkNotNull(source)
        val oldWidth = old.width
        val mirrored = rotatedSource(mirror = true)
        source = mirrored
        old.recycle()
        val adjusted =
            cropDraft?.mirroredHorizontally(oldWidth)
                ?: CropRegion.fit(mirrored.width, mirrored.height, keychain?.profile?.aspect ?: 1.0)
        cropDraft = adjusted
        crop = crop?.mirroredHorizontally(oldWidth)
        prepareImage(requestedResize = Resize.ADJUST, requestedCrop = adjusted)
    }

    private fun renderCrop() {
        val photo = source ?: return
        val zoom =
            SeekBar(this).apply {
                id = View.generateViewId()
                max = 100
                minimumHeight = dp(48)
            }
        val initial = cropDraft ?: CropRegion.fit(photo.width, photo.height, keychain?.profile?.aspect ?: 1.0)
        val viewport =
            CropView(this, photo, initial) {
                cropDraft = it
            }
        viewport.onZoomChanged = { zoom.progress = it }
        zoom.progress = viewport.zoomPercent
        zoom.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(
                    bar: SeekBar,
                    progress: Int,
                    fromUser: Boolean,
                ) {
                    if (fromUser) viewport.zoomTo(progress / 100.0)
                }

                override fun onStartTrackingTouch(bar: SeekBar) = Unit

                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            },
        )
        val available = resources.configuration
        val targetAspect = keychain?.profile?.aspect ?: 1.0
        val viewportWidth = (available.screenWidthDp - 32).coerceAtLeast(120)
        val portrait = targetAspect < 1.0
        val preferredHeight = if (portrait) maxOf(viewportWidth, (viewportWidth / targetAspect).roundToInt()) else viewportWidth
        val viewportHeight = minOf(preferredHeight, available.screenHeightDp / 2, if (portrait) 480 else 320).coerceAtLeast(120)
        content.addView(viewport, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(viewportHeight)))
        content.addView(
            LinearLayout(this).apply {
                val transforms =
                    listOf(
                        "Rotate 90° clockwise" to ::rotateSourceClockwise,
                        "Mirror horizontally" to ::mirrorSourceHorizontally,
                    )
                for ((label, action) in transforms) {
                    addView(
                        Button(this@MainActivity).apply {
                            text = tr(label)
                            isAllCaps = false
                            isEnabled = !working
                            minimumHeight = dp(48)
                            setOnClickListener { action() }
                        },
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                    )
                }
            },
        )
        label("Drag to move · Pinch to zoom").gravity = Gravity.CENTER
        label("Zoom").labelFor = zoom.id
        content.addView(zoom, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        content.addButton("Reset", action = viewport::reset)
        footer.addPrimary("Apply") {
            val adjusted = cropDraft ?: initial
            screen = Screen.EDIT
            if (adjusted != crop || resize != Resize.ADJUST || prepared == null) {
                prepareImage(requestedResize = Resize.ADJUST, requestedCrop = adjusted)
            } else {
                navigate(Screen.EDIT)
            }
        }
    }

    private fun rememberGridPosition() {
        val current = grid ?: return
        val firstTile = current.getChildAt(0) ?: return
        gridPosition = current.firstVisiblePosition
        gridOffset = firstTile.top - current.listPaddingTop
    }

    private fun renderGallery() {
        val selection = selectedEntries
        if (selection == null) keychain?.profile?.let { label(it.label) }
        if (!editable) label(keychain?.paletteError ?: "This tag has no compatible color palette.")
        if (entries.isEmpty()) label("No saved images yet.")
        val galleryGrid =
            GridView(this).apply {
                numColumns = GridView.AUTO_FIT
                columnWidth = dp(100)
                horizontalSpacing = dp(8)
                verticalSpacing = dp(8)
                stretchMode = GridView.STRETCH_COLUMN_WIDTH
                adapter = GalleryTiles(this@MainActivity, entries, selection, !working, thumbnails)
                setOnItemClickListener { _, _, position, _ ->
                    val entry = entries[position]
                    if (selection == null) {
                        selectImage(entry)
                    } else {
                        selectedEntries = if (entry in selection) selection - entry else selection + entry
                        render()
                    }
                }
                setOnItemLongClickListener { _, _, position, _ ->
                    if (working || selection != null) {
                        false
                    } else {
                        selectedEntries = setOf(entries[position])
                        render()
                        true
                    }
                }
            }
        grid = galleryGrid
        content.addView(galleryGrid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        if (entries.isNotEmpty() && (gridPosition != 0 || gridOffset != 0)) {
            galleryGrid.setSelectionFromTop(gridPosition.coerceAtMost(entries.lastIndex), gridOffset)
        }
        if (selection == null) {
            if (editable) {
                footer.addPrimary(getString(R.string.add_photo), !working, ::pickPhoto)
            } else {
                footer.addPrimary("Read another tag", !working, ::startIdentification)
            }
        }
    }

    private fun renderDetail() {
        val selection = selected ?: return
        val image = selection.image
        val original = selection.original
        if (original == null) {
            preview(image)
        } else {
            content.addView(
                previewPair(original, image.bitmap(), "Reduction: ${selection.reduction?.label ?: "Default"}"),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
        }
        val reason = keychain?.let { Transfer.blockedReason(it, image) }
        if (reason == null) {
            footer.addPrimary("Transfer to keychain", !working) { prepareUpload(selection) }
        } else {
            label(reason)
            footer.addPrimary("Read another tag", !working, ::startIdentification)
        }
        content.addButton("Re-edit", !working) { reeditSelected() }
    }

    private fun reeditSelected() {
        val selection = selected ?: return
        val profile = keychain?.profile ?: return
        working = true
        notice = "Loading saved original…"
        render()
        worker.execute {
            val result =
                runCatching {
                    val original = requireNotNull(gallery.loadOriginal(selection.entry, profile)) { "The saved original is missing." }
                    val reduction = gallery.defaultReduction(selection.entry) ?: Reduction.NEAREST
                    ReeditData(original, reduction, gallery.reductionOptions(selection.entry), gallery.adjustments(selection.entry))
                }
            finishWork {
                result
                    .onSuccess { data ->
                        clearEditor()
                        source = data.original
                        prepared = null
                        crop = null
                        resize = Resize.STRETCH
                        reduction = data.reduction
                        reductionOptions = data.options
                        adjustments = data.adjustments
                        editingEntry = selection.entry
                        selected = null
                        notice = ""
                        navigate(Screen.EDIT)
                        prepareImage(requestedResize = Resize.STRETCH)
                    }.onFailure { notice = "Could not reopen the saved image. ${it.message.orEmpty()}" }
            }
        }
    }

    private fun confirmDelete(targets: List<GalleryEntry>) {
        val message =
            if (targets.size == 1) {
                "Delete this image from the gallery?"
            } else {
                "Delete ${targets.size} images from the gallery?"
            }
        confirm(message, "Cancel", "Delete") { deleteImages(targets) }
    }

    private fun confirm(
        title: String,
        cancel: String,
        accept: String,
        action: () -> Unit,
    ) {
        val dialog =
            AlertDialog
                .Builder(this)
                .setTitle(tr(title))
                .setNegativeButton(tr(cancel), null)
                .setPositiveButton(tr(accept)) { _, _ -> action() }
                .create()
        confirmation = dialog
        showConfirmationAgain = { confirm(title, cancel, accept, action) }
        dialog.setOnDismissListener {
            if (confirmation === dialog) {
                confirmation = null
                showConfirmationAgain = null
            }
        }
        dialog.show()
    }

    private fun deleteImages(targets: List<GalleryEntry>) {
        working = true
        notice = "Deleting images…"
        render()
        worker.execute {
            val removed = targets.filter { runCatching { gallery.delete(it) }.getOrDefault(false) }.toSet()
            finishWork {
                entries = entries.filterNot { it in removed }
                if (selected?.entry in removed) {
                    selected = null
                    navigate(Screen.GALLERY)
                }
                selectedEntries =
                    if (removed.size == targets.size) {
                        null
                    } else {
                        selectedEntries?.minus(removed)
                    }
                notice = if (removed.size == targets.size) "" else "Some images could not be deleted."
            }
        }
    }

    private fun saveLastKeychain(device: Keychain) {
        val profile = device.profile ?: return
        val palette = device.palette ?: return
        val tlvs =
            device.tlvs.entries
                .sortedBy { it.key }
                .joinToString("\n") { (tag, value) -> "$tag:${Base64.encodeToString(value, Base64.NO_WRAP)}" }
        val colors = palette.entries.joinToString(",") { (ink, code) -> "${ink.name}=$code" }
        getPreferences(MODE_PRIVATE)
            .edit()
            .putString("lastKeychainProfile", profile.name)
            .putString("lastKeychainCompression", device.compression.name)
            .putString("lastKeychainTlvs", tlvs)
            .putString("lastKeychainPalette", colors)
            .apply()
    }

    private fun restoreLastKeychain(): Keychain? {
        val prefs = getPreferences(MODE_PRIVATE)
        val profile = Profile.entries.find { it.name == prefs.getString("lastKeychainProfile", null) } ?: return null
        val compression = Compression.entries.find { it.name == prefs.getString("lastKeychainCompression", null) } ?: return null
        val palette =
            prefs
                .getString("lastKeychainPalette", null)
                ?.split(',')
                ?.mapNotNull { entry ->
                    val parts = entry.split('=', limit = 2)
                    if (parts.size != 2) return@mapNotNull null
                    val ink = Ink.entries.find { it.name == parts[0] } ?: return@mapNotNull null
                    val code = parts[1].toIntOrNull() ?: return@mapNotNull null
                    ink to code
                }?.toMap()
                ?.takeIf { it.keys == profile.fallback.keys } ?: return null
        val tlvs =
            prefs
                .getString("lastKeychainTlvs", null)
                ?.lineSequence()
                ?.filter { it.isNotBlank() }
                ?.mapNotNull { line ->
                    val separator = line.indexOf(':')
                    if (separator <= 0) return@mapNotNull null
                    val tag = line.substring(0, separator).toIntOrNull() ?: return@mapNotNull null
                    val encoded = line.substring(separator + 1)
                    val value = runCatching { Base64.decode(encoded, Base64.NO_WRAP) }.getOrNull() ?: return@mapNotNull null
                    tag to value
                }?.toMap() ?: return null
        return Keychain(tlvs, profile, profile.label, compression, palette)
    }

    private fun refreshKey(profile: Profile) = "refreshMillis.${profile.name}"

    private fun renderSettings() {
        heading("Language")
        val languagePreferences = getSharedPreferences("uiPreferences", MODE_PRIVATE)
        val languageTags = listOf("", "en", "zh-CN")
        val languageLabels = listOf("System default", "English", getString(R.string.language_chinese))
        val currentLanguage = languagePreferences.getString("languageTag", "") ?: ""
        choose("App language", languageLabels, languageTags.indexOf(currentLanguage).coerceAtLeast(0)) {
            languagePreferences.edit().putString("languageTag", languageTags[it]).apply()
            recreate()
        }
        heading("Transfer")
        choose("Compression", LzoPolicy.entries.map { it.label }, policy.ordinal) {
            policy = LzoPolicy.entries[it]
            getPreferences(MODE_PRIVATE).edit().putString("lzoPolicy", policy.name).apply()
        }
        heading("Image centering (write only)")
        label("Shifts the written frame by at most ${ImageOffset.MAX_OFFSET}px. Image data and gallery previews do not change.")
        renderCentering()
        heading("Display refresh")
        label("The transfer screen uses past refresh times to estimate progress.")
        val prefs = getPreferences(MODE_PRIVATE)
        content.addButton("Reset refresh estimates", Profile.entries.any { prefs.contains(refreshKey(it)) }) {
            confirm("Reset saved refresh estimates?", "Cancel", "Reset") {
                prefs.edit().apply { Profile.entries.forEach { remove(refreshKey(it)) } }.apply()
                notice = "Saved refresh estimates cleared."
                render()
            }
        }
        content.addButton("About epup-3s") { navigate(Screen.ABOUT) }
    }

    private fun renderAbout() {
        heading("About epup-3s")
        label("Original project")
        label("Author: dayflower")
        label("https://github.com/dayflower/epup")
        content.addButton("Open original project on GitHub") { openExternalLink("https://github.com/dayflower/epup") }
        label("Modified project")
        label("Author: SnDream")
        label("https://github.com/SnDream/epup")
        content.addButton("Open modified project on GitHub") { openExternalLink("https://github.com/SnDream/epup") }
    }

    private fun openExternalLink(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            notice = "Could not open the link."
            render()
        }
    }

    private fun renderTransfer() {
        transferLabel =
            label("").apply {
                textSize = 20f
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
        if (working) {
            transferBar =
                ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 1000
                    content.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(16)))
                }
        }
        updateTransferStatus()
        if (working) return
        when (val state = uploadState) {
            UploadState.Waiting -> {
                if (nfc?.isEnabled != true) renderNfcAvailability()
                footer.addButton("Cancel", action = ::goBack)
            }
            is UploadState.Failed -> {
                if (state.refreshUnconfirmed) {
                    label("Check the image on the keychain display.")
                    footer.addButton("Back to image details", action = ::goBack)
                } else {
                    selected?.let { selection ->
                        footer.addPrimary("Retry transfer") { prepareUpload(selection) }
                    }
                }
            }
            is UploadState.Running -> {
                if (state.progress is Progress.Completed) footer.addPrimary("Done", action = ::goBack)
            }
            else -> Unit
        }
    }

    private fun updateTransferStatus() {
        transferLabel?.text =
            tr(
                when (val state = uploadState) {
                    UploadState.Preparing -> "Preparing image for transfer…"
                    UploadState.Waiting -> if (nfc?.isEnabled == true) "Hold the keychain against the phone to begin." else ""
                    UploadState.Checking -> "Checking the keychain…"
                    is UploadState.Running ->
                        when (val progress = state.progress) {
                            is Progress.Transferring ->
                                "Transferring image · ${progress.sent} / ${progress.total}\nKeep the phone against the keychain."
                            is Progress.Refreshing -> "Updating the keychain display…\nKeep the phone against the keychain."
                            is Progress.Completed -> "Display update complete."
                        }
                    is UploadState.Failed -> state.message
                },
            )
        updateTransferBar()
    }

    private fun updateTransferBar() {
        ui.removeCallbacks(updateRefreshBar)
        val bar = transferBar ?: return
        val progress = (uploadState as? UploadState.Running)?.progress
        val elapsed =
            (progress as? Progress.Refreshing)?.let {
                (SystemClock.elapsedRealtime() - it.startedAtMillis).coerceAtLeast(0)
            }
        val fraction =
            when (progress) {
                is Progress.Transferring -> progress.sent.toDouble() / progress.total
                is Progress.Refreshing -> elapsed?.takeIf { it < refreshEstimate }?.toDouble()?.div(refreshEstimate)
                is Progress.Completed -> 1.0
                null -> if (uploadState == UploadState.Preparing || uploadState == UploadState.Checking) null else 0.0
            }
        bar.isIndeterminate = fraction == null
        if (fraction != null) bar.progress = (fraction * bar.max).toInt()
        if (foreground && elapsed != null && elapsed < refreshEstimate) {
            ui.postDelayed(updateRefreshBar, minOf(100, refreshEstimate - elapsed))
        }
    }

    private fun uploadError(error: Throwable): String {
        val lost = generateSequence(error) { it.cause }.any { it is TagLostException }
        if (!lost) return error.message ?: "The NFC exchange failed."
        return when ((error as? TransferError)?.phase) {
            TransferPhase.REFRESH -> "The keychain moved out of range. The display update could not be confirmed."
            TransferPhase.IMAGE -> "The keychain moved out of range during transfer."
            else -> "The keychain moved out of range before the transfer started."
        }
    }

    private fun renderNfcAvailability() {
        if (nfc == null) {
            heading("NFC unavailable")
            label("This phone has no NFC adapter.")
        } else if (nfc?.isEnabled == false) {
            heading("NFC is turned off")
            footer.addPrimary("Open NFC settings") { startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) }
        }
    }

    private fun choose(
        label: String,
        options: List<String>,
        current: Int,
        onChange: (Int) -> Unit,
    ) {
        val caption = label(label)
        val spinner =
            Spinner(this).apply {
                id = android.view.View.generateViewId()
                isEnabled = !working
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, options.map(::tr))
                setSelection(current)
                onItemSelectedListener =
                    object : android.widget.AdapterView.OnItemSelectedListener {
                        override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit

                        override fun onItemSelected(
                            parent: android.widget.AdapterView<*>?,
                            view: android.view.View?,
                            position: Int,
                            id: Long,
                        ) {
                            if (!working && position != current) onChange(position)
                        }
                    }
            }
        caption.labelFor = spinner.id
        spinner.minimumHeight = dp(48)
        content.addView(spinner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun preview(image: PreparedImage) {
        content.addView(
            ImageView(this).apply {
                contentDescription = tr("Reduction preview")
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageBitmap(image.bitmap())
                setOnClickListener { showFullscreenImage(image.bitmap(), "Reduction preview") }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(240)),
        )
    }

    private fun previewPair(
        original: Bitmap,
        reduced: Bitmap,
        rightTitle: String,
    ): LinearLayout {
        val row =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
        for ((title, bitmap) in listOf("Original" to original, rightTitle to reduced)) {
            row.addView(
                LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                    addView(
                        TextView(this@MainActivity).apply {
                            text = tr(title)
                            textSize = 14f
                            gravity = Gravity.CENTER
                            setTextColor(getColor(R.color.body_text))
                            maxLines = 2
                            minHeight = dp(40)
                        },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)),
                    )
                    addView(
                        ImageView(this@MainActivity).apply {
                            scaleType = ImageView.ScaleType.FIT_CENTER
                            setBackgroundColor(getColor(R.color.gallery_tile_background))
                            contentDescription = tr("$title. Tap to view full screen.")
                            setImageBitmap(bitmap)
                            setOnClickListener { showFullscreenImage(bitmap, title) }
                        },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(230)),
                    )
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
        }
        return row
    }

    private fun showFullscreenImage(
        bitmap: Bitmap,
        title: String,
    ) {
        val dialog = Dialog(this)
        val image =
            ImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setBackgroundColor(Color.BLACK)
                contentDescription = tr("$title full screen preview. Tap to close.")
                setImageBitmap(bitmap)
                setOnClickListener { dialog.dismiss() }
            }
        dialog.setContentView(
            image,
            WindowManager.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.BLACK))
        dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        dialog.show()
        dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
    }

    private fun heading(text: String) {
        label(text).apply {
            textSize = 28f
            setTextColor(getColor(R.color.heading_text))
            isAccessibilityHeading = true
        }
    }

    private fun label(value: String): TextView = text(value).also(content::addView)

    private fun text(value: String): TextView =
        TextView(this).apply {
            text = tr(value)
            textSize = 16f
            setTextColor(getColor(R.color.body_text))
            setPadding(0, dp(6), 0, dp(6))
        }

    private fun LinearLayout.addButton(
        label: String,
        enabled: Boolean = true,
        primary: Boolean = false,
        action: () -> Unit,
    ) {
        addView(
            Button(this@MainActivity, null, if (primary) android.R.attr.buttonStyle else android.R.attr.borderlessButtonStyle).apply {
                text = tr(label)
                isEnabled = enabled
                isAllCaps = false
                minimumHeight = dp(48)
                if (primary && enabled) emphasize()
                setOnClickListener { action() }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
    }

    private fun LinearLayout.addPrimary(
        label: String,
        enabled: Boolean = true,
        action: () -> Unit,
    ) = addButton(label, enabled, primary = true, action = action)

    private fun Button.emphasize() {
        backgroundTintList = ColorStateList.valueOf(getColor(R.color.gallery_tile_accent))
        setTextColor(getColor(R.color.gallery_tile_on_accent))
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}
