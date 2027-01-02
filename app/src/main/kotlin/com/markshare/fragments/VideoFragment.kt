package com.markshare.fragments

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.res.Configuration
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.DisplayMetrics
import android.util.Log
import android.util.Rational
import android.view.GestureDetector
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.Toast
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.camera.video.*
import androidx.core.animation.doOnCancel
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.navigation.Navigation
import coil.load
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.transform.CircleCropTransformation
import com.markshare.R
import com.markshare.databinding.FragmentVideoBinding
import com.markshare.utils.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.properties.Delegates


@ExperimentalCamera2Interop
@SuppressLint("RestrictedApi")
class VideoFragment : BaseFragment<FragmentVideoBinding>(R.layout.fragment_video) {
    // An instance for display manager to get display change callbacks
    private val displayManager by lazy { requireContext().getSystemService(Context.DISPLAY_SERVICE) as DisplayManager }

    // An instance of a helper function to work with Shared Preferences
    private val prefs by lazy { SharedPrefsManager.newInstance(requireContext()) }

    private var camera: Camera? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var preview: Preview? = null
    private var videoCapture: VideoCapture<Recorder>? = null

    private var displayId = -1
    private var quickControlsExpanded = false
    private var quickPillSizeAnimator: ValueAnimator? = null

    // Selector showing which camera is selected (front or back)
    private var lensFacing = CameraSelector.DEFAULT_BACK_CAMERA

    // Selector showing which flash mode is selected (on, off or auto)
    private var flashMode by Delegates.observable(ImageCapture.FLASH_MODE_OFF) { _, _, new ->
        binding.btnFlash.setImageResource(
            when (new) {
                ImageCapture.FLASH_MODE_ON -> R.drawable.ic_flash_on
                ImageCapture.FLASH_MODE_AUTO -> R.drawable.ic_flash_auto
                else -> R.drawable.ic_flash_off
            }
        )
    }

    // Selector showing is grid enabled or not
    private var hasGrid = false

    // Selector showing is flash enabled or not
    private var isTorchOn = false
    private var selectedRatio = "4:3"
    private var selectedQuality = 0
    private var selectedExposure = 0
    private var selectedFilter = CaptureRequest.CONTROL_EFFECT_MODE_OFF
    private var selectedRecordTimer = 0
    private var recordDelayJob: Job? = null

    // Selector showing is recording currently active
    private var isRecording = false
    private val animateRecord by lazy {
        ObjectAnimator.ofFloat(binding.btnRecordVideo, View.ALPHA, 1f, 0.5f).apply {
            repeatMode = ObjectAnimator.REVERSE
            repeatCount = ObjectAnimator.INFINITE
            doOnCancel { binding.btnRecordVideo.alpha = 1f }
        }
    }

