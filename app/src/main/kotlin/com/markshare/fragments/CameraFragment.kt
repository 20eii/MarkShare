package com.markshare.fragments

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.res.Configuration
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.util.DisplayMetrics
import android.util.Log
import android.util.Rational
import android.util.Size
import android.view.GestureDetector
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.Toast
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.video.*
import androidx.camera.core.ImageCapture.*
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.navigation.Navigation
import coil.load
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.transform.CircleCropTransformation
import com.markshare.R
import com.markshare.analyzer.LuminosityAnalyzer
import com.markshare.databinding.FragmentCameraBinding
import com.markshare.enums.CameraTimer
import com.markshare.utils.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import java.io.File
import java.util.concurrent.ExecutionException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.properties.Delegates

@ExperimentalCamera2Interop
class CameraFragment : BaseFragment<FragmentCameraBinding>(R.layout.fragment_camera) {
    // An instance for display manager to get display change callbacks
    private val displayManager by lazy { requireContext().getSystemService(Context.DISPLAY_SERVICE) as DisplayManager }

    // An instance of a helper function to work with Shared Preferences
    private val prefs by lazy { SharedPrefsManager.newInstance(requireContext()) }

    private var preview: Preview? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var imageAnalyzer: ImageAnalysis? = null
    private var camera: Camera? = null
    private var motionCapture: VideoCapture<Recorder>? = null
    private var motionRecording: Recording? = null
    private var motionJob: Job? = null
    private var selectedRatio = "4:3"
    private var selectedResolution = 0
    private var motionPhotoEnabled = false
    private var selectedFilter = CaptureRequest.CONTROL_EFFECT_MODE_OFF
    private var selectedExposure = 0
    private var selectedExtension = ExtensionMode.NONE

    // A lazy instance of the current fragment's view binding
    override val binding: FragmentCameraBinding by lazy { FragmentCameraBinding.inflate(layoutInflater) }

    private var displayId = -1
    private var quickControlsExpanded = false
    private var quickPillSizeAnimator: ValueAnimator? = null

    // Selector showing which camera is selected (front or back)
    private var lensFacing = CameraSelector.DEFAULT_BACK_CAMERA

    // Selector showing which flash mode is selected (on, off or auto)
    private var flashMode by Delegates.observable(FLASH_MODE_OFF) { _, _, new ->
        binding.btnFlash.setImageResource(
            when (new) {
                FLASH_MODE_ON -> R.drawable.ic_flash_on
                FLASH_MODE_AUTO -> R.drawable.ic_flash_auto
                else -> R.drawable.ic_flash_off
            }
        )
    }

    // Selector showing is grid enabled or not
    private var hasGrid = false

    // Selector showing is hdr enabled or not (will work, only if device's camera supports hdr on hardware level)
    private var hasHdr = false

    // Selector showing is there any selected timer and it's value (3s or 10s)
    private var selectedTimer = CameraTimer.OFF

    /**
     * A display listener for orientation changes that do not trigger a configuration
     * change, for example if we choose to override config change in manifest or for 180-degree
     * orientation changes.
     */
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit

        @SuppressLint("UnsafeExperimentalUsageError", "UnsafeOptInUsageError")
        override fun onDisplayChanged(displayId: Int) = view?.let { view ->
            if (displayId == this@CameraFragment.displayId) {
                preview?.targetRotation = view.display.rotation
                imageCapture?.targetRotation = view.display.rotation
                imageAnalyzer?.targetRotation = view.display.rotation
            }
        } ?: Unit
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        flashMode = prefs.getInt(KEY_FLASH, FLASH_MODE_OFF)
        hasGrid = prefs.getBoolean(KEY_GRID, false)
        hasHdr = prefs.getBoolean(KEY_HDR, false)
        selectedTimer = CameraTimer.values().getOrElse(prefs.getInt(KEY_TIMER, 0)) { CameraTimer.OFF }.let { if (it == CameraTimer.S3) CameraTimer.OFF else it }
        prefs.putInt(KEY_TIMER, selectedTimer.ordinal)
        selectedRatio = prefs.getString(KEY_RATIO, "4:3")
        selectedResolution = prefs.getInt(KEY_RESOLUTION, 0).coerceIn(0, 1)
        prefs.putInt(KEY_RESOLUTION, selectedResolution)
        motionPhotoEnabled = prefs.getBoolean(KEY_MOTION, false)
        selectedFilter = prefs.getInt(KEY_FILTER, CaptureRequest.CONTROL_EFFECT_MODE_OFF)
        selectedExposure = prefs.getInt(KEY_EXPOSURE, 0)
        selectedExtension = prefs.getInt(KEY_EXTENSION, if (hasHdr) ExtensionMode.HDR else ExtensionMode.NONE)
        hasHdr = selectedExtension == ExtensionMode.HDR
        initViews()

        displayManager.registerDisplayListener(displayListener, null)

