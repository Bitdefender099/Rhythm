/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.features.local.presentation.screens

import chromahub.rhythm.app.features.local.presentation.screens.equalizer.*

import chromahub.rhythm.app.shared.presentation.screens.settings.TunerAnimatedSwitch
import chromahub.rhythm.app.shared.presentation.components.icons.RhythmIcons
import chromahub.rhythm.app.shared.presentation.components.icons.MaterialSymbolIcon
import chromahub.rhythm.app.shared.presentation.components.icons.Icon

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.Settings
import android.media.audiofx.AudioEffect
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.material3.*
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset

import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import chromahub.rhythm.app.BuildConfig
import chromahub.rhythm.app.shared.presentation.viewmodel.rememberMusicViewModel
import chromahub.rhythm.app.shared.data.model.AppSettings
import chromahub.rhythm.app.shared.data.model.Playlist
import chromahub.rhythm.app.shared.data.model.Song
import chromahub.rhythm.app.util.GsonUtils
import chromahub.rhythm.app.util.HapticUtils
import chromahub.rhythm.app.util.HapticType
import chromahub.rhythm.app.util.EqualizerUtils
import chromahub.rhythm.app.util.windowScreenWidthDp
import chromahub.rhythm.app.util.AudioDeviceManager
import chromahub.rhythm.app.activities.MainActivity
import coil.compose.AsyncImage
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import kotlin.system.exitProcess
import chromahub.rhythm.app.shared.presentation.components.Material3SettingsGroup
import chromahub.rhythm.app.shared.presentation.components.Material3SettingsItem
import chromahub.rhythm.app.shared.presentation.components.common.CollapsibleHeaderScreen
import chromahub.rhythm.app.features.local.presentation.navigation.Screen
import chromahub.rhythm.app.shared.presentation.components.common.HeaderAction
import chromahub.rhythm.app.shared.presentation.components.common.RhythmGroupedMenuContent
import chromahub.rhythm.app.shared.presentation.components.common.RhythmMenuItem
import chromahub.rhythm.app.shared.presentation.components.common.ArcProgressSlider
import chromahub.rhythm.app.shared.presentation.components.bottomsheets.StandardBottomSheetHeader
import chromahub.rhythm.app.shared.presentation.components.common.StyledProgressBar
import chromahub.rhythm.app.shared.presentation.components.common.ProgressStyle
import chromahub.rhythm.app.shared.presentation.components.common.ThumbStyle
import chromahub.rhythm.app.shared.presentation.components.common.CookieHorizontalSlider
import chromahub.rhythm.app.shared.presentation.components.common.horizontalEdgeBlend
import chromahub.rhythm.app.shared.presentation.components.bottomsheets.LicensesBottomSheet
import chromahub.rhythm.app.ui.utils.LazyListStateSaver
import chromahub.rhythm.app.features.local.presentation.viewmodel.MusicViewModel
import chromahub.rhythm.app.shared.presentation.viewmodel.AppUpdaterViewModel
import chromahub.rhythm.app.ui.theme.getFontPreviewStyle
import kotlinx.coroutines.delay
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.EaseOutQuint
import androidx.compose.animation.core.EaseInOutQuart
import androidx.compose.animation.core.EaseInBack
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.lerp
import chromahub.rhythm.app.features.local.presentation.screens.LibraryTab
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.text.toUpperCase
import androidx.compose.ui.text.toLowerCase
import androidx.compose.ui.text.capitalize
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.zIndex
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.TransformableState
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.AccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import chromahub.rhythm.app.R
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import chromahub.rhythm.app.shared.presentation.components.bottomsheets.AddToPlaylistBottomSheet
import chromahub.rhythm.app.features.local.presentation.screens.AddToPlaylistScreen
import chromahub.rhythm.app.shared.presentation.components.dialogs.CreatePlaylistDialog
import chromahub.rhythm.app.shared.presentation.components.dialogs.QueueActionDialog
import chromahub.rhythm.app.shared.presentation.components.player.MiniPlayer
import chromahub.rhythm.app.ui.LocalMiniPlayerPadding
import chromahub.rhythm.app.ui.theme.ActiveItemShape
import chromahub.rhythm.app.shared.presentation.components.icons.RhythmIcons.Delete
import chromahub.rhythm.app.features.local.presentation.screens.LibraryScreen
import chromahub.rhythm.app.shared.presentation.components.common.SmallTabAnimation
import chromahub.rhythm.app.shared.presentation.screens.player.PlayerScreen
import chromahub.rhythm.app.features.local.presentation.screens.PlaylistDetailScreen
import chromahub.rhythm.app.shared.presentation.screens.settings.SettingsScreenWrapper
import chromahub.rhythm.app.shared.presentation.screens.settings.*
import chromahub.rhythm.app.shared.presentation.components.MediaScanLoader
import chromahub.rhythm.app.shared.presentation.viewmodel.ThemeViewModel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import androidx.compose.runtime.mutableFloatStateOf

import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import chromahub.rhythm.app.shared.presentation.components.bottomsheets.AutoEQPresetPickerBottomSheet
import chromahub.rhythm.app.shared.presentation.components.bottomsheets.DeviceConfigurationBottomSheet
import chromahub.rhythm.app.features.local.presentation.components.dialogs.SaveCustomPresetDialog
import chromahub.rhythm.app.features.local.presentation.components.bottomsheets.EqualizerPresetOrderBottomSheet
import chromahub.rhythm.app.shared.presentation.components.common.rhythmMarquee
import chromahub.rhythm.app.shared.data.model.AutoEQProfile
import chromahub.rhythm.app.shared.data.model.CustomEqualizerPreset
import chromahub.rhythm.app.shared.data.model.EqualizerPresetType
import chromahub.rhythm.app.shared.data.model.UnifiedEqualizerPreset
import androidx.compose.ui.res.stringResource
import java.util.Locale

data class EqualizerPreset(
    val name: String,
    val icon: MaterialSymbolIcon,
    val bands: List<Float>,
    val type: EqualizerPresetType = EqualizerPresetType.BUILT_IN,
    val id: String = name,
    val brand: String? = null
)

@Composable
fun TunerAnimatedSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    chromahub.rhythm.app.shared.presentation.screens.settings.TunerAnimatedSwitch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier
    )
}