    // A lazy instance of the current fragment's view binding
    override val binding: FragmentVideoBinding by lazy { FragmentVideoBinding.inflate(layoutInflater) }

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
            if (displayId == this@VideoFragment.displayId) {
                preview?.targetRotation = view.display.rotation
                videoCapture?.targetRotation = view.display.rotation
            }
        } ?: Unit
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        hasGrid = prefs.getBoolean(KEY_GRID, false)
        isTorchOn = prefs.getBoolean(KEY_TORCH, false)
        selectedRatio = prefs.getString(KEY_RATIO, "4:3")
        selectedQuality = prefs.getInt(KEY_QUALITY, 0).coerceIn(0, 3)
        selectedExposure = prefs.getInt(KEY_EXPOSURE, 0)
        selectedFilter = prefs.getInt(KEY_FILTER, CaptureRequest.CONTROL_EFFECT_MODE_OFF)
        selectedRecordTimer = prefs.getInt(KEY_TIMER, 0).let { if (it == 0 || it == 2 || it == 5 || it == 10) it else 0 }
        prefs.putInt(KEY_TIMER, selectedRecordTimer)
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
            binding.btnRecordVideo.setOnClickListener { recordVideo() }
            btnGallery.setOnClickListener { openPreview() }
            btnSwitchCamera.setOnClickListener { toggleCamera() }
            quickControlsPanel.quickControlsToggle.setOnClickListener { toggleQuickControls() }
            quickControlsPanel.quickSettings.setOnClickListener { showQuickSettings() }
            quickControlsPanel.quickFlash.setOnClickListener { showQuickFlash() }
            quickControlsPanel.quickTimer.setOnClickListener { showQuickTimer() }
            quickControlsPanel.quickRatio.setOnClickListener { showQuickRatio() }
            quickControlsPanel.quickResolution.setOnClickListener { showQuickResolution() }
            quickControlsPanel.quickMotionPhoto.setOnClickListener { showMotionPhotoInfo() }
            quickControlsPanel.quickExposure.setOnClickListener { showQuickExposure() }
            quickControlsPanel.quickFilters.setOnClickListener { showQuickFilters() }
            quickControlsPanel.quickFaceEffects.setOnClickListener { showFaceEffectsInfo() }
            btnGrid.setOnClickListener { toggleGrid() }
            btnFlash.setOnClickListener { toggleFlash() }

            // This swipe gesture adds a fun gesture to switch between video and photo
            val swipeGestures = SwipeGestureDetector().apply {
                setSwipeCallback(left = {
                    Navigation.findNavController(view).navigate(R.id.action_video_to_camera)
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
        entries.forEach { (item, label, resource) ->
            val icon = ContextCompat.getDrawable(requireContext(), resource) ?: return@forEach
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
        binding.btnRecordVideo.onWindowInsets { view, windowInsets ->
            if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) {
                view.bottomMargin = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            } else {
                view.endMargin = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).right
            }
        }
        binding.btnFlash.onWindowInsets { view, windowInsets ->
            view.topMargin = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).top
        }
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
        setQuickIcon(p.quickFlash,
            if (isTorchOn) R.drawable.ic_samsung_quick_flash_on else R.drawable.ic_samsung_quick_flash_off)
        p.quickFlash.contentDescription = if (isTorchOn) "Torch on" else "Torch off"

        val timerIcon = when (selectedRecordTimer) {
            2 -> R.drawable.ic_samsung_quick_timer_2
            5 -> R.drawable.ic_samsung_quick_timer_5
            10 -> R.drawable.ic_samsung_quick_timer_10
            else -> R.drawable.ic_samsung_quick_timer_off
        }
        setQuickIcon(p.quickTimer, timerIcon)
        p.quickTimer.contentDescription = "Record delay $selectedRecordTimer seconds"

        val ratioIcon = when (selectedRatio) {
            "16:9" -> R.drawable.ic_samsung_quick_ratio_16v9
            "1:1" -> R.drawable.ic_samsung_quick_ratio_1v1
            "Full" -> R.drawable.ic_samsung_quick_ratio_full
            else -> R.drawable.ic_samsung_quick_ratio_4v3
        }
        setQuickIcon(p.quickRatio, ratioIcon)
        p.quickRatio.contentDescription = "Ratio $selectedRatio"

        setQuickIcon(p.quickResolution,
            if (selectedQuality == 0 || selectedQuality == 1) R.drawable.ic_samsung_quick_resolution_16
            else R.drawable.ic_samsung_quick_resolution_12)
        p.quickResolution.contentDescription = "Video quality preset $selectedQuality"
        setQuickIcon(p.quickMotionPhoto, R.drawable.ic_samsung_quick_motion_photo_off)
        setQuickIcon(p.quickExposure,
            if (selectedExposure == 0) R.drawable.ic_samsung_quick_exposure_off
            else R.drawable.ic_samsung_quick_exposure_on)
        p.quickExposure.contentDescription = "Exposure index $selectedExposure"
        setQuickIcon(p.quickFilters,
            if (selectedFilter == CaptureRequest.CONTROL_EFFECT_MODE_OFF) R.drawable.ic_samsung_quick_filter_off
            else R.drawable.ic_samsung_quick_filter_on)
        p.quickFilters.contentDescription = if (selectedFilter == CaptureRequest.CONTROL_EFFECT_MODE_OFF) "Filters off" else "Filter active"
        setQuickIcon(p.quickFaceEffects, R.drawable.ic_samsung_quick_face_off)
        p.quickMotionPhoto.contentDescription = "Motion Photo only in Photo mode"
        p.quickFaceEffects.contentDescription = "Face effects only in Photo mode"
    }

    private fun showQuickSubmenu(title: String, choices: List<QuickChoice>) {
        if (!quickControlsExpanded) return
        val p = binding.quickControlsPanel
        QuickControlMenu.render(requireContext(), p.quickSubOptions,
            choices.map { QuickControlChoice(it.label, it.selected, it.enabled, it.iconRes, it.badge) { it.action() } }
        ) {
            Toast.makeText(requireContext(), "Option unavailable in Video mode", Toast.LENGTH_SHORT).show()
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
        }
    ))

    private fun showQuickFlash() = showQuickSubmenu("Flash", listOf(
        QuickChoice("Off", !isTorchOn, true, R.drawable.ic_samsung_quick_flash_off) { setTorch(false) },
        QuickChoice("On", isTorchOn, true, R.drawable.ic_samsung_quick_flash_on) { setTorch(true) }
    ))

    private fun setTorch(enabled: Boolean) {
        isTorchOn = enabled
        prefs.putBoolean(KEY_TORCH, enabled)
        camera?.cameraControl?.enableTorch(enabled)
        updateQuickIconState()
        closeQuickSubmenu()
    }

    private fun showQuickTimer() = showQuickSubmenu("Timer", listOf(0, 2, 5, 10).map { seconds ->
        val icon = when (seconds) {
            2 -> R.drawable.ic_samsung_quick_timer_2
            5 -> R.drawable.ic_samsung_quick_timer_5
            10 -> R.drawable.ic_samsung_quick_timer_10
            else -> R.drawable.ic_samsung_quick_timer_off
        }
        QuickChoice(if (seconds == 0) "Off" else "$seconds s", selectedRecordTimer == seconds, true, icon) {
            selectedRecordTimer = seconds
            prefs.putInt(KEY_TIMER, seconds)
            updateQuickIconState()
            closeQuickSubmenu()
        }
    })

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

    private fun showQuickResolution() = showQuickSubmenu("Resolution", listOf("UHD", "FHD", "HD", "SD").mapIndexed { index, label ->
        val icon = if (index <= 1) R.drawable.ic_samsung_quick_resolution_16 else R.drawable.ic_samsung_quick_resolution_12
        QuickChoice(label, selectedQuality == index, true, icon, label) {
            selectedQuality = index
            prefs.putInt(KEY_QUALITY, index)
            updateQuickIconState()
            closeQuickSubmenu()
            startCamera()
        }
    })

    private fun showQuickExposure() {
        val state = camera?.cameraInfo?.exposureState
        if (state == null) {
            showQuickSubmenu("Exposure", listOf(QuickChoice("Unavailable", enabled = false, iconRes = R.drawable.ic_samsung_quick_exposure_off) {}))
            return
        }
        val range = state.exposureCompensationRange
        val step = state.exposureCompensationStep.toFloat().takeIf { it > 0f } ?: 1f
        val values = (-2..2).map { (it / step).roundToInt().coerceIn(range.lower, range.upper) }.distinct()
        showQuickSubmenu("EV", values.map { index ->
            val ev = index * step
            val amount = "%.1f".format(ev)
            QuickChoice(if (ev > 0) "+$amount EV" else "$amount EV", selectedExposure == index, true, if (selectedExposure == index) R.drawable.ic_samsung_quick_exposure_on else R.drawable.ic_samsung_quick_exposure_off, amount) {
                selectedExposure = index
                prefs.putInt(KEY_EXPOSURE, index)
                camera?.cameraControl?.setExposureCompensationIndex(index)
                updateQuickIconState()
                closeQuickSubmenu()
            }
        })
    }

    private fun availableFilterModes(): Set<Int> = try {
        camera?.let { Camera2CameraInfo.from(it.cameraInfo)
            .getCameraCharacteristic(CameraCharacteristics.CONTROL_AVAILABLE_EFFECTS)?.toSet() } ?: emptySet()
    } catch (_: Exception) { emptySet() }

    private fun applyQuickFilter() {
        val current = camera ?: return
        if (selectedFilter != CaptureRequest.CONTROL_EFFECT_MODE_OFF && selectedFilter !in availableFilterModes()) return
        try {
            Camera2CameraControl.from(current.cameraControl).setCaptureRequestOptions(
                androidx.camera.camera2.interop.CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(CaptureRequest.CONTROL_EFFECT_MODE, selectedFilter).build()
            )
        } catch (error: Exception) { Log.w(TAG, "Unable to apply video filter", error) }
    }

    private fun showQuickFilters() {
        val supported = availableFilterModes()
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

    private fun showMotionPhotoInfo() = showQuickSubmenu("Motion photo",
        listOf(QuickChoice("Available in Photo mode", enabled = false, iconRes = R.drawable.ic_samsung_quick_motion_photo_off) {}))

    private fun showFaceEffectsInfo() = showQuickSubmenu("Face effects",
        listOf(QuickChoice("Available in Photo mode", enabled = false, iconRes = R.drawable.ic_samsung_quick_face_off) {}))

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
     * Change the facing of camera
     *  toggleButton() function is an Extension function made to animate button rotation
     * */
    private fun toggleCamera() = binding.btnSwitchCamera.toggleButton(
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
     * Unbinds all the lifecycles from CameraX, then creates new with new parameters
     * */
    private fun selectedVideoViewPort(viewFinder: PreviewView, rotation: Int): ViewPort {
        val ratio = when (selectedRatio) {
            "16:9" -> Rational(16, 9)
            "1:1" -> Rational(1, 1)
            "Full" -> Rational(viewFinder.width.coerceAtLeast(1), viewFinder.height.coerceAtLeast(1))
            else -> Rational(4, 3)
        }
        return ViewPort.Builder(ratio, rotation).setScaleType(ViewPort.FILL_CENTER).build()
    }

    private fun startCamera() {
        val viewFinder = binding.viewFinder
        val future = ProcessCameraProvider.getInstance(requireContext())
        future.addListener({
            val provider = future.get().also { cameraProvider = it }
            val metrics = DisplayMetrics().also { viewFinder.display.getRealMetrics(it) }
            val defaultAspect = aspectRatio(metrics.widthPixels, metrics.heightPixels)
            val rotation = viewFinder.display.rotation
            preview = Preview.Builder().setTargetAspectRatio(defaultAspect).setTargetRotation(rotation).build()

            val qualities = when (selectedQuality) {
                1 -> listOf(Quality.FHD, Quality.HD, Quality.SD)
                2 -> listOf(Quality.HD, Quality.SD)
                3 -> listOf(Quality.SD)
                else -> listOf(Quality.UHD, Quality.FHD, Quality.HD, Quality.SD)
            }
            val selector = QualitySelector.fromOrderedList(
                qualities,
                FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
            )
            val recorder = Recorder.Builder()
                .setExecutor(ContextCompat.getMainExecutor(requireContext()))
                .setQualitySelector(selector)
                .build()
            videoCapture = VideoCapture.withOutput(recorder)

            val group = UseCaseGroup.Builder()
                .addUseCase(preview!!)
                .addUseCase(videoCapture!!)
                .setViewPort(selectedVideoViewPort(viewFinder, rotation))
                .build()
            provider.unbindAll()
            try {
                camera = provider.bindToLifecycle(viewLifecycleOwner, lensFacing, group)
                preview?.setSurfaceProvider(viewFinder.surfaceProvider)
                camera?.let { active ->
                    val exposure = active.cameraInfo.exposureState
                    val range = exposure.exposureCompensationRange
                    selectedExposure = selectedExposure.coerceIn(range.lower, range.upper)
                    active.cameraControl.setExposureCompensationIndex(selectedExposure)
                    applyQuickFilter()
                    active.cameraControl.enableTorch(isTorchOn)
                }
            } catch (error: Exception) {
                Log.e(TAG, "Failed to bind video use cases", error)
                Toast.makeText(requireContext(), "Video camera could not be bound", Toast.LENGTH_SHORT).show()
            }
        }, ContextCompat.getMainExecutor(requireContext()))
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

    /**
     * Navigate to PreviewFragment
     * */
    private fun openPreview() {
        view?.let { Navigation.findNavController(it).navigate(R.id.action_video_to_preview) }
    }

    var recording: Recording? = null

    @SuppressLint("MissingPermission")
    private fun recordVideo() {
        if (recording != null) {
            recordDelayJob?.cancel()
            animateRecord.cancel()
            recording?.stop()
            return
        }
        if (recordDelayJob?.isActive == true) {
            recordDelayJob?.cancel()
            recordDelayJob = null
            Toast.makeText(requireContext(), "Recording cancelled", Toast.LENGTH_SHORT).show()
            return
        }
        if (selectedRecordTimer == 0) {
            startRecordingNow()
        } else {
            Toast.makeText(requireContext(), "Recording starts in $selectedRecordTimer seconds", Toast.LENGTH_SHORT).show()
            recordDelayJob = lifecycleScope.launch {
                delay(selectedRecordTimer * 1000L)
                startRecordingNow()
                recordDelayJob = null
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startRecordingNow() {
        val name = "MarkShare-" + System.currentTimeMillis() + ".mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, outputDirectory)
        }
        val output = MediaStoreOutputOptions.Builder(
            requireContext().contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(values).build()

        recording = videoCapture?.output
            ?.prepareRecording(requireContext(), output)
            ?.withAudioEnabled()
            ?.start(ContextCompat.getMainExecutor(requireContext())) { event ->
                when (event) {
                    is VideoRecordEvent.Start -> {
                        isRecording = true
                        animateRecord.start()
                    }
                    is VideoRecordEvent.Finalize -> {
                        animateRecord.cancel()
                        isRecording = false
                        recording = null
                        if (!event.hasError()) {
                            Toast.makeText(requireContext(), "Video saved", Toast.LENGTH_SHORT).show()
                        } else {
                            Log.e(TAG, "Video recording failed: " + event.error)
                            Toast.makeText(requireContext(), "Video recording failed", Toast.LENGTH_SHORT).show()
                        }
                    }
                    else -> Unit
                }
            }
    }

    private fun toggleGrid() = setGridEnabled(!hasGrid)

    /**
     * Turns on or off the flashlight
     * */
    private fun toggleFlash() = setTorch(!isTorchOn)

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
                camera?.cameraControl?.enableTorch(isTorchOn)
            }
        }
    }

    private fun setLastPictureThumbnail() = binding.btnGallery.post {
        getMedia().firstOrNull() // check if there are any photos or videos in the app directory
            ?.let { setGalleryThumbnail(it.uri) } // preview the last one
            ?: binding.btnGallery.setImageResource(R.drawable.ic_no_picture) // or the default placeholder
    }

    private fun setGalleryThumbnail(savedUri: Uri?) = binding.btnGallery.let { btnGallery ->
        // Do the work on view's thread, this is needed, because the function is called in a Coroutine Scope's IO Dispatcher
        btnGallery.post {
            btnGallery.load(savedUri) {
                placeholder(R.drawable.ic_no_picture)
                transformations(CircleCropTransformation())
                listener(object : ImageRequest.Listener {
                    override fun onError(request: ImageRequest, result: ErrorResult) {
                        super.onError(request, result)
                        binding.btnGallery.load(savedUri) {
                            placeholder(R.drawable.ic_no_picture)
                            transformations(CircleCropTransformation())
//                            fetcher(VideoFrameUriFetcher(requireContext()))
                        }
                    }
                })
            }
        }
    }

    override fun onBackPressed() = when {
        binding.quickControlsPanel.quickSubPanel.visibility == View.VISIBLE -> closeQuickSubmenu()
        quickControlsExpanded -> closeQuickControls()
        else -> requireActivity().finish()
    }

    override fun onStop() {
        super.onStop()
        recordDelayJob?.cancel()
        recordDelayJob = null
        camera?.cameraControl?.enableTorch(false)
    }

    companion object {
        private const val TAG = "MarkShare"

        const val KEY_GRID = "sPrefGridVideo"
        const val KEY_TORCH = "quickTorchVideo"
        const val KEY_RATIO = "quickRatioVideo"
        const val KEY_QUALITY = "quickVideoQuality"
        const val KEY_EXPOSURE = "quickExposureVideo"
        const val KEY_FILTER = "quickFilterVideo"
        const val KEY_TIMER = "quickRecordDelay"

        private const val RATIO_4_3_VALUE = 4.0 / 3.0 // aspect ratio 4x3
        private const val RATIO_16_9_VALUE = 16.0 / 9.0 // aspect ratio 16x9
    }
}