        binding.run {
            viewFinder.addOnAttachStateChangeListener(object :
                View.OnAttachStateChangeListener {
                override fun onViewDetachedFromWindow(v: View) =
                    displayManager.registerDisplayListener(displayListener, null)

                override fun onViewAttachedToWindow(v: View) =
                    displayManager.unregisterDisplayListener(displayListener)
            })

            sliderExposure.addOnChangeListener { _, value, fromUser ->
                if (fromUser) {
                    selectedExposure = value.toInt()
                    prefs.putInt(KEY_EXPOSURE, selectedExposure)
                    camera?.cameraControl?.setExposureCompensationIndex(selectedExposure)
                    updateQuickIconState()
                }
            }
            btnTakePicture.setOnClickListener { takePicture() }
            btnGallery.setOnClickListener { openPreview() }
            btnSwitchCamera.setOnClickListener { toggleCamera() }
            quickControlsPanel.quickControlsToggle.setOnClickListener { toggleQuickControls() }
            quickControlsPanel.quickSettings.setOnClickListener { showQuickSettings() }
            quickControlsPanel.quickFlash.setOnClickListener { showQuickFlash() }
            quickControlsPanel.quickTimer.setOnClickListener { showQuickTimer() }
            quickControlsPanel.quickRatio.setOnClickListener { showQuickRatio() }
            quickControlsPanel.quickResolution.setOnClickListener { showQuickResolution() }
            quickControlsPanel.quickMotionPhoto.setOnClickListener { showMotionPhoto() }
            quickControlsPanel.quickExposure.setOnClickListener { showQuickExposure() }
            quickControlsPanel.quickFilters.setOnClickListener { showQuickFilters() }
            quickControlsPanel.quickFaceEffects.setOnClickListener { showFaceEffects() }
            btnTimer.setOnClickListener { selectTimer() }
            btnGrid.setOnClickListener { toggleGrid() }
            btnFlash.setOnClickListener { selectFlash() }
            btnHdr.setOnClickListener { toggleHdr() }
            btnTimerOff.setOnClickListener { closeTimerAndSelect(CameraTimer.OFF) }
            btnTimer3.setOnClickListener { closeTimerAndSelect(CameraTimer.S3) }
            btnTimer10.setOnClickListener { closeTimerAndSelect(CameraTimer.S10) }
            btnFlashOff.setOnClickListener { closeFlashAndSelect(FLASH_MODE_OFF) }
            btnFlashOn.setOnClickListener { closeFlashAndSelect(FLASH_MODE_ON) }
            btnFlashAuto.setOnClickListener { closeFlashAndSelect(FLASH_MODE_AUTO) }
            btnExposure.setOnClickListener { flExposure.visibility = View.VISIBLE }
            flExposure.setOnClickListener { flExposure.visibility = View.GONE }

            // This swipe gesture adds a fun gesture to switch between video and photo
            val swipeGestures = SwipeGestureDetector().apply {
                setSwipeCallback(right = {
                    Navigation.findNavController(view).navigate(R.id.action_camera_to_video)
                })
            }
            val gestureDetectorCompat = GestureDetector(requireContext(), swipeGestures)
            viewFinder.setOnTouchListener { _, motionEvent ->
                if (gestureDetectorCompat.onTouchEvent(motionEvent)) return@setOnTouchListener false
                return@setOnTouchListener true
            }
        }
    }

    /**
     * Create some initial states
     * */
    private fun configureQuickControlIcons() {
        val size = quickDp(40)
        val entries = listOf(
            Triple(binding.quickControlsPanel.quickSettings, "Settings", R.drawable.ic_samsung_quick_settings),
            Triple(binding.quickControlsPanel.quickFlash, "Flash", R.drawable.ic_samsung_quick_flash_off),
            Triple(binding.quickControlsPanel.quickTimer, "Timer", R.drawable.ic_samsung_quick_timer_off),
            Triple(binding.quickControlsPanel.quickRatio, "Ratio", R.drawable.ic_samsung_quick_ratio_4v3),
            Triple(binding.quickControlsPanel.quickResolution, "Resolution", R.drawable.ic_samsung_quick_resolution_16),
            Triple(binding.quickControlsPanel.quickMotionPhoto, "Motion photo", R.drawable.ic_samsung_quick_motion_photo_off),
            Triple(binding.quickControlsPanel.quickExposure, "Exposure", R.drawable.ic_samsung_quick_exposure_off),
            Triple(binding.quickControlsPanel.quickFilters, "Filters", R.drawable.ic_samsung_quick_filter_off),
            Triple(binding.quickControlsPanel.quickFaceEffects, "Face effects", R.drawable.ic_samsung_quick_face_off)
        )
        entries.forEach { (item, label, drawableId) ->
            val icon = ContextCompat.getDrawable(requireContext(), drawableId) ?: return@forEach
            icon.setBounds(0, 0, size, size)
            item.text = ""
            item.contentDescription = label
            item.setCompoundDrawables(null, icon, null, null)
        }
    }

    private fun initViews() {
        quickControlsExpanded = false
        binding.quickControlsPanel.root.isActivated = false
        binding.quickControlsPanel.quickControlsToggle.isSelected = false
        binding.quickControlsPanel.quickContentHost.visibility = View.GONE
        binding.quickControlsPanel.quickSubPanel.visibility = View.GONE
        configureQuickControlIcons()
        updateQuickIconState()
        binding.btnGrid.setImageResource(if (hasGrid) R.drawable.ic_grid_on else R.drawable.ic_grid_off)
        binding.groupGridLines.visibility = if (hasGrid) View.VISIBLE else View.GONE
        adjustInsets()
    }

    /**
     * This methods adds all necessary margins to some views based on window insets and screen orientation
     * */
    private fun adjustInsets() {
        activity?.window?.fitSystemWindows()
        binding.btnTakePicture.onWindowInsets { view, windowInsets ->
            if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) {
                view.bottomMargin =
                    windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            } else {
                view.endMargin = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).right
            }
        }
        binding.btnTimer.onWindowInsets { view, windowInsets ->
            view.topMargin = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).top
        }
        binding.llTimerOptions.onWindowInsets { view, windowInsets ->
            if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) {
                view.topPadding =
                    windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).top
            } else {
                view.startPadding =
                    windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).left
            }
        }
        binding.llFlashOptions.onWindowInsets { view, windowInsets ->
            if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) {
                view.topPadding =
                    windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).top
            } else {
                view.startPadding =
                    windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).left
            }
        }
    }

    /**
     * Change the facing of camera
     *  toggleButton() function is an Extension function made to animate button rotation
     * */
    @SuppressLint("RestrictedApi")
    fun toggleCamera() = binding.btnSwitchCamera.toggleButton(
        flag = lensFacing == CameraSelector.DEFAULT_BACK_CAMERA,
        rotationAngle = 180f,
        firstIcon = R.drawable.ic_outline_camera_rear,
        secondIcon = R.drawable.ic_outline_camera_front,
    ) {
        lensFacing = if (it) {
            CameraSelector.DEFAULT_BACK_CAMERA
        } else {
            CameraSelector.DEFAULT_FRONT_CAMERA
        }

        startCamera()
    }

    /**
     * Navigate to PreviewFragment
     * */
    private fun openPreview() {
        if (getMedia().isEmpty()) return
        view?.let { Navigation.findNavController(it).navigate(R.id.action_camera_to_preview) }
    }

    private fun quickDp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun animateQuickPillSize(expanded: Boolean, onEnd: (() -> Unit)? = null) {
        val pill = binding.quickControlsPanel.root
        quickPillSizeAnimator?.cancel()
        quickPillSizeAnimator = null

        val params = pill.layoutParams
        val startWidth = params.width.takeIf { it > 0 } ?: pill.width
        val startHeight = params.height.takeIf { it > 0 } ?: pill.height
        val parentWidth = (pill.parent as? View)?.width ?: pill.width
        val targetWidth = if (expanded) {
            (parentWidth - quickDp(20)).coerceAtLeast(quickDp(48))
        } else {
            quickDp(48)
        }
        val targetHeight = if (expanded) quickDp(60) else quickDp(48)
        var wasCancelled = false

        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (expanded) 280L else 220L
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener { valueAnimator ->
                val fraction = valueAnimator.animatedValue as Float
                params.width = (startWidth + (targetWidth - startWidth) * fraction).toInt()
                params.height = (startHeight + (targetHeight - startHeight) * fraction).toInt()
                pill.layoutParams = params
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: android.animation.Animator) {
                    wasCancelled = true
                }

                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (!wasCancelled && quickPillSizeAnimator === animation) {
                        params.width = targetWidth
                        params.height = targetHeight
                        pill.layoutParams = params
                        onEnd?.invoke()
                    }
                    if (quickPillSizeAnimator === animation) {
                        quickPillSizeAnimator = null
                    }
                }
            })
        }
        quickPillSizeAnimator = animator
        animator.start()
    }

    private data class QuickChoice(val label: String, val selected: Boolean = false, val enabled: Boolean = true, val iconRes: Int, val badge: String? = null, val action: () -> Unit)

    private fun setQuickIcon(item: android.widget.TextView, resource: Int) {
        val icon = ContextCompat.getDrawable(requireContext(), resource) ?: return
        icon.setBounds(0, 0, quickDp(40), quickDp(40))
        item.setCompoundDrawables(null, icon, null, null)
    }

    private fun updateQuickIconState() {
        val p = binding.quickControlsPanel
        val flashIcon = when (flashMode) {
            FLASH_MODE_ON -> R.drawable.ic_samsung_quick_flash_on
            FLASH_MODE_AUTO -> R.drawable.ic_samsung_quick_flash_auto
            else -> R.drawable.ic_samsung_quick_flash_off
        }
        setQuickIcon(p.quickFlash, flashIcon)
        p.quickFlash.contentDescription = "Flash " + when (flashMode) {
            FLASH_MODE_ON -> "On"
            FLASH_MODE_AUTO -> "Auto"
            else -> "Off"
        }

        val timerIcon = when (selectedTimer) {
            CameraTimer.S2 -> R.drawable.ic_samsung_quick_timer_2
            CameraTimer.S5 -> R.drawable.ic_samsung_quick_timer_5
            CameraTimer.S10 -> R.drawable.ic_samsung_quick_timer_10
            else -> R.drawable.ic_samsung_quick_timer_off
        }
        setQuickIcon(p.quickTimer, timerIcon)
        p.quickTimer.contentDescription = "Timer ${selectedTimer.name}"

        val ratioIcon = when (selectedRatio) {
            "16:9" -> R.drawable.ic_samsung_quick_ratio_16v9
            "1:1" -> R.drawable.ic_samsung_quick_ratio_1v1
            "Full" -> R.drawable.ic_samsung_quick_ratio_full
            else -> R.drawable.ic_samsung_quick_ratio_4v3
        }
        setQuickIcon(p.quickRatio, ratioIcon)
        p.quickRatio.contentDescription = "Ratio $selectedRatio"

        setQuickIcon(p.quickResolution,
            if (selectedResolution == 1) R.drawable.ic_samsung_quick_resolution_12
            else R.drawable.ic_samsung_quick_resolution_16)
        p.quickResolution.contentDescription = "Resolution preset $selectedResolution"

        setQuickIcon(p.quickMotionPhoto,
            if (motionPhotoEnabled) R.drawable.ic_samsung_quick_motion_photo_on
            else R.drawable.ic_samsung_quick_motion_photo_off)
        p.quickMotionPhoto.contentDescription = if (motionPhotoEnabled) "Motion photo on" else "Motion photo off"

        setQuickIcon(p.quickExposure,
            if (selectedExposure == 0) R.drawable.ic_samsung_quick_exposure_off
            else R.drawable.ic_samsung_quick_exposure_on)
        p.quickExposure.contentDescription = "Exposure index $selectedExposure"

        setQuickIcon(p.quickFilters,
            if (selectedFilter == CaptureRequest.CONTROL_EFFECT_MODE_OFF) R.drawable.ic_samsung_quick_filter_off
            else R.drawable.ic_samsung_quick_filter_on)
        p.quickFilters.contentDescription = if (selectedFilter == CaptureRequest.CONTROL_EFFECT_MODE_OFF) "Filters off" else "Filter active"

        setQuickIcon(p.quickFaceEffects,
            if (selectedExtension == ExtensionMode.FACE_RETOUCH) R.drawable.ic_samsung_quick_face_on
            else R.drawable.ic_samsung_quick_face_off)
        p.quickFaceEffects.contentDescription = if (selectedExtension == ExtensionMode.FACE_RETOUCH) "Face retouch on" else "Face retouch off"
    }

    private fun showQuickSubmenu(title: String, items: List<QuickChoice>) {
        if (!quickControlsExpanded) return
        val p = binding.quickControlsPanel
        QuickControlMenu.render(requireContext(), p.quickSubOptions,
            items.map { item -> QuickControlChoice(item.label, item.selected, item.enabled, item.iconRes, item.badge) { item.action() } }
        ) {
            Toast.makeText(requireContext(), "Tidak didukung kamera ini", Toast.LENGTH_SHORT).show()
        }
        p.quickMainList.animate().cancel()
        p.quickSubPanel.animate().cancel()
        p.quickMainList.animate().alpha(0f).translationX(-quickDp(8).toFloat()).setDuration(100L)
            .withEndAction {
                p.quickMainList.visibility = View.GONE
                p.quickSubPanel.contentDescription = title
                p.quickSubPanel.visibility = View.VISIBLE
                p.quickSubPanel.alpha = 0f
                p.quickSubPanel.translationX = quickDp(8).toFloat()
                p.quickSubPanel.animate().alpha(1f).translationX(0f).setDuration(170L).start()
            }.start()
    }

    private fun showQuickSettings() = showQuickSubmenu("Settings", listOf(
        QuickChoice(if (hasGrid) "Grid on" else "Grid off", hasGrid, true, if (hasGrid) R.drawable.ic_grid_on else R.drawable.ic_grid_off) {
            setGridEnabled(!hasGrid)
            closeQuickSubmenu()
        },
        QuickChoice(if (selectedExtension == ExtensionMode.HDR) "HDR on" else "HDR off", selectedExtension == ExtensionMode.HDR, true,
            if (selectedExtension == ExtensionMode.HDR) R.drawable.ic_hdr_on else R.drawable.ic_hdr_off) {
            setCameraExtension(ExtensionMode.HDR, selectedExtension != ExtensionMode.HDR)
            closeQuickSubmenu()
        }
    ))

    private fun showQuickFlash() = showQuickSubmenu("Flash", listOf(
        QuickChoice("Off", flashMode == FLASH_MODE_OFF, true, R.drawable.ic_samsung_quick_flash_off) { setQuickFlash(FLASH_MODE_OFF) },
        QuickChoice("Auto", flashMode == FLASH_MODE_AUTO, true, R.drawable.ic_samsung_quick_flash_auto) { setQuickFlash(FLASH_MODE_AUTO) },
        QuickChoice("On", flashMode == FLASH_MODE_ON, true, R.drawable.ic_samsung_quick_flash_on) { setQuickFlash(FLASH_MODE_ON) }
    ))

    private fun setQuickFlash(value: Int) {
        flashMode = value
        imageCapture?.flashMode = value
        prefs.putInt(KEY_FLASH, value)
        updateQuickIconState()
        closeQuickSubmenu()
    }

    private fun showQuickTimer() = showQuickSubmenu("Timer", listOf(
        QuickChoice("Off", selectedTimer == CameraTimer.OFF, true, R.drawable.ic_samsung_quick_timer_off) { setQuickTimer(CameraTimer.OFF) },
        QuickChoice("2 s", selectedTimer == CameraTimer.S2, true, R.drawable.ic_samsung_quick_timer_2) { setQuickTimer(CameraTimer.S2) },
        QuickChoice("5 s", selectedTimer == CameraTimer.S5, true, R.drawable.ic_samsung_quick_timer_5) { setQuickTimer(CameraTimer.S5) },
        QuickChoice("10 s", selectedTimer == CameraTimer.S10, true, R.drawable.ic_samsung_quick_timer_10) { setQuickTimer(CameraTimer.S10) }
    ))

    private fun setQuickTimer(value: CameraTimer) {
        selectedTimer = value
        prefs.putInt(KEY_TIMER, value.ordinal)
        updateQuickIconState()
        closeQuickSubmenu()
    }

    private fun showQuickRatio() = showQuickSubmenu("Ratio", listOf(
        QuickChoice("4:3", selectedRatio == "4:3", true, R.drawable.ic_samsung_quick_ratio_4v3) { selectQuickRatio("4:3") },
        QuickChoice("16:9", selectedRatio == "16:9", true, R.drawable.ic_samsung_quick_ratio_16v9) { selectQuickRatio("16:9") },
        QuickChoice("1:1", selectedRatio == "1:1", true, R.drawable.ic_samsung_quick_ratio_1v1) { selectQuickRatio("1:1") },
        QuickChoice("Full", selectedRatio == "Full", true, R.drawable.ic_samsung_quick_ratio_full) { selectQuickRatio("Full") }
    ))

    private fun selectQuickRatio(ratio: String) {
        selectedRatio = ratio
        prefs.putString(KEY_RATIO, ratio)
        updateQuickIconState()
        closeQuickSubmenu()
        startCamera()
    }

    private fun showQuickResolution() = showQuickSubmenu("Resolution", listOf(
        QuickChoice("Max", selectedResolution == 0, true, R.drawable.ic_samsung_quick_resolution_16) { setPhotoResolution(0) },
        QuickChoice("12 MP", selectedResolution == 1, true, R.drawable.ic_samsung_quick_resolution_12) { setPhotoResolution(1) }
    ))

    private fun setPhotoResolution(value: Int) {
        selectedResolution = value.coerceIn(0, 1)
        prefs.putInt(KEY_RESOLUTION, selectedResolution)
        updateQuickIconState()
        closeQuickSubmenu()
        startCamera()
    }

    private fun showMotionPhoto() = showQuickSubmenu("Motion photo", listOf(
        QuickChoice("Off", !motionPhotoEnabled, true, R.drawable.ic_samsung_quick_motion_photo_off) { setMotionPhoto(false) },
        QuickChoice("On", motionPhotoEnabled, true, R.drawable.ic_samsung_quick_motion_photo_on) { setMotionPhoto(true) }
    ))

    private fun setMotionPhoto(value: Boolean) {
        motionPhotoEnabled = value
        prefs.putBoolean(KEY_MOTION, value)
        if (value && selectedExtension != ExtensionMode.NONE) {
            selectedExtension = ExtensionMode.NONE
            hasHdr = false
            prefs.putInt(KEY_EXTENSION, ExtensionMode.NONE)
            prefs.putBoolean(KEY_HDR, false)
        }
        updateQuickIconState()
        closeQuickSubmenu()
        startCamera()
    }

    private fun showQuickExposure() {
        val state = camera?.cameraInfo?.exposureState
        if (state == null) {
            showQuickSubmenu("Exposure", listOf(QuickChoice("Unavailable", enabled = false, iconRes = R.drawable.ic_samsung_quick_exposure_off) {}))
            return
        }
        val range = state.exposureCompensationRange
        val step = state.exposureCompensationStep.toFloat().takeIf { it > 0f } ?: 1f
        val indices = (-2..2).map { (it / step).roundToInt().coerceIn(range.lower, range.upper) }.distinct()
        showQuickSubmenu("EV", indices.map { index ->
            val ev = index * step
            val amount = "%.1f".format(ev)
            QuickChoice(if (ev > 0f) "+$amount EV" else "$amount EV", selectedExposure == index, true, if (selectedExposure == index) R.drawable.ic_samsung_quick_exposure_on else R.drawable.ic_samsung_quick_exposure_off, amount) {
                selectedExposure = index
                prefs.putInt(KEY_EXPOSURE, index)
                camera?.cameraControl?.setExposureCompensationIndex(index)
                updateQuickIconState()
                closeQuickSubmenu()
            }
        })
    }

    private fun supportedFilterModes(): Set<Int> = try {
        camera?.let {
            Camera2CameraInfo.from(it.cameraInfo)
                .getCameraCharacteristic(CameraCharacteristics.CONTROL_AVAILABLE_EFFECTS)?.toSet()
        } ?: emptySet()
    } catch (_: Exception) { emptySet() }

    private fun applyQuickFilter() {
        val current = camera ?: return
        if (selectedFilter != CaptureRequest.CONTROL_EFFECT_MODE_OFF && selectedFilter !in supportedFilterModes()) return
        try {
            Camera2CameraControl.from(current.cameraControl).setCaptureRequestOptions(
                androidx.camera.camera2.interop.CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(CaptureRequest.CONTROL_EFFECT_MODE, selectedFilter)
                    .build()
            )
        } catch (error: Exception) {
            Log.w(TAG, "Unable to apply camera filter", error)
        }
    }

    private fun showQuickFilters() {
        val supported = supportedFilterModes()
        showQuickSubmenu("Filters", listOf(
            "Off" to CaptureRequest.CONTROL_EFFECT_MODE_OFF,
            "Mono" to CaptureRequest.CONTROL_EFFECT_MODE_MONO,
            "Sepia" to CaptureRequest.CONTROL_EFFECT_MODE_SEPIA,
            "Negative" to CaptureRequest.CONTROL_EFFECT_MODE_NEGATIVE
        ).map { (label, mode) ->
            QuickChoice(label, selectedFilter == mode, mode == CaptureRequest.CONTROL_EFFECT_MODE_OFF || mode in supported, if (selectedFilter == mode) R.drawable.ic_samsung_quick_filter_on else R.drawable.ic_samsung_quick_filter_off, label.uppercase()) {
                selectedFilter = mode
                prefs.putInt(KEY_FILTER, mode)
                applyQuickFilter()
                updateQuickIconState()
                closeQuickSubmenu()
            }
        })
    }

    private fun showFaceEffects() = showQuickSubmenu("Face effects", listOf(
        QuickChoice("Off", selectedExtension == ExtensionMode.NONE, true, R.drawable.ic_samsung_quick_face_off) { setCameraExtension(ExtensionMode.FACE_RETOUCH, false); closeQuickSubmenu() },
        QuickChoice("Retouch", selectedExtension == ExtensionMode.FACE_RETOUCH, true, R.drawable.ic_samsung_quick_face_on) { setCameraExtension(ExtensionMode.FACE_RETOUCH, true); closeQuickSubmenu() }
    ))

    private fun setCameraExtension(mode: Int, enabled: Boolean) {
        selectedExtension = if (enabled) mode else ExtensionMode.NONE
        hasHdr = selectedExtension == ExtensionMode.HDR
        if (enabled && motionPhotoEnabled) {
            motionPhotoEnabled = false
            prefs.putBoolean(KEY_MOTION, false)
        }
        prefs.putInt(KEY_EXTENSION, selectedExtension)
        prefs.putBoolean(KEY_HDR, hasHdr)
        updateQuickIconState()
        startCamera()
    }

    private fun setGridEnabled(enabled: Boolean) {
        hasGrid = enabled
        prefs.putBoolean(KEY_GRID, enabled)
        binding.btnGrid.setImageResource(if (enabled) R.drawable.ic_grid_on else R.drawable.ic_grid_off)
        binding.groupGridLines.visibility = if (enabled) View.VISIBLE else View.GONE
    }

    private fun openQuickRatio() = showQuickRatio()

    private fun closeQuickSubmenu() {
        val main = binding.quickControlsPanel.quickMainList
        val submenu = binding.quickControlsPanel.quickSubPanel
        submenu.animate().cancel()
        main.animate().cancel()
        submenu.animate()
            .alpha(0f)
            .translationX(quickDp(8).toFloat())
            .setDuration(100L)
            .withEndAction {
                submenu.visibility = View.GONE
                submenu.alpha = 0f
                submenu.translationX = 0f
                main.apply {
                    visibility = View.VISIBLE
                    alpha = 0f
                    translationX = -quickDp(8).toFloat()
                    animate()
                        .alpha(1f)
                        .translationX(0f)
                        .setDuration(170L)
                        .start()
                }
            }
            .start()
    }

    private fun toggleQuickControls() {
        if (quickControlsExpanded) {
            closeQuickControls()
        } else {
            openQuickControls()
        }
    }

    private fun openQuickControls() {
        val panel = binding.quickControlsPanel
        val host = panel.quickContentHost
        host.animate().cancel()
        panel.quickSubPanel.animate().cancel()
        panel.quickMainList.animate().cancel()

        quickControlsExpanded = true
        panel.root.isActivated = true
        panel.quickControlsToggle.isSelected = true
        panel.quickSubPanel.visibility = View.GONE
        panel.quickMainList.visibility = View.VISIBLE
        panel.quickMainList.alpha = 1f
        panel.quickMainList.translationX = quickDp(8).toFloat()
        host.visibility = View.VISIBLE
        host.alpha = 0f
        host.animate()
            .alpha(1f)
            .setStartDelay(55L)
            .setDuration(210L)
            .start()
        panel.quickMainList.animate()
            .translationX(0f)
            .setStartDelay(55L)
            .setDuration(230L)
            .start()
        animateQuickPillSize(expanded = true)
    }

    private fun closeQuickControls() {
        if (!quickControlsExpanded) return
        quickControlsExpanded = false
        quickPillSizeAnimator?.cancel()
        val panel = binding.quickControlsPanel
        val host = panel.quickContentHost
        host.animate().cancel()
        panel.quickMainList.animate().cancel()
        panel.quickSubPanel.animate().cancel()
        host.animate()
            .alpha(0f)
            .setDuration(105L)
            .withEndAction {
                if (!quickControlsExpanded) {
                    panel.quickSubPanel.visibility = View.GONE
                    panel.quickMainList.visibility = View.VISIBLE
                    panel.quickMainList.alpha = 1f
                    panel.quickMainList.translationX = 0f
                    host.visibility = View.GONE
                    host.alpha = 0f
                    panel.root.isActivated = false
                    panel.quickControlsToggle.isSelected = false
                    animateQuickPillSize(expanded = false)
                }
            }
            .start()
    }

    /**
     * Show timer selection menu by circular reveal animation.
     *  circularReveal() function is an Extension function which is adding the circular reveal
     * */
    private fun selectTimer() = binding.llTimerOptions.circularReveal(binding.btnTimer)

    /**
     * This function is called from XML view via Data Binding to select a timer
     *  possible values are OFF, S3 or S10
     *  circularClose() function is an Extension function which is adding circular close
     * */
    private fun closeTimerAndSelect(timer: CameraTimer) =
        binding.llTimerOptions.circularClose(binding.btnTimer) {
            selectedTimer = timer
            prefs.putInt(KEY_TIMER, timer.ordinal)
            updateQuickIconState()
            binding.btnTimer.setImageResource(
                when (timer) {
                    CameraTimer.S2 -> R.drawable.ic_timer_3
                    CameraTimer.S3 -> R.drawable.ic_timer_3
                    CameraTimer.S5 -> R.drawable.ic_timer_10
                    CameraTimer.S10 -> R.drawable.ic_timer_10
                    CameraTimer.OFF -> R.drawable.ic_timer_off
                }
            )
        }

    /**
     * Show flashlight selection menu by circular reveal animation.
     *  circularReveal() function is an Extension function which is adding the circular reveal
     * */
    private fun selectFlash() = binding.llFlashOptions.circularReveal(binding.btnFlash)

    /**
     * This function is called from XML view via Data Binding to select a FlashMode
     *  possible values are ON, OFF or AUTO
     *  circularClose() function is an Extension function which is adding circular close
     * */
    private fun closeFlashAndSelect(@FlashMode flash: Int) =
        binding.llFlashOptions.circularClose(binding.btnFlash) {
            flashMode = flash
            binding.btnFlash.setImageResource(
                when (flash) {
                    FLASH_MODE_ON -> R.drawable.ic_flash_on
                    FLASH_MODE_OFF -> R.drawable.ic_flash_off
                    else -> R.drawable.ic_flash_auto
                }
            )
            imageCapture?.flashMode = flashMode
            prefs.putInt(KEY_FLASH, flashMode)
        }

    /**
     * Turns on or off the grid on the screen
     * */
    private fun toggleGrid() = setGridEnabled(!hasGrid)

    /**
     * Turns on or off the HDR if available
     * */
    private fun toggleHdr() = setCameraExtension(ExtensionMode.HDR, !hasHdr)

    override fun onPermissionGranted() {
        // Each time apps is coming to foreground the need permission check is being processed
        binding.viewFinder.let { vf ->
            vf.post {
                // Setting current display ID
                displayId = vf.display.displayId
                startCamera()
                lifecycleScope.launch(Dispatchers.IO) {
                    // Do on IO Dispatcher
                    setLastPictureThumbnail()
                }
            }
        }
    }

    private fun setLastPictureThumbnail() = binding.btnGallery.post {
        getMedia().firstOrNull() // check if there are any photos or videos in the app directory
            ?.let { setGalleryThumbnail(it.uri) } // preview the last one
            ?: binding.btnGallery.setImageResource(R.drawable.ic_no_picture) // or the default placeholder
    }

    /**
     * Unbinds all the lifecycles from CameraX, then creates new with new parameters
     * */
    private fun photoResolutionSelector(): ResolutionSelector {
        val aspect = if (selectedRatio == "16:9") AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
            else AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        val strategy = when (selectedResolution) {
            1 -> ResolutionStrategy(Size(4000, 3000), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
            else -> ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY
        }
        return ResolutionSelector.Builder().setAspectRatioStrategy(aspect).setResolutionStrategy(strategy).build()
    }

    private fun selectedViewPort(viewFinder: PreviewView, rotation: Int): ViewPort {
        val ratio = when (selectedRatio) {
            "16:9" -> Rational(16, 9)
            "1:1" -> Rational(1, 1)
            "Full" -> Rational(viewFinder.width.coerceAtLeast(1), viewFinder.height.coerceAtLeast(1))
            else -> Rational(4, 3)
        }
        return ViewPort.Builder(ratio, rotation).setScaleType(ViewPort.FILL_CENTER).build()
    }

    private fun createMotionCapture(): VideoCapture<Recorder> {
        val recorder = Recorder.Builder()
            .setExecutor(ContextCompat.getMainExecutor(requireContext()))
            .setQualitySelector(QualitySelector.fromOrderedList(
                listOf(Quality.HD, Quality.SD), FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
            )).build()
        return VideoCapture.withOutput(recorder)
    }

    private fun startCamera() {
        val viewFinder = binding.viewFinder
        val future = ProcessCameraProvider.getInstance(requireContext())
        future.addListener({
            val provider = try {
                future.get().also { cameraProvider = it }
            } catch (error: Exception) {
                Log.e(TAG, "Unable to get camera provider", error)
                Toast.makeText(requireContext(), "Camera could not be started", Toast.LENGTH_SHORT).show()
                return@addListener
            }
            val metrics = DisplayMetrics().also { viewFinder.display.getRealMetrics(it) }
            val defaultAspect = aspectRatio(metrics.widthPixels, metrics.heightPixels)
            val rotation = viewFinder.display.rotation
            preview = Preview.Builder().setTargetAspectRatio(defaultAspect).setTargetRotation(rotation).build()
            imageCapture = Builder().setCaptureMode(CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setFlashMode(flashMode).setResolutionSelector(photoResolutionSelector())
                .setTargetRotation(rotation).build()
            imageAnalyzer = if (selectedExtension == ExtensionMode.NONE) {
                ImageAnalysis.Builder().setTargetAspectRatio(defaultAspect).setTargetRotation(rotation)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build().also { setLuminosityAnalyzer(it) }
            } else null
            motionCapture = if (motionPhotoEnabled && selectedExtension == ExtensionMode.NONE) createMotionCapture() else null

            val extensionFuture = try { ExtensionsManager.getInstanceAsync(requireContext(), provider) }
            catch (error: Exception) { Log.w(TAG, "Extensions unavailable", error); null }
            if (extensionFuture == null) {
                if (selectedExtension != ExtensionMode.NONE) {
                    selectedExtension = ExtensionMode.NONE
                    hasHdr = false
                    prefs.putInt(KEY_EXTENSION, ExtensionMode.NONE)
                    prefs.putBoolean(KEY_HDR, false)
                }
                provider.unbindAll()
                bindQuickCamera(provider, viewFinder, lensFacing)
            } else {
                extensionFuture.addListener({
                    var selector = lensFacing
                    if (selectedExtension != ExtensionMode.NONE) {
                        try {
                            val manager = extensionFuture.get()
                            if (manager.isExtensionAvailable(lensFacing, selectedExtension)) {
                                selector = manager.getExtensionEnabledCameraSelector(lensFacing, selectedExtension)
                            } else {
                                selectedExtension = ExtensionMode.NONE
                                hasHdr = false
                                prefs.putInt(KEY_EXTENSION, ExtensionMode.NONE)
                                prefs.putBoolean(KEY_HDR, false)
                                Toast.makeText(requireContext(), "Mode ini tidak didukung perangkat", Toast.LENGTH_SHORT).show()
                            }
                        } catch (error: Exception) {
                            selectedExtension = ExtensionMode.NONE
                            hasHdr = false
                            prefs.putInt(KEY_EXTENSION, ExtensionMode.NONE)
                            prefs.putBoolean(KEY_HDR, false)
                            Log.w(TAG, "Extension activation failed", error)
                        }
                    }
                    provider.unbindAll()
                    bindQuickCamera(provider, viewFinder, selector)
                }, ContextCompat.getMainExecutor(requireContext()))
            }
        }, ContextCompat.getMainExecutor(requireContext()))
    }

    private fun bindQuickCamera(provider: ProcessCameraProvider, viewFinder: PreviewView, selector: CameraSelector) {
        val p = preview ?: return
        val stillCapture = imageCapture ?: return
        val builder = UseCaseGroup.Builder().addUseCase(p).addUseCase(stillCapture)
        if (selectedExtension == ExtensionMode.NONE) {
            imageAnalyzer?.let { builder.addUseCase(it) }
            if (motionPhotoEnabled) motionCapture?.let { builder.addUseCase(it) }
        }
        builder.setViewPort(selectedViewPort(viewFinder, viewFinder.display.rotation))
        try {
            camera = provider.bindToLifecycle(viewLifecycleOwner, selector, builder.build())
        } catch (error: Exception) {
            if (motionPhotoEnabled) {
                motionCapture = null
                motionPhotoEnabled = false
                prefs.putBoolean(KEY_MOTION, false)
                Toast.makeText(requireContext(), "Motion Photo tidak didukung kamera ini", Toast.LENGTH_LONG).show()
                provider.unbindAll()
                bindQuickCamera(provider, viewFinder, selector)
                return
            }
            if (selectedExtension != ExtensionMode.NONE) {
                selectedExtension = ExtensionMode.NONE
                hasHdr = false
                prefs.putInt(KEY_EXTENSION, ExtensionMode.NONE)
                prefs.putBoolean(KEY_HDR, false)
                provider.unbindAll()
                startCamera()
                return
            }
            Log.e(TAG, "Failed to bind use cases", error)
            Toast.makeText(requireContext(), "Camera could not be bound", Toast.LENGTH_SHORT).show()
            return
        }
        p.setSurfaceProvider(viewFinder.surfaceProvider)
        camera?.let { active ->
            val exposure = active.cameraInfo.exposureState
            val range = exposure.exposureCompensationRange
            selectedExposure = selectedExposure.coerceIn(range.lower, range.upper)
            active.cameraControl.setExposureCompensationIndex(selectedExposure)
            binding.sliderExposure.run {
                valueFrom = range.lower.toFloat()
                valueTo = range.upper.toFloat()
                stepSize = 1f
                selectedExposure = selectedExposure.coerceIn(range.lower, range.upper)
                value = selectedExposure.toFloat()
            }
            applyQuickFilter()
        }
    }

    private fun setLuminosityAnalyzer(imageAnalysis: ImageAnalysis) {
        // Use a worker thread for image analysis to prevent glitches
        val analyzerThread = HandlerThread("LuminosityAnalysis").apply { start() }
        imageAnalysis.setAnalyzer(
            ThreadExecutor(Handler(analyzerThread.looper)),
            LuminosityAnalyzer()
        )
    }

    /**
     *  Detecting the most suitable aspect ratio for current dimensions
     *
     *  @param width - preview width
     *  @param height - preview height
     *  @return suitable aspect ratio
     */
    private fun aspectRatio(width: Int, height: Int): Int {
        val previewRatio = max(width, height).toDouble() / min(width, height)
        if (abs(previewRatio - RATIO_4_3_VALUE) <= abs(previewRatio - RATIO_16_9_VALUE)) {
            return AspectRatio.RATIO_4_3
        }
        return AspectRatio.RATIO_16_9
    }

    @Suppress("NON_EXHAUSTIVE_WHEN")
    private fun takePicture() = lifecycleScope.launch(Dispatchers.Main) {
        // Show a timer based on user selection
        when (selectedTimer) {
            CameraTimer.S2 -> for (i in 2 downTo 1) {
                binding.tvCountDown.text = i.toString()
                delay(1000)
            }
            CameraTimer.S3 -> for (i in 3 downTo 1) {
                binding.tvCountDown.text = i.toString()
                delay(1000)
            }
            CameraTimer.S10 -> for (i in 10 downTo 1) {
                binding.tvCountDown.text = i.toString()
                delay(1000)
            }
            CameraTimer.S5 -> for (i in 5 downTo 1) {
                binding.tvCountDown.text = i.toString()
                delay(1000)
            }
            CameraTimer.OFF -> {}
        }
        binding.tvCountDown.text = ""
        captureImage()
    }

    private fun captureImage() {
        if (!motionPhotoEnabled) { captureStillImage(); return }
        val useCase = motionCapture
        if (useCase == null || selectedExtension != ExtensionMode.NONE) { captureStillImage(); return }
        val name = "MarkShare-Motion-${System.currentTimeMillis()}.mp4"
        val options: androidx.camera.video.OutputOptions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, outputDirectory)
            }
            MediaStoreOutputOptions.Builder(requireContext().contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
                .setContentValues(values).build()
        } else {
            File(outputDirectory).mkdirs()
            FileOutputOptions.Builder(File(outputDirectory, name)).build()
        }
        try {
            motionRecording?.stop()
            var recordingRef: Recording? = null
            val executor = requireContext().mainExecutor()
            val listener = androidx.core.util.Consumer<VideoRecordEvent> { event ->
                if (event is VideoRecordEvent.Finalize) {
                    if (event.hasError()) Log.w(TAG, "Motion clip error: ${event.error}")
                    if (motionRecording === recordingRef) motionRecording = null
                }
            }
            val clip = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, name)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, outputDirectory)
                }
                val mediaOptions = MediaStoreOutputOptions.Builder(
                    requireContext().contentResolver,
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                ).setContentValues(values).build()
                useCase.output.prepareRecording(requireContext(), mediaOptions).start(executor, listener)
            } else {
                File(outputDirectory).mkdirs()
                val fileOptions = FileOutputOptions.Builder(File(outputDirectory, name)).build()
                useCase.output.prepareRecording(requireContext(), fileOptions).start(executor, listener)
            }
            recordingRef = clip
            motionRecording = clip
            motionJob?.cancel()
            motionJob = lifecycleScope.launch {
                delay(450L)
                captureStillImage()
                delay(1150L)
                if (motionRecording === clip) clip.stop()
            }
        } catch (error: Exception) {
            Log.w(TAG, "Motion Photo unavailable; saving still image", error)
            motionPhotoEnabled = false
            prefs.putBoolean(KEY_MOTION, false)
            updateQuickIconState()
            captureStillImage()
        }
    }

    private fun captureStillImage() {
        val localImageCapture = imageCapture ?: throw IllegalStateException("Camera initialization failed.")

        // Setup image capture metadata
        val metadata = Metadata().apply {
            // Mirror image when using the front camera
            isReversedHorizontal = lensFacing == CameraSelector.DEFAULT_FRONT_CAMERA
        }
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        // Options fot the output image file
        val outputOptions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val contentValues = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "MarkShare-${System.currentTimeMillis()}.jpg")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, outputDirectory)
            }

            val contentResolver = requireContext().contentResolver

            // Create the output uri
            val contentUri = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

            OutputFileOptions.Builder(contentResolver, contentUri, contentValues)
        } else {
            File(outputDirectory).mkdirs()
            val file = File(outputDirectory, "MarkShare-${System.currentTimeMillis()}.jpg")

            OutputFileOptions.Builder(file)
        }.setMetadata(metadata).build()

        localImageCapture.takePicture(
            outputOptions, // the options needed for the final image
            requireContext().mainExecutor(), // the executor, on which the task will run
            object : OnImageSavedCallback { // the callback, about the result of capture process
                override fun onImageSaved(outputFileResults: OutputFileResults) {
                    // This function is called if capture is successfully completed
                    outputFileResults.savedUri
                        ?.let { uri ->
                            setGalleryThumbnail(uri)
                            Log.d(TAG, "Photo saved in $uri")
                        }
                        ?: setLastPictureThumbnail()
                }

                override fun onError(exception: ImageCaptureException) {
                    // This function is called if there is an errors during capture process
                    val msg = "Photo capture failed: ${exception.message}"
                    Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
                    Log.e(TAG, msg)
                    exception.printStackTrace()
                }
            }
        )
    }

    private fun setGalleryThumbnail(savedUri: Uri?) = binding.btnGallery.load(savedUri) {
        placeholder(R.drawable.ic_no_picture)
        transformations(CircleCropTransformation())
        listener(object : ImageRequest.Listener {
            override fun onError(request: ImageRequest, result: ErrorResult) {
                super.onError(request, result)
                binding.btnGallery.load(savedUri) {
                    placeholder(R.drawable.ic_no_picture)
                    transformations(CircleCropTransformation())
//                    fetcher(VideoFrameUriFetcher(requireContext()))
                }
            }
        })
    }

    override fun onDestroyView() {
        quickPillSizeAnimator?.cancel()
        quickPillSizeAnimator = null
        motionJob?.cancel()
        motionRecording?.stop()
        motionRecording = null
        super.onDestroyView()
        displayManager.unregisterDisplayListener(displayListener)
    }

    override fun onBackPressed() = when {
        binding.quickControlsPanel.quickSubPanel.visibility == View.VISIBLE -> closeQuickSubmenu()
        quickControlsExpanded -> closeQuickControls()
        binding.llTimerOptions.visibility == View.VISIBLE -> binding.llTimerOptions.circularClose(binding.btnTimer)
        binding.llFlashOptions.visibility == View.VISIBLE -> binding.llFlashOptions.circularClose(binding.btnFlash)
        else -> requireActivity().finish()
    }

    companion object {
        private const val TAG = "MarkShare"

        const val KEY_FLASH = "sPrefFlashCamera"
        const val KEY_GRID = "sPrefGridCamera"
        const val KEY_HDR = "sPrefHDR"
        const val KEY_TIMER = "quickTimerPhoto"
        const val KEY_RATIO = "quickRatioPhoto"
        const val KEY_RESOLUTION = "quickResolutionPhoto"
        const val KEY_MOTION = "quickMotionPhoto"
        const val KEY_EXPOSURE = "quickExposurePhoto"
        const val KEY_FILTER = "quickFilterPhoto"
        const val KEY_EXTENSION = "quickExtensionPhoto"

        private const val RATIO_4_3_VALUE = 4.0 / 3.0 // aspect ratio 4x3
        private const val RATIO_16_9_VALUE = 16.0 / 9.0 // aspect ratio 16x9
    }
}