/**
 * Equalizer Screen - Advanced Audio Equalization
 * Full-featured equalizer with presets, frequency bands, and audio effects
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EqualizerScreen(
    navController: NavController,
    viewModel: MusicViewModel = rememberMusicViewModel()
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val isTablet = windowScreenWidthDp() >= 600

    // Collect states from settings
    val equalizerEnabledState by viewModel.equalizerEnabled.collectAsState()
    val equalizerPresetState by viewModel.equalizerPreset.collectAsState()
    val equalizerBandLevelsState by viewModel.equalizerBandLevels.collectAsState()
    val bassBoostEnabledState by viewModel.bassBoostEnabled.collectAsState()
    val bassBoostStrengthState by viewModel.bassBoostStrength.collectAsState()
    val virtualizerEnabledState by viewModel.virtualizerEnabled.collectAsState()
    val virtualizerStrengthState by viewModel.virtualizerStrength.collectAsState()
    val spatializationStatus by viewModel.spatializationStatus.collectAsState()
    val isSpatializationAvailable by viewModel.isSpatializationAvailable.collectAsState()
    val isBassBoostAvailableState by viewModel.isBassBoostAvailable.collectAsState()

    val appSettings = remember { AppSettings.getInstance(context) }
    val replayGainDrc by appSettings.replayGainDrc.collectAsState()
    val audioRoutingMode by appSettings.audioRoutingMode.collectAsState()
    val isBitPerfectActive = audioRoutingMode == "app"
    val isAudioOffloadActive by appSettings.isAudioOffloadActive.collectAsState()
    val batterySaverEnabled by appSettings.batterySaverEnabled.collectAsState()
    val batterySaverMode by appSettings.batterySaverMode.collectAsState()
    val batterySaverEnableOffload by appSettings.batterySaverEnableOffload.collectAsState()
    val isOffloadEnforced = batterySaverEnabled && (batterySaverMode == "auto" || (batterySaverMode == "manual" && batterySaverEnableOffload))

    // Update spatialization and bass boost availability when screen is shown
    LaunchedEffect(Unit) {
        viewModel.updateSpatializationStatus()
        viewModel.updateBassBoostAvailability()
    }

    // Local mutable states for UI
    var isEqualizerEnabled by remember { mutableStateOf(equalizerEnabledState) }
    // Own the PEQ accordion selection at screen scope so nested LazyColumn content
    // recomposition cannot recreate it or let a filter snapshot effect dismiss it.
    var expandedPeqFilterId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedPreset by remember { mutableStateOf(equalizerPresetState) }
    var bandLevels by remember {
        mutableStateOf(
            equalizerBandLevelsState.split(",").mapNotNull { it.toFloatOrNull() }.let { levels ->
                when {
                    levels.size == 10 -> levels
                    levels.size == 5 -> List(10) { if (it < 5) levels[it] else 0f }
                    else -> List(10) { 0f }
                }
            }
        )
    }

    LaunchedEffect(equalizerEnabledState) {
        if (isEqualizerEnabled != equalizerEnabledState) {
            isEqualizerEnabled = equalizerEnabledState
        }
    }

    LaunchedEffect(equalizerPresetState) {
        if (selectedPreset != equalizerPresetState) {
            selectedPreset = equalizerPresetState
        }
    }

    LaunchedEffect(equalizerBandLevelsState) {
        val parsed = equalizerBandLevelsState.split(",").mapNotNull { it.toFloatOrNull() }.let { levels ->
            when {
                levels.size == 10 -> levels
                levels.size == 5 -> List(10) { if (it < 5) levels[it] else 0f }
                else -> List(10) { 0f }
            }
        }
        if (parsed != bandLevels) {
            bandLevels = parsed
        }
    }
    var isBassBoostEnabled by remember(bassBoostEnabledState) { mutableStateOf(bassBoostEnabledState) }
    var bassBoostStrength by remember(bassBoostStrengthState) { mutableFloatStateOf(bassBoostStrengthState.toFloat()) }
    var isVirtualizerEnabled by remember(virtualizerEnabledState) { mutableStateOf(virtualizerEnabledState) }
    var virtualizerStrength by remember(virtualizerStrengthState) { mutableFloatStateOf(virtualizerStrengthState.toFloat()) }

    // Preset definitions & collectors
    val customPresets by viewModel.customEqualizerPresets.collectAsState()
    val presetOrder by viewModel.equalizerPresetOrder.collectAsState()
    val hiddenPresets by viewModel.hiddenEqualizerPresets.collectAsState()
    val pinnedAutoEQ by viewModel.pinnedAutoEQProfiles.collectAsState()
    val autoEQProfiles by viewModel.autoEQProfiles.collectAsState()
    val currentAutoEQProfile by viewModel.appSettings.autoEQProfile.collectAsState()
    val customAutoEQProfiles by viewModel.customAutoEQProfiles.collectAsState()
    val userDevicesJson by viewModel.appSettings.userAudioDevices.collectAsState()
    val userDevices = remember(userDevicesJson) {
        chromahub.rhythm.app.shared.data.model.UserAudioDevice.fromJson(userDevicesJson)
    }

    LaunchedEffect(Unit) {
        if (autoEQProfiles.isEmpty()) {
            viewModel.loadAutoEQProfiles()
        }
    }

    val builtInPresets = remember {
        listOf(
            EqualizerPreset("Flat", MaterialSymbolIcon("linear_scale", filled = true), listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
            EqualizerPreset("Rock", RhythmIcons.MusicNote, listOf(4.5f, 3.8f, 2.5f, 0.5f, -1.5f, -0.8f, 2.2f, 3.5f, 5.5f, 4.0f)),
            EqualizerPreset("Pop", MaterialSymbolIcon("star", filled = true), listOf(-1.5f, 0.5f, 2.8f, 4.2f, 3.5f, 2.0f, 0.5f, 1.5f, 2.5f, 1.0f)),
            EqualizerPreset("Jazz", MaterialSymbolIcon("piano", filled = true), listOf(3.5f, 2.8f, 1.5f, 0.5f, -1.5f, -0.5f, 1.8f, 2.5f, 4.0f, 3.0f)),
            EqualizerPreset("Classical", RhythmIcons.Library, listOf(3.0f, 1.5f, -0.5f, -1.5f, -2.0f, -1.5f, 0.5f, 2.5f, 3.5f, 2.5f)),
            EqualizerPreset("Electronic", MaterialSymbolIcon("graphic_eq", filled = true), listOf(5.5f, 4.8f, 3.5f, 1.5f, 0.5f, 0f, 2.5f, 4.5f, 5.0f, 4.5f)),
            EqualizerPreset("Hip Hop", MaterialSymbolIcon("graphic_eq", filled = true), listOf(6.5f, 5.5f, 3.5f, 1.5f, -0.5f, -0.8f, 1.8f, 3.5f, 4.5f, 3.5f)),
            EqualizerPreset("Vocal", MaterialSymbolIcon("record_voice_over", filled = true), listOf(-1.0f, 0.5f, 1.5f, 2.8f, 4.5f, 5.0f, 4.0f, 2.5f, 1.5f, 0.5f)),
            EqualizerPreset("Bass Boost", RhythmIcons.SpeakerFilled, listOf(6.0f, 5.0f, 3.5f, 1.5f, 0f, 0f, 0f, 0f, 0f, 0f)),
            EqualizerPreset("Treble Boost", MaterialSymbolIcon("waves", filled = true), listOf(0f, 0f, 0f, 0f, 0f, 0.5f, 1.5f, 3.0f, 5.0f, 6.0f)),
            EqualizerPreset("V-Shape", MaterialSymbolIcon("show_chart", filled = true), listOf(5.5f, 4.0f, 1.5f, -1.0f, -2.5f, -2.5f, -0.5f, 2.0f, 4.5f, 5.5f)),
            EqualizerPreset("Harman", RhythmIcons.HeadphonesFilled, listOf(3.5f, 2.0f, 0.5f, -1.0f, 0f, 0.5f, 1.5f, 2.0f, 2.5f, 1.0f))
        )
    }

    val allAvailablePresets = remember(builtInPresets, customPresets, customAutoEQProfiles, pinnedAutoEQ, currentAutoEQProfile, autoEQProfiles, userDevices) {
        val list = mutableListOf<EqualizerPreset>()

        fun resolveAutoEQBands(profileName: String): List<Float> {
            val foundProfile = autoEQProfiles.find { it.name.equals(profileName, ignoreCase = true) }
                ?: customAutoEQProfiles.find { it.name.equals(profileName, ignoreCase = true) }
            if (foundProfile != null && foundProfile.bands.size == 10) {
                return foundProfile.bands
            }
            val activeName = currentAutoEQProfile.ifBlank { selectedPreset.removePrefix("AutoEQ: ") }
            if (profileName.equals(activeName, ignoreCase = true) && bandLevels.size == 10 && bandLevels.any { it != 0f }) {
                return bandLevels
            }
            return List(10) { 0f }
        }

        // 1. AutoEQ profiles (First by default)
        pinnedAutoEQ.forEach { pinnedName ->
            val bands = resolveAutoEQBands(pinnedName)
            val profile = autoEQProfiles.find { it.name.equals(pinnedName, ignoreCase = true) }
                ?: customAutoEQProfiles.find { it.name.equals(pinnedName, ignoreCase = true) }
            list.add(
                EqualizerPreset(
                    name = "AutoEQ: $pinnedName",
                    icon = RhythmIcons.HeadphonesFilled,
                    bands = bands,
                    type = EqualizerPresetType.AUTO_EQ,
                    id = "AutoEQ: $pinnedName",
                    brand = profile?.brand
                )
            )
        }

        if (currentAutoEQProfile.isNotBlank() && currentAutoEQProfile != "None") {
            val activeKey = "AutoEQ: $currentAutoEQProfile"
            if (list.none { it.name == activeKey }) {
                val bands = resolveAutoEQBands(currentAutoEQProfile)
                val profile = autoEQProfiles.find { it.name.equals(currentAutoEQProfile, ignoreCase = true) }
                    ?: customAutoEQProfiles.find { it.name.equals(currentAutoEQProfile, ignoreCase = true) }
                list.add(
                    EqualizerPreset(
                        name = activeKey,
                        icon = RhythmIcons.HeadphonesFilled,
                        bands = bands,
                        type = EqualizerPresetType.AUTO_EQ,
                        id = activeKey,
                        brand = profile?.brand
                    )
                )
            }
        }

        userDevices.forEach { device ->
            val profileName = device.autoEQProfileName
            if (!profileName.isNullOrBlank() && profileName != "None") {
                val deviceKey = "AutoEQ: $profileName"
                if (list.none { it.name == deviceKey }) {
                    val bands = resolveAutoEQBands(profileName)
                    val profile = autoEQProfiles.find { it.name.equals(profileName, ignoreCase = true) }
                        ?: customAutoEQProfiles.find { it.name.equals(profileName, ignoreCase = true) }
                    list.add(
                        EqualizerPreset(
                            name = deviceKey,
                            icon = RhythmIcons.HeadphonesFilled,
                            bands = bands,
                            type = EqualizerPresetType.AUTO_EQ,
                            id = deviceKey,
                            brand = profile?.brand
                        )
                    )
                }
            }
        }

        customAutoEQProfiles.forEach { customAutoEQ ->
            val key = "AutoEQ: ${customAutoEQ.name}"
            if (list.none { it.name.equals(key, ignoreCase = true) || it.id.equals(key, ignoreCase = true) }) {
                val bands = if (customAutoEQ.bands.size == 10) customAutoEQ.bands else resolveAutoEQBands(customAutoEQ.name)
                list.add(
                    EqualizerPreset(
                        name = key,
                        icon = RhythmIcons.HeadphonesFilled,
                        bands = bands,
                        type = EqualizerPresetType.AUTO_EQ,
                        id = key,
                        brand = customAutoEQ.brand
                    )
                )
            }
        }

        // 2. Custom presets
        customPresets.forEach { custom ->
            list.add(
                EqualizerPreset(
                    name = custom.name,
                    icon = MaterialSymbolIcon("tune", filled = true),
                    bands = custom.bands,
                    type = EqualizerPresetType.CUSTOM,
                    id = custom.id
                )
            )
        }

        // 3. Built-in presets
        list.addAll(builtInPresets)

        list
    }

    val displayPresets = remember(allAvailablePresets, presetOrder, hiddenPresets, selectedPreset) {
        val isDefaultOrder = presetOrder == viewModel.appSettings.defaultEqualizerPresetOrder || presetOrder.isEmpty()
        val sorted = if (isDefaultOrder) {
            allAvailablePresets
        } else {
            allAvailablePresets.sortedBy { preset ->
                val idx = presetOrder.indexOf(preset.name)
                if (idx >= 0) {
                    idx
                } else if (preset.type == EqualizerPresetType.AUTO_EQ) {
                    -100 + allAvailablePresets.indexOf(preset)
                } else {
                    1000 + allAvailablePresets.indexOf(preset)
                }
            }
        }
        sorted.filter { preset ->
            preset.name !in hiddenPresets || preset.name == selectedPreset
        }
    }

    val frequencyLabels = listOf("31Hz", "62Hz", "125Hz", "250Hz", "500Hz", "1kHz", "2kHz", "4kHz", "8kHz", "16kHz")

    // Functions
    fun applyPreset(preset: EqualizerPreset) {
        if (isOffloadEnforced || isBitPerfectActive) return
        HapticUtils.performHapticFeedback(context, haptics, HapticType.HEAVY)
        selectedPreset = preset.name
        bandLevels = preset.bands

        // Save to settings
        viewModel.appSettings.setEqualizerPreset(preset.name)
        viewModel.appSettings.setEqualizerBandLevels(preset.bands.joinToString(","))

        if (preset.type == EqualizerPresetType.AUTO_EQ) {
            val autoEQName = preset.name.removePrefix("AutoEQ: ")
            viewModel.appSettings.setAutoEQProfile(autoEQName)
        } else {
            viewModel.appSettings.setAutoEQProfile("")
        }

        // Apply to service
        viewModel.applyEqualizerPreset(preset.name, preset.bands)
        if (preset.type != EqualizerPresetType.AUTO_EQ) {
            val gains = chromahub.rhythm.app.infrastructure.audio.peq.GraphicEq64.legacyTenBandTo64(preset.bands)
            val settings = chromahub.rhythm.app.infrastructure.audio.peq.PeqSettings(
                sourceName = "64-band Graphic EQ",
                filters = gains.mapIndexed { index, gain ->
                    chromahub.rhythm.app.infrastructure.audio.peq.PeqFilter(
                        type = chromahub.rhythm.app.infrastructure.audio.peq.PeqFilterType.PEAKING,
                        frequencyHz = chromahub.rhythm.app.infrastructure.audio.peq.GraphicEq64.CENTER_FREQUENCIES_HZ[index],
                        gainDb = gain.toDouble(),
                        q = chromahub.rhythm.app.infrastructure.audio.peq.GraphicEq64.BAND_Q,
                        enabled = kotlin.math.abs(gain) >= 0.05f
                    )
                }
            )
            viewModel.selectEqualizerDspMode(chromahub.rhythm.app.infrastructure.audio.peq.EqualizerDspMode.GRAPHIC_64)
            viewModel.saveGraphicEq64Settings(settings, gains)
            viewModel.appSettings.setEqualizerPreset(preset.name)
        }
    }

    fun updateBandLevel(band: Int, level: Float) {
        if (isOffloadEnforced || isBitPerfectActive) return
        val newLevels = bandLevels.toMutableList()
        newLevels[band] = level
        bandLevels = newLevels
        selectedPreset = "Custom"

        // Save to settings
        viewModel.appSettings.setEqualizerBandLevels(newLevels.joinToString(","))
        viewModel.appSettings.setEqualizerPreset("Custom")
        viewModel.appSettings.setAutoEQProfile("")

        // Apply to service
        val levelShort = (level * 100).toInt().toShort()
        viewModel.setEqualizerBandLevel(band.toShort(), levelShort)
    }

    // Dialog and Sheet States
    var showSavePresetDialog by remember { mutableStateOf(false) }
    var showReorderSheet by remember { mutableStateOf(false) }
    var showAutoEQSelector by remember { mutableStateOf(false) }
    var showDeviceConfigSheet by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }

    val doublePrecisionPeqEnabled by viewModel.appSettings.presetsPrefs.doublePrecisionPeqEnabled.collectAsState()
    val equalizerDspMode by viewModel.appSettings.presetsPrefs.equalizerDspMode.collectAsState()
    val parametricEqJson by viewModel.appSettings.presetsPrefs.parametricEqJson.collectAsState()
    val graphicEq64Json by viewModel.appSettings.presetsPrefs.graphicEq64Json.collectAsState()
    val peqBassGainDb by viewModel.appSettings.presetsPrefs.peqBassGainDb.collectAsState()
    val peqTiltDbPerOctave by viewModel.appSettings.presetsPrefs.peqTiltDbPerOctave.collectAsState()
    val activePeqSettings = remember(parametricEqJson) {
        chromahub.rhythm.app.infrastructure.audio.peq.PeqSettings.fromJson(parametricEqJson)
    }

    val importApoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val raw = runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            }.getOrNull()
            val fileName = uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.')
            if (!raw.isNullOrBlank() && viewModel.importEqualizerApoText(raw, fileName)) {
                Toast.makeText(context, R.string.equalizer_import_success, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, R.string.equalizer_import_no_filters, Toast.LENGTH_SHORT).show()
            }
        }
    }

    val isAutoEQPresetActive = remember(selectedPreset, currentAutoEQProfile, allAvailablePresets) {
        val activePreset = allAvailablePresets.find { it.name == selectedPreset }
        activePreset?.type == EqualizerPresetType.AUTO_EQ ||
        selectedPreset.startsWith("AutoEQ:", ignoreCase = true) ||
        (currentAutoEQProfile.isNotBlank() && currentAutoEQProfile != "None" && selectedPreset == currentAutoEQProfile)
    }

    val isManualCustom = remember(selectedPreset, allAvailablePresets) {
        selectedPreset == "Custom" || allAvailablePresets.none { it.name == selectedPreset }
    }

    // Screen entrance animation
    var showContent by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        delay(50)
        showContent = true
    }

    val contentAlpha by animateFloatAsState(
        targetValue = if (showContent) 1f else 0f,
        animationSpec = tween(durationMillis = 400),
        label = "contentAlpha"
    )

    val contentOffset by animateFloatAsState(
        targetValue = if (showContent) 0f else 30f,
        animationSpec = tween(durationMillis = 450),
        label = "contentOffset"
    )

    CollapsibleHeaderScreen(
        title = if (isAutoEQPresetActive) "AutoEQ" else stringResource(R.string.player_chip_equalizer),
        showBackButton = true,
        onBackClick = { navController.popBackStack() },
        headerActions = listOf(
            HeaderAction(
                icon = RhythmIcons.More,
                contentDescription = stringResource(R.string.content_desc_more_options),
                onClick = {
                    HapticUtils.performHapticFeedback(context, haptics, HapticType.HEAVY)
                    showMenu = true
                }
            )
        ),
        actions = {
            DropdownMenu(
                expanded = showMenu,
                onDismissRequest = { showMenu = false },
                modifier = Modifier
                    .widthIn(min = 220.dp)
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(4.dp),
                shape = RoundedCornerShape(20.dp)
            ) {
                RhythmGroupedMenuContent(
                    items = listOf(
                        RhythmMenuItem(
                            title = stringResource(R.string.eq_reorder_presets),
                            icon = MaterialSymbolIcon("sort", filled = true),
                            iconContainerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                            iconTint = MaterialTheme.colorScheme.onSecondaryContainer,
                            onClick = {
                                showMenu = false
                                showReorderSheet = true
                            }
                        ),
                        RhythmMenuItem(
                            title = stringResource(R.string.equalizerscreen_autoeq_profiles),
                            icon = MaterialSymbolIcon("headphones", filled = true),
                            iconContainerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                            iconTint = MaterialTheme.colorScheme.onPrimaryContainer,
                            onClick = {
                                showMenu = false
                                showAutoEQSelector = true
                            }
                        ),
                        RhythmMenuItem(
                            title = stringResource(R.string.equalizer_import_parametric),
                            icon = MaterialSymbolIcon("upload_file", filled = true),
                            iconContainerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                            iconTint = MaterialTheme.colorScheme.onSecondaryContainer,
                            onClick = {
                                showMenu = false
                                importApoLauncher.launch(arrayOf("text/*", "*/*"))
                            }
                        ),
                        RhythmMenuItem(
                            title = stringResource(R.string.eq_manage_all_devices),
                            icon = MaterialSymbolIcon("tune", filled = true),
                            iconContainerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.6f),
                            iconTint = MaterialTheme.colorScheme.onTertiaryContainer,
                            onClick = {
                                showMenu = false
                                showDeviceConfigSheet = true
                            }
                        ),
                        RhythmMenuItem(
                            title = stringResource(R.string.eq_system_equalizer),
                            icon = RhythmIcons.Equalizer,
                            iconContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
                            onClick = {
                                showMenu = false
                                val activity = context as? Activity
                                viewModel.openSystemEqualizer(activity, MainActivity.DISPLAY_AUDIO_EFFECT_CONTROL_PANEL_REQUEST)
                            }
                        ),
                        RhythmMenuItem(
                            title = stringResource(R.string.settings_viper_title),
                            icon = MaterialSymbolIcon("developer_board", filled = true),
                            iconContainerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                            iconTint = MaterialTheme.colorScheme.onPrimaryContainer,
                            onClick = {
                                showMenu = false
                                navController.navigate(Screen.TunerViper.route)
                            }
                        )
                    )
                )
                val selectedDspMode = chromahub.rhythm.app.infrastructure.audio.peq.EqualizerDspMode.fromStored(equalizerDspMode)
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.equalizer_graphic_mode)) },
                    onClick = {
                        showMenu = false
                        viewModel.selectEqualizerDspMode(chromahub.rhythm.app.infrastructure.audio.peq.EqualizerDspMode.GRAPHIC_64)
                        viewModel.setEqualizerEnabled(true)
                        navController.navigate(Screen.Equalizer.route) { launchSingleTop = true }
                    },
                    trailingIcon = {
                        Switch(
                            checked = isEqualizerEnabled && selectedDspMode == chromahub.rhythm.app.infrastructure.audio.peq.EqualizerDspMode.GRAPHIC_64,
                            onCheckedChange = { enabled ->
                                showMenu = false
                                if (enabled) {
                                    viewModel.selectEqualizerDspMode(chromahub.rhythm.app.infrastructure.audio.peq.EqualizerDspMode.GRAPHIC_64)
                                    viewModel.setEqualizerEnabled(true)
                                } else {
                                    viewModel.setEqualizerEnabled(false)
                                }
                            }
                        )
                    }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.equalizer_parametric_mode)) },
                    onClick = {
                        showMenu = false
                        viewModel.selectEqualizerDspMode(chromahub.rhythm.app.infrastructure.audio.peq.EqualizerDspMode.PARAMETRIC)
                        viewModel.setEqualizerEnabled(true)
                        navController.navigate(Screen.Equalizer.route) { launchSingleTop = true }
                    },
                    trailingIcon = {
                        Switch(
                            checked = isEqualizerEnabled && selectedDspMode == chromahub.rhythm.app.infrastructure.audio.peq.EqualizerDspMode.PARAMETRIC,
                            onCheckedChange = { enabled ->
                                showMenu = false
                                if (enabled) {
                                    viewModel.selectEqualizerDspMode(chromahub.rhythm.app.infrastructure.audio.peq.EqualizerDspMode.PARAMETRIC)
                                    viewModel.setEqualizerEnabled(true)
                                } else {
                                    viewModel.setEqualizerEnabled(false)
                                }
                            }
                        )
                    }
                )
            }
        },
        headerContent = {
            // Equalizer Enable/Disable Card 
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (isEqualizerEnabled)
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
                    else
                        MaterialTheme.colorScheme.surfaceContainer
                ),
                shape = ActiveItemShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (isTablet) 28.dp else 24.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp) 
                ) {
                    Icon(
                        imageVector = RhythmIcons.Equalizer,
                        contentDescription = null,
                        tint = if (isEqualizerEnabled && !isOffloadEnforced && !isBitPerfectActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(35.dp)
                    )
                    Spacer(modifier = Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = when {
                                    isOffloadEnforced -> stringResource(R.string.equalizer_status_disabled_lite_mode)
                                    isBitPerfectActive -> stringResource(R.string.equalizer_status_disabled_bitperfect_mode)
                                    isEqualizerEnabled -> stringResource(R.string.common_active)
                                    else -> stringResource(R.string.common_disabled)
                                },
                                style = MaterialTheme.typography.titleLarge, 
                                fontWeight = FontWeight.Bold
                            )
                        }
                        if (isOffloadEnforced) {
                            Text(
                                text = stringResource(R.string.replay_gain_disabled_battery),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else if (isBitPerfectActive) {
                            Text(
                                text = stringResource(R.string.audio_routing_bit_perfect_disabled_effect),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else if (isAudioOffloadActive && !isEqualizerEnabled) {
                            Text(
                                text = stringResource(R.string.replay_gain_offload_warning),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    TunerAnimatedSwitch(
                        checked = if (isOffloadEnforced || isBitPerfectActive) false else isEqualizerEnabled,
                        onCheckedChange = { enabled ->
                            if (!isOffloadEnforced && !isBitPerfectActive) {
                                isEqualizerEnabled = enabled
                                viewModel.setEqualizerEnabled(enabled)
                            }
                        },
                        enabled = !isOffloadEnforced && !isBitPerfectActive
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
        }
    ) { modifier ->
        val lazyListState = rememberSaveable(
            saver = LazyListStateSaver
        ) {
            androidx.compose.foundation.lazy.LazyListState()
        }

        val presetRowState = rememberLazyListState()
        var presetToScrollTo by remember { mutableStateOf<String?>(null) }

        LaunchedEffect(isManualCustom) {
            if (isManualCustom) {
                presetRowState.animateScrollToItem(0)
            }
        }

        LaunchedEffect(presetToScrollTo, displayPresets) {
            val target = presetToScrollTo ?: return@LaunchedEffect
            val targetIndex = displayPresets.indexOfFirst {
                it.name.equals(target, ignoreCase = true) ||
                it.name.equals("AutoEQ: $target", ignoreCase = true) ||
                it.name.removePrefix("AutoEQ: ").equals(target, ignoreCase = true)
            }
            if (targetIndex >= 0) {
                val scrollIndex = if (isManualCustom) targetIndex + 1 else targetIndex
                presetRowState.animateScrollToItem(scrollIndex)
                presetToScrollTo = null
            }
        }

        val presetsContent: @Composable () -> Unit = {
            LazyRow(
                state = presetRowState,
                modifier = Modifier.horizontalEdgeBlend(lazyListState = presetRowState, fadeWidth = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(horizontal = 8.dp)
            ) {
                if (isManualCustom) {
                    item(key = "custom_preset") {
                        SmallTabAnimation(
                            index = -1,
                            selectedIndex = -1,
                            title = stringResource(R.string.eq_preset_type_custom),
                            selectedColor = MaterialTheme.colorScheme.primaryContainer,
                            onSelectedColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            unselectedColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            onUnselectedColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            onClick = {
                                HapticUtils.performHapticFeedback(context, haptics, HapticType.LIGHT)
                                showSavePresetDialog = true
                            },
                            onLongClick = { showReorderSheet = true },
                            content = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                                ) {
                                    Icon(
                                        imageVector = MaterialSymbolIcon("tune", filled = true),
                                        contentDescription = stringResource(R.string.eq_preset_type_custom),
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = stringResource(R.string.eq_preset_type_custom),
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        )
                    }
                }

                itemsIndexed(displayPresets, key = { _, it -> "preset_${it.id}" }) { index, preset ->
                    val isSelected = selectedPreset == preset.name
                    val selectedIndex = displayPresets.indexOfFirst { it.name == selectedPreset }

                    val displayName = when (preset.type) {
                        EqualizerPresetType.BUILT_IN -> getLocalizedPresetName(preset.name)
                        EqualizerPresetType.AUTO_EQ -> preset.name.removePrefix("AutoEQ: ")
                        EqualizerPresetType.CUSTOM -> preset.name
                    }

                    SmallTabAnimation(
                        index = index,
                        selectedIndex = selectedIndex,
                        title = displayName,
                        selectedColor = MaterialTheme.colorScheme.primaryContainer,
                        onSelectedColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        unselectedColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        onUnselectedColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        onClick = { applyPreset(preset) },
                        onLongClick = { showReorderSheet = true },
                        content = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                            ) {
                                Icon(
                                    imageVector = preset.icon,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = displayName,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                )

                                if (preset.type == EqualizerPresetType.CUSTOM) {
                                    Surface(
                                        color = if (isSelected)
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                                        else
                                            MaterialTheme.colorScheme.surfaceVariant,
                                        shape = RoundedCornerShape(4.dp),
                                        modifier = Modifier.padding(start = 2.dp)
                                    ) {
                                        Text(
                                            text = stringResource(R.string.eq_preset_type_custom),
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    )
                }

                item(key = "reorder_presets") {
                    SmallTabAnimation(
                        index = -3,
                        selectedIndex = -2,
                        title = stringResource(R.string.eq_reorder),
                        selectedColor = MaterialTheme.colorScheme.secondaryContainer,
                        onSelectedColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        unselectedColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        onUnselectedColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        onClick = {
                            HapticUtils.performHapticFeedback(context, haptics, HapticType.LIGHT)
                            showReorderSheet = true
                        },
                        content = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                            ) {
                                Icon(
                                    imageVector = MaterialSymbolIcon("sort", filled = true),
                                    contentDescription = stringResource(R.string.eq_reorder),
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = stringResource(R.string.eq_reorder),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    )
                }
            }
        }

        val frequencyBandsContent: @Composable () -> Unit = {
            val dspMode = chromahub.rhythm.app.infrastructure.audio.peq.EqualizerDspMode.fromStored(equalizerDspMode)
            val graphicSettings = remember(graphicEq64Json) {
                chromahub.rhythm.app.infrastructure.audio.peq.PeqSettings.fromJson(graphicEq64Json)
            }
            val baseSettings = if (dspMode == chromahub.rhythm.app.infrastructure.audio.peq.EqualizerDspMode.GRAPHIC_64) {
                graphicSettings
                    ?: activePeqSettings?.takeIf { it.sourceName == "64-band Graphic EQ" && it.filters.size == 64 }
                    ?: if (bandLevels.size == 64) {
                        chromahub.rhythm.app.infrastructure.audio.peq.PeqFitter.from10BandDirect(
                            bandLevels,
                            chromahub.rhythm.app.infrastructure.audio.peq.GraphicEq64.CENTER_FREQUENCIES_HZ.map { it.toInt() },
                            "Migrated legacy preset"
                        )
                    } else chromahub.rhythm.app.infrastructure.audio.peq.PeqFitter.from10BandDirect(bandLevels, sourceName = "Migrated legacy preset")
            } else activePeqSettings ?: chromahub.rhythm.app.infrastructure.audio.peq.PeqSettings.flatParametric()
            val currentGains = remember(parametricEqJson, graphicEq64Json, equalizerDspMode) {
                DoubleArray(64) { index -> baseSettings.filters.getOrNull(index)?.gainDb ?: 0.0 }
            }
            var displayedGains by remember(parametricEqJson, graphicEq64Json, equalizerDspMode) {
                mutableStateOf(currentGains.map { it.toFloat() })
            }
            var displayedPreamp by remember(parametricEqJson, graphicEq64Json, equalizerDspMode) {
                mutableFloatStateOf(baseSettings.preampDb.toFloat())
            }
            var displayedPreampEnabled by remember(parametricEqJson, graphicEq64Json, equalizerDspMode) {
                mutableStateOf(baseSettings.preampEnabled)
            }

            var peqDraft by remember(parametricEqJson) {
                mutableStateOf(activePeqSettings ?: chromahub.rhythm.app.infrastructure.audio.peq.PeqSettings.flatParametric())
            }
            fun publishGraphicEq(
                gains: List<Float>,
                preampDb: Float = displayedPreamp,
                preampEnabled: Boolean = displayedPreampEnabled
            ) {
                val filters = chromahub.rhythm.app.infrastructure.audio.peq.GraphicEq64.CENTER_FREQUENCIES_HZ
                    .mapIndexed { index, frequency ->
                        chromahub.rhythm.app.infrastructure.audio.peq.PeqFilter(
                            type = chromahub.rhythm.app.infrastructure.audio.peq.PeqFilterType.PEAKING,
                            frequencyHz = frequency,
                            gainDb = gains[index].toDouble().coerceIn(-15.0, 15.0),
                            q = chromahub.rhythm.app.infrastructure.audio.peq.GraphicEq64.BAND_Q,
                            enabled = kotlin.math.abs(gains[index]) >= 0.05f
                        )
                    }
                val settings = chromahub.rhythm.app.infrastructure.audio.peq.PeqSettings(
                    preampDb = preampDb.toDouble().coerceIn(-24.0, 12.0),
                    preampEnabled = preampEnabled,
                    filters = filters,
                    sourceName = "64-band Graphic EQ"
                )
                viewModel.saveGraphicEq64Settings(settings, gains)
                bandLevels = gains
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = dspMode == chromahub.rhythm.app.infrastructure.audio.peq.EqualizerDspMode.GRAPHIC_64,
                        onClick = { viewModel.selectEqualizerDspMode(chromahub.rhythm.app.infrastructure.audio.peq.EqualizerDspMode.GRAPHIC_64) },
                        label = { Text(stringResource(R.string.equalizer_graphic_mode)) }
                    )
                    FilterChip(
                        selected = dspMode == chromahub.rhythm.app.infrastructure.audio.peq.EqualizerDspMode.PARAMETRIC,
                        onClick = { viewModel.selectEqualizerDspMode(chromahub.rhythm.app.infrastructure.audio.peq.EqualizerDspMode.PARAMETRIC) },
                        label = { Text(stringResource(R.string.equalizer_parametric_mode)) }
                    )
                }

                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.replay_gain_prevent_clipping),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = stringResource(R.string.replay_gain_prevent_clipping_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TunerAnimatedSwitch(
                            checked = replayGainDrc,
                            onCheckedChange = { appSettings.setReplayGainDrc(it) }
                        )
                    }
                }

                if (dspMode == chromahub.rhythm.app.infrastructure.audio.peq.EqualizerDspMode.GRAPHIC_64) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text(
                            text = stringResource(R.string.equalizer_graphic_precision_title),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.equalizer_graphic_spectrum_summary),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(
                        enabled = !isOffloadEnforced && !isBitPerfectActive,
                        onClick = {
                            val flat = List(64) { 0f }
                            displayedGains = flat
                            displayedPreamp = 0f
                            publishGraphicEq(flat, 0f)
                        }
                    ) { Text(stringResource(R.string.equalizer_graphic_reset_flat)) }
                }

                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                        ManualPreampControls(
                            value = displayedPreamp,
                            preampEnabled = displayedPreampEnabled,
                            canEdit = !isOffloadEnforced && !isBitPerfectActive && isEqualizerEnabled,
                            onEnabledChange = { enabled ->
                                displayedPreampEnabled = enabled
                                publishGraphicEq(displayedGains, displayedPreamp, enabled)
                            },
                            onValueChange = { value ->
                                displayedPreamp = value
                                publishGraphicEq(displayedGains, value, displayedPreampEnabled)
                            }
                        )
                    }
                }

                val graphicNodeFrequencies = chromahub.rhythm.app.infrastructure.audio.peq.GraphicEq64.CENTER_FREQUENCIES_HZ.toList()
                val graphRate = chromahub.rhythm.app.infrastructure.audio.peq.RhythmParametricEqAudioProcessor
                    .telemetrySnapshot().inputSampleRateHz.takeIf { it >= 8_000 } ?: 48_000
                val graphicSettings = chromahub.rhythm.app.infrastructure.audio.peq.GraphicEq64.calibrate(
                    chromahub.rhythm.app.infrastructure.audio.peq.PeqSettings(
                        preampDb = displayedPreamp.toDouble(),
                        preampEnabled = displayedPreampEnabled,
                        filters = graphicNodeFrequencies.mapIndexed { index, frequency ->
                            chromahub.rhythm.app.infrastructure.audio.peq.PeqFilter(
                                type = chromahub.rhythm.app.infrastructure.audio.peq.PeqFilterType.PEAKING,
                                frequencyHz = frequency,
                                gainDb = displayedGains[index].toDouble(),
                                q = chromahub.rhythm.app.infrastructure.audio.peq.GraphicEq64.BAND_Q,
                                enabled = kotlin.math.abs(displayedGains[index]) >= 0.05f
                            )
                        }
                    ),
                    graphRate.toDouble()
                )
                val graphicResponseAt: (Double) -> Double = { frequency ->
                    chromahub.rhythm.app.infrastructure.audio.peq.PeqMath.responseDb(
                        graphicSettings, frequency, graphRate.toDouble()
                    )
                }
                FrequencyResponseCurve(
                    modifier = Modifier.fillMaxWidth(),
                    nodeFrequenciesHz = graphicNodeFrequencies,
                    nodeGainsDb = graphicNodeFrequencies.map(graphicResponseAt),
                    responseKey = listOf(displayedGains, displayedPreamp, displayedPreampEnabled, graphRate),
                    responseAt = graphicResponseAt,
                    phaseAt = { frequency ->
                        chromahub.rhythm.app.infrastructure.audio.peq.PeqMath.phaseResponseDegrees(
                            graphicSettings, frequency, graphRate.toDouble()
                        )
                    },
                    groupDelayAt = { frequency ->
                        chromahub.rhythm.app.infrastructure.audio.peq.PeqMath.groupDelaySamples(
                            graphicSettings, frequency, graphRate.toDouble()
                        )
                    }
                )

                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(vertical = 12.dp)) {
                        Text(
                            stringResource(R.string.equalizer_graphic_band_count),
                            modifier = Modifier.padding(horizontal = 14.dp),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        androidx.compose.foundation.lazy.LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            items(64) { index ->
                                val frequency = chromahub.rhythm.app.infrastructure.audio.peq.GraphicEq64.CENTER_FREQUENCIES_HZ[index]
                                val label = when {
                                    frequency >= 1000.0 -> String.format(Locale.ROOT, "%.1fk", frequency / 1000.0)
                                    else -> String.format(Locale.ROOT, "%.0f", frequency)
                                }
                                val sliderState = rememberSliderState(value = displayedGains[index], trackRange = -15f..15f)
                                val current by rememberUpdatedState(displayedGains[index])
                                val onBand by rememberUpdatedState<(Float, Boolean) -> Unit>({ v, release ->
                                    val updated = chromahub.rhythm.app.infrastructure.audio.peq.GraphicEq64.updateBandGain(displayedGains, index, v)
                                    displayedGains = updated
                                    if (release) publishGraphicEq(updated)
                                })
                                LaunchedEffect(sliderState) {
                                    var dragged = false
                                    snapshotFlow { sliderState.value to sliderState.isDragging }.collect { (v, drag) ->
                                        if (drag) { dragged = true; onBand(v, false) }
                                        else if (dragged || kotlin.math.abs(v - current) > 0.001f) {
                                            dragged = false; onBand(v, true)
                                        }
                                    }
                                }
                                SideEffect {
                                    if (!sliderState.isDragging && sliderState.value != current) sliderState.value = current
                                }
                                Column(Modifier.width(48.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(text = String.format(Locale.ROOT, "%+.1f", displayedGains[index]), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, maxLines = 1)
                                        VerticalSlider(state = sliderState, onValueChange = { value -> sliderState.value = value }, topToBottom = false, enabled = !isOffloadEnforced && !isBitPerfectActive && isEqualizerEnabled, modifier = Modifier.width(48.dp).height(176.dp))
                                        Text(text = label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
                                        Text(text = if (frequency >= 1000.0) "kHz" else "Hz", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                    }
                            }
                        }
                        }
                    }
                }

                } else {
                    val graphRate = chromahub.rhythm.app.infrastructure.audio.peq.RhythmParametricEqAudioProcessor
                        .telemetrySnapshot().inputSampleRateHz.takeIf { it >= 8_000 } ?: 48_000
                    FrequencyResponseCurve(
                        modifier = Modifier.fillMaxWidth(),
                        nodeFrequenciesHz = peqDraft.filters.filter { it.enabled }.map { it.frequencyHz },
                        nodeGainsDb = peqDraft.filters.filter { it.enabled }.map { filter ->
                            chromahub.rhythm.app.infrastructure.audio.peq.PeqMath.responseDb(
                                peqDraft, filter.frequencyHz, graphRate.toDouble()
                            )
                        },
                        responseKey = listOf(peqDraft, graphRate),
                        responseAt = { frequency ->
                            chromahub.rhythm.app.infrastructure.audio.peq.PeqMath.responseDb(
                                peqDraft, frequency, graphRate.toDouble()
                            )
                        },
                        phaseAt = { frequency ->
                            chromahub.rhythm.app.infrastructure.audio.peq.PeqMath.phaseResponseDegrees(
                                peqDraft, frequency, graphRate.toDouble()
                            )
                        },
                        groupDelayAt = { frequency ->
                            chromahub.rhythm.app.infrastructure.audio.peq.PeqMath.groupDelaySamples(
                                peqDraft, frequency, graphRate.toDouble()
                            )
                        }
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(stringResource(R.string.equalizer_parametric_editor_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            ManualPreampControls(
                                value = peqDraft.preampDb.toFloat(),
                                preampEnabled = peqDraft.preampEnabled,
                                canEdit = !isOffloadEnforced && !isBitPerfectActive && isEqualizerEnabled,
                                onEnabledChange = { enabled ->
                                    val updated = peqDraft.copy(preampEnabled = enabled, sourceName = "Manual PEQ").sanitized()
                                    peqDraft = updated
                                    viewModel.saveParametricEqSettings(updated)
                                },
                                onValueChange = { value ->
                                    val updated = peqDraft.copy(preampDb = value.toDouble(), sourceName = "Manual PEQ").sanitized()
                                    peqDraft = updated
                                    viewModel.saveParametricEqSettings(updated)
                                }
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(stringResource(R.string.equalizer_parametric_filter_count, peqDraft.filters.size), modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                                TextButton(
                                    enabled = peqDraft.filters.size < 64 && !isOffloadEnforced && !isBitPerfectActive,
                                    onClick = {
                                        // Search the full usable spectrum, preferring frequencies near 1 kHz.
                                        // The previous >=1 kHz-only search had too few unique candidates and
                                        // fell back to 1 kHz, creating duplicate bands once those were occupied.
                                        val occupied = peqDraft.filters.map { it.frequencyHz }
                                        // Use a dense logarithmic candidate grid so even imported/custom
                                        // frequencies cannot exhaust the choices before the 64-band limit.
                                        val nextFrequency = (0..4095)
                                            .map { 10.0 * Math.pow(2400.0, it / 4095.0) }
                                            .sortedBy { kotlin.math.abs(kotlin.math.ln(it / 1_000.0)) }
                                            .firstOrNull { candidate ->
                                                occupied.none { kotlin.math.abs(it - candidate) < 0.01 }
                                            } ?: 1_000.0
                                        val updated = viewModel.appendParametricEqFilter(
                                            fallbackSettings = peqDraft,
                                            filter = chromahub.rhythm.app.infrastructure.audio.peq.PeqFilter(
                                                frequencyHz = nextFrequency
                                            )
                                        )
                                        peqDraft = updated
                                    }
                                ) { Text(stringResource(R.string.equalizer_add_band)) }
                            }
                            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(stringResource(R.string.equalizer_parametric_editor_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                LazyVerticalGrid(
                                    columns = GridCells.Adaptive(minSize = 88.dp),
                                    modifier = Modifier.fillMaxWidth().heightIn(max = 252.dp),
                                    contentPadding = PaddingValues(2.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    items(peqDraft.filters, key = { it.id }) { item ->
                                        val index = peqDraft.filters.indexOfFirst { it.id == item.id }
                                        val selected = expandedPeqFilterId == item.id
                                        FilterChip(
                                            selected = selected,
                                            onClick = { expandedPeqFilterId = chromahub.rhythm.app.infrastructure.audio.peq.PeqAccordionSelection.toggle(expandedPeqFilterId, item.id) },
                                            label = {
                                                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                                    Text(stringResource(R.string.equalizer_filter_index, index + 1))
                                                    Text(String.format(Locale.ROOT, "%.0f Hz", item.frequencyHz), style = MaterialTheme.typography.labelSmall)
                                                }
                                            },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                                val selectedIndex = peqDraft.filters.indexOfFirst { it.id == expandedPeqFilterId }
                                if (selectedIndex >= 0) {
                                    val filter = peqDraft.filters[selectedIndex]
                                    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text(stringResource(R.string.equalizer_filter_index, selectedIndex + 1), modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                                                PeqFilterTypePicker(
                                                    selected = filter.type,
                                                    enabled = !isOffloadEnforced && !isBitPerfectActive && isEqualizerEnabled,
                                                    onSelected = { type ->
                                                        val updated = peqDraft.copy(filters = peqDraft.filters.toMutableList().also { it[selectedIndex] = filter.copy(type = type) }, sourceName = "Manual PEQ").sanitized()
                                                        peqDraft = updated; viewModel.saveParametricEqSettings(updated)
                                                    }
                                                )
                                                TextButton(
                                                    enabled = peqDraft.filters.size > 1 && !isOffloadEnforced && !isBitPerfectActive,
                                                    onClick = {
                                                        val updated = peqDraft.copy(filters = peqDraft.filters.filterNot { it.id == filter.id }).sanitized()
                                                        peqDraft = updated; expandedPeqFilterId = null
                                                        viewModel.saveParametricEqSettings(updated)
                                                    }
                                                ) { Text(stringResource(R.string.equalizer_remove_filter)) }
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                NumericPeqField(
                                                    label = stringResource(R.string.equalizer_frequency_hz), value = filter.frequencyHz,
                                                    enabled = !isOffloadEnforced && !isBitPerfectActive && isEqualizerEnabled,
                                                    clamp = chromahub.rhythm.app.infrastructure.audio.peq.PeqNumericInput::frequencyHz,
                                                    modifier = Modifier.weight(1f),
                                                    onCommit = { value ->
                                                        val updated = peqDraft.copy(filters = peqDraft.filters.toMutableList().also { it[selectedIndex] = filter.copy(frequencyHz = value) }, sourceName = "Manual PEQ").sanitized()
                                                        peqDraft = updated; viewModel.saveParametricEqSettings(updated)
                                                    }
                                                )
                                                NumericPeqField(
                                                    label = stringResource(R.string.equalizer_gain_db), value = filter.gainDb,
                                                    enabled = !isOffloadEnforced && !isBitPerfectActive && isEqualizerEnabled && filter.type.hasGain,
                                                    clamp = chromahub.rhythm.app.infrastructure.audio.peq.PeqNumericInput::gainDb,
                                                    modifier = Modifier.weight(1f),
                                                    onCommit = { value ->
                                                        val updated = peqDraft.copy(filters = peqDraft.filters.toMutableList().also { it[selectedIndex] = filter.copy(gainDb = value) }, sourceName = "Manual PEQ").sanitized()
                                                        peqDraft = updated; viewModel.saveParametricEqSettings(updated)
                                                    }
                                                )
                                                NumericPeqField(
                                                    label = stringResource(R.string.equalizer_q_factor), value = filter.q,
                                                    enabled = !isOffloadEnforced && !isBitPerfectActive && isEqualizerEnabled,
                                                    clamp = chromahub.rhythm.app.infrastructure.audio.peq.PeqNumericInput::q,
                                                    modifier = Modifier.weight(1f),
                                                    onCommit = { value ->
                                                        val updated = peqDraft.copy(filters = peqDraft.filters.toMutableList().also { it[selectedIndex] = filter.copy(q = value) }, sourceName = "Manual PEQ").sanitized()
                                                        peqDraft = updated; viewModel.saveParametricEqSettings(updated)
                                                    }
                                                )
                                            }
                                            PeqFilterSliderControls(
                                                filter = filter, enabled = !isOffloadEnforced && !isBitPerfectActive && isEqualizerEnabled,
                                                onUpdate = { changed ->
                                                    val updated = peqDraft.copy(filters = peqDraft.filters.toMutableList().also { it[selectedIndex] = changed }, sourceName = "Manual PEQ").sanitized()
                                                    peqDraft = updated; viewModel.saveParametricEqSettings(updated)
                                                }
                                            )
                                        }
                                    }
                                }
                            }

                if (dspMode == chromahub.rhythm.app.infrastructure.audio.peq.EqualizerDspMode.PARAMETRIC &&
                    doublePrecisionPeqEnabled && isAutoEQPresetActive && isEqualizerEnabled) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(stringResource(R.string.equalizer_parametric_target_tuner), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                            NumericPeqField(
                                label = stringResource(R.string.equalizer_bass_gain_db),
                                value = peqBassGainDb.toDouble(),
                                enabled = !isOffloadEnforced && !isBitPerfectActive,
                                clamp = { it.takeIf(Double::isFinite)?.coerceIn(-6.0, 9.0) ?: 0.0 },
                                onCommit = { viewModel.refitActiveParametricEq(it.toFloat(), peqTiltDbPerOctave) }
                            )
                            NumericPeqField(
                                label = stringResource(R.string.equalizer_tilt_db_oct),
                                value = peqTiltDbPerOctave.toDouble(),
                                enabled = !isOffloadEnforced && !isBitPerfectActive,
                                clamp = { it.takeIf(Double::isFinite)?.coerceIn(-2.0, 2.0) ?: 0.0 },
                                onCommit = { viewModel.refitActiveParametricEq(peqBassGainDb, it.toFloat()) }
                            )
                        }
                    }
                }
            }
        }

            }
            }
        }

        val audioEffectsContent: @Composable (Boolean) -> Unit = { stackInColumn ->
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = context.getString(R.string.audio_effects),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 16.dp)
                )

                FinalDspTelemetryPanel()

                val bassBoostCard: @Composable (Modifier) -> Unit = { cardModifier ->
                    ExpressiveEffectCard(
                        title = stringResource(R.string.settings_bass_boost),
                        icon = RhythmIcons.SpeakerFilled,
                        value = bassBoostStrength,
                        valueRange = 0f..1000f,
                        isEnabled = if (isOffloadEnforced || isBitPerfectActive) false else (isBassBoostEnabled && isBassBoostAvailableState),
                        isAvailable = if (isOffloadEnforced || isBitPerfectActive) false else isBassBoostAvailableState,
                        activeColor = MaterialTheme.colorScheme.secondary,
                        activeContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                        onActiveContainerColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        onValueChange = { strength ->
                            if (!isOffloadEnforced && !isBitPerfectActive) {
                                HapticUtils.performHapticFeedback(context, haptics, HapticType.LIGHT)
                                bassBoostStrength = strength
                                viewModel.setBassBoost(true, strength.toInt().toShort())
                            }
                        },
                        onEnabledChange = { enabled ->
                            if (!isOffloadEnforced && !isBitPerfectActive && isBassBoostAvailableState) {
                                HapticUtils.performHapticFeedback(context, haptics, HapticType.HEAVY)
                                isBassBoostEnabled = enabled
                                viewModel.setBassBoost(enabled, bassBoostStrength.toInt().toShort())
                            }
                        },
                        statusText = when {
                            isOffloadEnforced -> "Disabled (Lite Mode)"
                            isBitPerfectActive -> "Disabled (Bit-Perfect Mode)"
                            !isBassBoostAvailableState -> stringResource(R.string.common_unavailable)
                            isBassBoostEnabled -> stringResource(R.string.common_active)
                            isAudioOffloadActive -> "Enhance Lows\n(will disable offload)"
                            else -> stringResource(R.string.eq_enhance_lows)
                        },
                        modifier = cardModifier
                    )
                }

                val virtualizerCard: @Composable (Modifier) -> Unit = { cardModifier ->
                    ExpressiveEffectCard(
                        title = stringResource(R.string.virtualizer),
                        icon = RhythmIcons.HeadphonesFilled,
                        value = virtualizerStrength,
                        valueRange = 0f..1000f,
                        isEnabled = if (isOffloadEnforced || isBitPerfectActive) false else (isVirtualizerEnabled && isSpatializationAvailable),
                        isAvailable = if (isOffloadEnforced || isBitPerfectActive) false else isSpatializationAvailable,
                        activeColor = MaterialTheme.colorScheme.tertiary,
                        activeContainerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        onActiveContainerColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        onValueChange = { strength ->
                            if (!isOffloadEnforced && !isBitPerfectActive) {
                                HapticUtils.performHapticFeedback(context, haptics, HapticType.LIGHT)
                                virtualizerStrength = strength
                                viewModel.setVirtualizer(true, strength.toInt().toShort())
                            }
                        },
                        onEnabledChange = { enabled ->
                            if (!isOffloadEnforced && !isBitPerfectActive && isSpatializationAvailable) {
                                HapticUtils.performHapticFeedback(context, haptics, HapticType.HEAVY)
                                isVirtualizerEnabled = enabled
                                viewModel.setVirtualizer(enabled, virtualizerStrength.toInt().toShort())
                            }
                        },
                        statusText = when {
                            isOffloadEnforced -> "Disabled (Lite Mode)"
                            isBitPerfectActive -> "Disabled (Bit-Perfect Mode)"
                            !isSpatializationAvailable -> stringResource(R.string.eq_mono_only)
                            isVirtualizerEnabled -> stringResource(R.string.common_active)
                            isAudioOffloadActive -> "Widen Sound\n(will disable offload)"
                            else -> stringResource(R.string.eq_widen_sound)
                        },
                        modifier = cardModifier
                    )
                }

                if (stackInColumn) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        bassBoostCard(Modifier.fillMaxWidth())
                        virtualizerCard(Modifier.fillMaxWidth())
                    }
                } else {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        bassBoostCard(Modifier.weight(1f))
                        virtualizerCard(Modifier.weight(1f))
                    }
                }

            }
        }

        LazyColumn(
            state = lazyListState,
            modifier = modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = contentAlpha
                    translationY = contentOffset
                },
            contentPadding = PaddingValues(
                start = if (isTablet) 28.dp else 20.dp,
                end = if (isTablet) 28.dp else 20.dp,
                top = 16.dp,
                bottom = (LocalMiniPlayerPadding.current.calculateBottomPadding() + 24.dp).coerceAtLeast(120.dp)
            ),
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            if (isTablet) {
                item {
                    if (isEqualizerEnabled) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(24.dp)
                        ) {
                            presetsContent()

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(24.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(24.dp)
                                ) {
                                    audioEffectsContent(windowScreenWidthDp() < 900)
                                }
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(24.dp)
                                ) {
                                    frequencyBandsContent()
                                }
                            }
                        }
                    } else {
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.TopCenter
                        ) {
                            Column(
                                modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(24.dp)
                            ) {
                                audioEffectsContent(false)
                            }
                        }
                    }
                }
            } else {
                item {
                    AnimatedVisibility(
                        visible = isEqualizerEnabled,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically()
                    ) {
                        presetsContent()
                    }
                }

                item {
                    AnimatedVisibility(
                        visible = isEqualizerEnabled,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically()
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            frequencyBandsContent()
                            Spacer(modifier = Modifier.height(16.dp))
                        }
                    }
                }

                item {
                    audioEffectsContent(false)
                }
            }
        }

        if (showSavePresetDialog) {
            SaveCustomPresetDialog(
                onDismiss = { showSavePresetDialog = false },
                onSave = { name ->
                    val newPreset = viewModel.saveCustomEqualizerPreset(name, bandLevels)
                    selectedPreset = newPreset.name
                    viewModel.appSettings.setEqualizerPreset(newPreset.name)
                    viewModel.appSettings.setEqualizerBandLevels(newPreset.bands.joinToString(","))
                    viewModel.applyEqualizerPreset(newPreset.name, newPreset.bands)
                    showSavePresetDialog = false
                    presetToScrollTo = newPreset.name
                    Toast.makeText(
                        context,
                        context.getString(R.string.eq_preset_saved_success, name),
                        Toast.LENGTH_SHORT
                    ).show()
                },
                bandLevels = bandLevels,
                existingPresetNames = displayPresets.map { it.name }
            )
        }

        if (showReorderSheet) {
            EqualizerPresetOrderBottomSheet(
                onDismiss = { showReorderSheet = false },
                musicViewModel = viewModel
            )
        }

        if (showAutoEQSelector) {
            AutoEQPresetPickerBottomSheet(
                currentProfileName = currentAutoEQProfile,
                onDismissRequest = { showAutoEQSelector = false },
                onProfileSelected = { profile: AutoEQProfile ->
                    viewModel.applyAutoEQProfile(profile)
                    if (profile.name.isNotBlank() && !profile.name.equals("None", ignoreCase = true)) {
                        viewModel.pinAutoEQProfile(profile.name)
                        presetToScrollTo = "AutoEQ: ${profile.name}"
                    }
                    showAutoEQSelector = false
                }
            )
        }

        if (showDeviceConfigSheet) {
            DeviceConfigurationBottomSheet(
                onDismiss = { showDeviceConfigSheet = false },
                musicViewModel = viewModel
            )
        }
    }
}

private enum class FrequencyResponseMode(val label: String) {
    MAGNITUDE("Magnitude"),
    PHASE("Phase"),
    GROUP_DELAY("Group delay")
}

@Composable
private fun FrequencyResponseCurve(
    modifier: Modifier = Modifier,
    nodeFrequenciesHz: List<Double>,
    nodeGainsDb: List<Double>,
    responseKey: Any,
    responseAt: (Double) -> Double,
    phaseAt: (Double) -> Double,
    groupDelayAt: (Double) -> Double
) {
    var mode by rememberSaveable { mutableStateOf(FrequencyResponseMode.MAGNITUDE.name) }
    val selectedMode = FrequencyResponseMode.valueOf(mode)
    val frequencies = remember { DoubleArray(121) { index -> 20.0 * Math.pow(1000.0, index / 120.0) } }
    val response = remember(responseKey, selectedMode) {
        frequencies.map { frequency ->
            val value = when (selectedMode) {
                FrequencyResponseMode.MAGNITUDE -> responseAt(frequency)
                FrequencyResponseMode.PHASE -> phaseAt(frequency)
                FrequencyResponseMode.GROUP_DELAY -> groupDelayAt(frequency)
            }
            value.takeIf { it.isFinite() }?.toFloat() ?: 0f
        }
    }
    val nodes = remember(nodeFrequenciesHz, nodeGainsDb, selectedMode) {
        if (selectedMode != FrequencyResponseMode.MAGNITUDE) emptyList()
        else nodeFrequenciesHz.zip(nodeGainsDb).filter { (frequency, gain) ->
            frequency.isFinite() && gain.isFinite() && frequency in 20.0..20_000.0
        }
    }
    val lineColor = MaterialTheme.colorScheme.primary
    val axisColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.48f)
    val surfaceColor = MaterialTheme.colorScheme.surface
    Column(modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FrequencyResponseMode.entries.forEach { item ->
                TextButton(
                    onClick = { mode = item.name },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        item.label,
                        color = if (selectedMode == item) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (selectedMode == item) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            Text(
                when (selectedMode) {
                    FrequencyResponseMode.MAGNITUDE -> "dB"
                    FrequencyResponseMode.PHASE -> "°"
                    FrequencyResponseMode.GROUP_DELAY -> "samples"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Surface(
            modifier = Modifier.fillMaxWidth().height(116.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = RoundedCornerShape(16.dp)
        ) {
            Canvas(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 12.dp)) {
                val left = 2.dp.toPx()
                val right = size.width - 2.dp.toPx()
                val top = 4.dp.toPx()
                val bottom = size.height - 4.dp.toPx()
                fun xFor(frequency: Double) = left +
                    (kotlin.math.ln(frequency.coerceIn(20.0, 20_000.0) / 20.0) / kotlin.math.ln(1000.0)).toFloat() *
                    (right - left)
                val (minimum, maximum) = when (selectedMode) {
                    FrequencyResponseMode.MAGNITUDE -> -18f to 18f
                    FrequencyResponseMode.PHASE -> -180f to 180f
                    FrequencyResponseMode.GROUP_DELAY -> {
                        val limit = response.maxOfOrNull { kotlin.math.abs(it) }?.coerceAtLeast(1f)?.coerceAtMost(200f) ?: 1f
                        -limit to limit
                    }
                }
                fun yFor(value: Float) = bottom -
                    ((value.coerceIn(minimum, maximum) - minimum) / (maximum - minimum)) * (bottom - top)
                val zeroY = yFor(0f)
                drawLine(
                    axisColor, Offset(left, zeroY), Offset(right, zeroY), 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
                )
                val curve = Path()
                response.forEachIndexed { index, value ->
                    val point = Offset(left + (right - left) * index / (response.size - 1), yFor(value))
                    if (index == 0) curve.moveTo(point.x, point.y) else curve.lineTo(point.x, point.y)
                }
                if (selectedMode == FrequencyResponseMode.MAGNITUDE) {
                    val fill = Path().apply { addPath(curve); lineTo(right, zeroY); lineTo(left, zeroY); close() }
                    drawPath(
                        fill,
                        Brush.verticalGradient(
                            listOf(lineColor.copy(alpha = 0.24f), lineColor.copy(alpha = 0.015f)),
                            top, bottom
                        )
                    )
                }
                drawPath(curve, lineColor, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
                nodes.forEach { (frequency, gain) ->
                    val point = Offset(xFor(frequency), yFor(gain.toFloat()))
                    drawCircle(surfaceColor, 4.dp.toPx(), point)
                    drawCircle(lineColor, 2.7.dp.toPx(), point)
                }
            }
        }
    }
}

@Composable
private fun FinalDspTelemetryPanel() {
    var snapshot by remember { mutableStateOf(
        chromahub.rhythm.app.infrastructure.audio.peq.RhythmParametricEqAudioProcessor.telemetrySnapshot()
    ) }
    LaunchedEffect(Unit) {
        while (true) {
            snapshot = chromahub.rhythm.app.infrastructure.audio.peq.RhythmParametricEqAudioProcessor.telemetrySnapshot()
            delay(300)
        }
    }
    val valueStyle = MaterialTheme.typography.titleSmall
    val labelStyle = MaterialTheme.typography.labelSmall
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.dsp_telemetry_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                Text(stringResource(if (snapshot.isProcessing) R.string.dsp_telemetry_live else R.string.dsp_telemetry_idle), style = labelStyle, color = MaterialTheme.colorScheme.primary)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TelemetryValue(stringResource(R.string.dsp_telemetry_input_rms), String.format(Locale.ROOT, "%.1f dBFS", snapshot.inputRmsDbfs), Modifier.weight(1f), valueStyle, labelStyle)
                TelemetryValue(stringResource(R.string.dsp_telemetry_output_rms), String.format(Locale.ROOT, "%.1f dBFS", snapshot.outputRmsDbfs), Modifier.weight(1f), valueStyle, labelStyle)
                TelemetryValue(stringResource(R.string.dsp_telemetry_true_peak), String.format(Locale.ROOT, "%.1f dBFS", snapshot.interpolatedPeakEstimateDbfs), Modifier.weight(1f), valueStyle, labelStyle)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TelemetryValue(stringResource(R.string.dsp_telemetry_gain_reduction), String.format(Locale.ROOT, "%.1f dB", snapshot.limiterGainReductionDb), Modifier.weight(1f), valueStyle, labelStyle)
                TelemetryValue(stringResource(R.string.dsp_telemetry_limiter_cpu), String.format(Locale.ROOT, "%.1f%%", snapshot.limiterCpuLoadPercent), Modifier.weight(1f), valueStyle, labelStyle)
                TelemetryValue(stringResource(R.string.dsp_telemetry_latency), "${snapshot.limiterLatencyFrames} samples", Modifier.weight(1f), valueStyle, labelStyle)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TelemetryValue(stringResource(R.string.dsp_telemetry_input_clips), snapshot.clippedInputSamples.toString(), Modifier.weight(1f), valueStyle, labelStyle)
                TelemetryValue(stringResource(R.string.dsp_telemetry_output_clips), snapshot.clippedOutputSamples.toString(), Modifier.weight(1f), valueStyle, labelStyle)
                TelemetryValue(stringResource(R.string.dsp_telemetry_sample_rate), if (snapshot.inputSampleRateHz > 0) String.format(Locale.ROOT, "%.1f kHz", snapshot.inputSampleRateHz / 1000.0) else "—", Modifier.weight(1f), valueStyle, labelStyle)
            }
            Text(stringResource(R.string.dsp_telemetry_cpu_note), style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun TelemetryValue(
    label: String, value: String, modifier: Modifier,
    valueStyle: androidx.compose.ui.text.TextStyle, labelStyle: androidx.compose.ui.text.TextStyle
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        Text(value, style = valueStyle, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun ManualPreampControls(
    value: Float,
    preampEnabled: Boolean,
    canEdit: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onValueChange: (Float) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.equalizer_manual_preamp_headroom), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(stringResource(R.string.equalizer_preamp_only_enabled), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) { Text(stringResource(R.string.equalizer_preamp_value, String.format(Locale.ROOT, "%+.1f", value)), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold ) }
            Spacer(Modifier.width(8.dp))
            Switch(checked = preampEnabled, onCheckedChange = onEnabledChange, enabled = canEdit)
        }
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
Slider(value = value.coerceIn(-24f, 12f), onValueChange = onValueChange, valueRange = -24f..12f, enabled = canEdit && preampEnabled)
}
    }
}

@Composable
private fun PeqFilterSliderControls(
    filter: chromahub.rhythm.app.infrastructure.audio.peq.PeqFilter,
    enabled: Boolean,
    onUpdate: (chromahub.rhythm.app.infrastructure.audio.peq.PeqFilter) -> Unit
) {
    var frequencyProgress by remember(filter.frequencyHz) {
        mutableFloatStateOf((Math.log(filter.frequencyHz.coerceIn(20.0, 20_000.0) / 20.0) / Math.log(1000.0)).toFloat().coerceIn(0f, 1f))
    }
    var gain by remember(filter.gainDb) { mutableFloatStateOf(filter.gainDb.toFloat().coerceIn(-15f, 15f)) }
    var qProgress by remember(filter.q) {
        mutableFloatStateOf((Math.log(filter.q.coerceIn(0.1, 16.0) / 0.1) / Math.log(160.0)).toFloat().coerceIn(0f, 1f))
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(stringResource(R.string.equalizer_frequency_readout, String.format(Locale.ROOT, "%.0f", 20.0 * Math.pow(1000.0, frequencyProgress.toDouble()))), style = MaterialTheme.typography.labelMedium)
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
Slider(value = frequencyProgress, onValueChange = { frequencyProgress = it; onUpdate(filter.copy(frequencyHz = 20.0 * Math.pow(1000.0, it.toDouble()))) }, valueRange = 0f..1f, enabled = enabled)
}
        Text(stringResource(R.string.equalizer_gain_readout, String.format(Locale.ROOT, "%+.1f", gain)), style = MaterialTheme.typography.labelMedium)
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
Slider(value = gain, onValueChange = { gain = it; onUpdate(filter.copy(gainDb = it.toDouble())) }, valueRange = -15f..15f, enabled = enabled && filter.type.hasGain)
}
        Text(stringResource(R.string.equalizer_q_readout, String.format(Locale.ROOT, "%.2f", 0.1 * Math.pow(160.0, qProgress.toDouble()))), style = MaterialTheme.typography.labelMedium)
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
Slider(value = qProgress, onValueChange = { qProgress = it; onUpdate(filter.copy(q = 0.1 * Math.pow(160.0, it.toDouble()))) }, valueRange = 0f..1f, enabled = enabled)
}
    }
    }
}

@Composable
private fun NumericPeqField(
    label: String,
    value: Double,
    enabled: Boolean,
    clamp: (Double) -> Double,
    modifier: Modifier = Modifier,
    onCommit: (Double) -> Unit
) {
    var draft by remember(value) { mutableStateOf(String.format(Locale.ROOT, "%.3f", value)) }
    LaunchedEffect(value) { draft = String.format(Locale.ROOT, "%.3f", value) }
    var hadFocus by remember { mutableStateOf(false) }
    fun commit() {
        val parsed = draft.trim().replace(',', '.').toDoubleOrNull()
        val safe = clamp(parsed ?: value)
        draft = String.format(Locale.ROOT, "%.3f", safe)
        onCommit(safe)
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    OutlinedTextField(
        value = draft,
        onValueChange = { input -> if (input.length <= 16 && input.matches(Regex("[-+]?\\d*\\.?\\d*"))) draft = input },
        label = { Text(label, maxLines = 1) },
        singleLine = true,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (hadFocus) commit() }),
        modifier = modifier.onFocusChanged {
            if (it.isFocused) hadFocus = true
            else if (hadFocus) { hadFocus = false; commit() }
        }
    )
    }
}

@Composable
private fun PeqFilterTypePicker(
    selected: chromahub.rhythm.app.infrastructure.audio.peq.PeqFilterType,
    enabled: Boolean,
    onSelected: (chromahub.rhythm.app.infrastructure.audio.peq.PeqFilterType) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(enabled = enabled, onClick = { expanded = true }) {
            Text(selected.name.replace('_', ' '))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            chromahub.rhythm.app.infrastructure.audio.peq.PeqFilterType.entries.forEach { type ->
                DropdownMenuItem(
                    text = { Text(type.name.replace('_', ' ')) },
                    onClick = { expanded = false; onSelected(type) }
                )
            }
        }
    }
}

@Composable
private fun ExpressiveEffectCard(
    title: String,
    icon: MaterialSymbolIcon,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    isEnabled: Boolean,
    isAvailable: Boolean,
    activeColor: Color,
    activeContainerColor: Color,
    onActiveContainerColor: Color,
    onValueChange: (Float) -> Unit,
    onEnabledChange: (Boolean) -> Unit,
    statusText: String,
    modifier: Modifier = Modifier
) {
    val containerColor by animateColorAsState(
        targetValue = if (isEnabled) activeContainerColor else MaterialTheme.colorScheme.surfaceContainer,
        label = "containerColor"
    )
    val contentColor by animateColorAsState(
        targetValue = if (isEnabled) onActiveContainerColor else MaterialTheme.colorScheme.onSurfaceVariant,
        label = "contentColor"
    )

    Surface(
        modifier = modifier,
        color = containerColor,
        shape = RoundedCornerShape(32.dp),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(24.dp)
                )
                TunerAnimatedSwitch(
                    checked = isEnabled,
                    onCheckedChange = onEnabledChange,
                    enabled = isAvailable,
                    modifier = Modifier.scale(0.85f)
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(110.dp)
            ) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
ArcProgressSlider(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier.fillMaxSize(),
                    enabled = isEnabled,
                    valueRange = valueRange,
                    activeTrackColor = if (isEnabled) activeColor else MaterialTheme.colorScheme.outlineVariant,
                    inactiveTrackColor = if (isEnabled) activeColor.copy(alpha = 0.2f) else MaterialTheme.colorScheme.surfaceContainerHighest,
                    thumbColor = if (isEnabled) activeColor else MaterialTheme.colorScheme.outline,
                    waveAmplitude = 2.dp
                )
}

                val percentage = ((value - valueRange.start) / (valueRange.endInclusive - valueRange.start) * 100).toInt()
                Text(
                    text = "$percentage%",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = contentColor
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = contentColor,
                fontWeight = FontWeight.Bold
            )

            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                color = contentColor.copy(alpha = 0.8f),
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
internal fun getLocalizedPresetName(name: String): String {
    return when (name) {
        "Flat" -> stringResource(R.string.eq_preset_flat)
        "Rock" -> stringResource(R.string.eq_preset_rock)
        "Pop" -> stringResource(R.string.eq_preset_pop)
        "Jazz" -> stringResource(R.string.eq_preset_jazz)
        "Classical" -> stringResource(R.string.eq_preset_classical)
        "Electronic" -> stringResource(R.string.eq_preset_electronic)
        "Hip Hop" -> stringResource(R.string.eq_preset_hiphop)
        "Vocal" -> stringResource(R.string.eq_preset_vocal)
        "Bass Boost" -> stringResource(R.string.eq_preset_bass_boost)
        "Treble Boost" -> stringResource(R.string.eq_preset_treble_boost)
        "V-Shape" -> stringResource(R.string.eq_preset_v_shape)
        "Harman" -> stringResource(R.string.eq_preset_harman)
        "Custom" -> stringResource(R.string.eq_preset_custom)
        else -> name
    }
}