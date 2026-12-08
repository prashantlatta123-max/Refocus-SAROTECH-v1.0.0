package com.sarotech.refocus.ui.editor

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.sarotech.refocus.R
import com.sarotech.refocus.engine.*
import com.sarotech.refocus.ui.about.AboutScreen
import com.sarotech.refocus.ui.components.DynamicApertureIcon
import com.sarotech.refocus.ui.components.MechanicalApertureDial
import com.sarotech.refocus.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.min

@Composable
fun EditorScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val depthEngine = remember { DepthEngine(context) }
    val bokehRenderer = remember { BokehRenderer() }
    val enhancerEngine = remember { AiEnhancerEngine(context) }

    DisposableEffect(Unit) {
        onDispose {
            depthEngine.close()
            bokehRenderer.release()
            enhancerEngine.close()
        }
    }

    var fullBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var previewSource by remember { mutableStateOf<Bitmap?>(null) }
    var baseDepthBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var activeDepthBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var renderedBitmap by remember { mutableStateOf<Bitmap?>(null) }

    var params by remember { mutableStateOf(RefocusParams()) }
    var selectedTab by remember { mutableStateOf(EditorTab.APERTURE) }
    var showOriginal by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    var busyMessage by remember { mutableStateOf<String?>(null) }
    var enhanceProgress by remember { mutableFloatStateOf(0f) }

    var brushFocusMode by remember { mutableStateOf(true) }
    var brushRadiusNorm by remember { mutableFloatStateOf(0.08f) }
    var brushRevision by remember { mutableIntStateOf(0) }

    var editingForeground by remember { mutableStateOf(true) }
    var naturalTextureBlend by remember { mutableFloatStateOf(0.85f) }

    var reticleVisible by remember { mutableStateOf(false) }
    var reticlePos by remember { mutableStateOf(Offset(0.5f, 0.5f)) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(previewSource, activeDepthBitmap, params, brushRevision) {
        val src = previewSource ?: return@LaunchedEffect
        val dep = activeDepthBitmap ?: return@LaunchedEffect
        renderedBitmap = bokehRenderer.render(src, dep, params)
    }

    LaunchedEffect(reticlePos, reticleVisible) {
        if (reticleVisible) {
            delay(850)
            reticleVisible = false
        }
    }

    fun mapTouchToImageUv(touch: Offset, imgW: Int, imgH: Int, box: IntSize): Offset? {
        if (box.width <= 0 || box.height <= 0 || imgW <= 0 || imgH <= 0) return null
        val scale = min(box.width.toFloat() / imgW, box.height.toFloat() / imgH)
        val drawnW = imgW * scale
        val drawnH = imgH * scale
        val left = (box.width - drawnW) / 2f
        val top = (box.height - drawnH) / 2f
        val u = (touch.x - left) / drawnW
        val v = (touch.y - top) / drawnH
        if (u < 0f || u > 1f || v < 0f || v > 1f) return null
        return Offset(u, v)
    }

    fun loadBitmapIntoEditor(bmp: Bitmap) {
        scope.launch {
            busyMessage = "Analyzing depth..."
            fullBitmap = bmp
            val maxPrev = 1280f
            val scale = min(1f, maxPrev / maxOf(bmp.width, bmp.height).coerceAtLeast(1))
            val prev = if (scale < 1f) {
                Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
            } else bmp
            previewSource = prev

            val depth = depthEngine.estimateDepth(prev)
            baseDepthBitmap = depth
            activeDepthBitmap = depth.copy(Bitmap.Config.ARGB_8888, true)

            val cx = (depth.width * 0.5f).toInt().coerceIn(0, depth.width - 1)
            val cy = (depth.height * 0.45f).toInt().coerceIn(0, depth.height - 1)
            val centerVal = AndroidColor.red(depth.getPixel(cx, cy)) / 255f
            params = RefocusParams(focusDepth = centerVal)
            busyMessage = null
        }
    }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                busyMessage = "Loading photo..."
                val loaded = ExportPipeline.loadOrientedBitmap(context, uri)
                if (loaded != null) loadBitmapIntoEditor(loaded)
                else {
                    busyMessage = null
                    Toast.makeText(context, "Photo load nahi ho payi", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun paintDepthAt(normX: Float, normY: Float) {
        val dep = activeDepthBitmap ?: return
        val cx = normX.coerceIn(0f, 1f) * dep.width
        val cy = normY.coerceIn(0f, 1f) * dep.height
        val rad = (brushRadiusNorm * maxOf(dep.width, dep.height)).coerceAtLeast(8f)

        val targetVal = if (brushFocusMode) {
            (params.focusDepth * 255f).toInt().coerceIn(0, 255)
        } else {
            if (params.focusDepth > 0.5f) 15 else 240
        }
        val paintColor = AndroidColor.argb(145, targetVal, targetVal, targetVal)
        val transparent = AndroidColor.argb(0, targetVal, targetVal, targetVal)

        val c = AndroidCanvas(dep)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(cx, cy, rad, paintColor, transparent, Shader.TileMode.CLAMP)
        }
        c.drawCircle(cx, cy, rad, p)
        brushRevision++
    }

    val glassBorder = Brush.linearGradient(
        listOf(GoldAccent.copy(alpha = 0.25f), Color.White.copy(alpha = 0.08f))
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(PureBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // 1. TOP DSLR CONTROL BAR
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { showAbout = true }
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            ) {
                DynamicApertureIcon(fStop = params.currentFStop, modifier = Modifier.size(22.dp))
                Text(
                    text = "REFOCUS",
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (previewSource != null) {
                    SmallPillButton(
                        label = "Depth",
                        active = params.showDepthMap,
                        onClick = { params = params.copy(showDepthMap = !params.showDepthMap) }
                    )
                }
                SmallPillButton(
                    label = if (previewSource == null) "Open" else "Change",
                    active = false,
                    onClick = {
                        photoPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    }
                )
                if (fullBitmap != null) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(GoldAccent)
                            .clickable {
                                val srcFull = fullBitmap ?: return@clickable
                                val dep = activeDepthBitmap ?: return@clickable
                                scope.launch {
                                    busyMessage = "Exporting full resolution..."
                                    val finalRender = bokehRenderer.render(
                                        srcFull, dep, params.copy(showDepthMap = false)
                                    )
                                    val saved = ExportPipeline.saveToGallery(context, finalRender, losslessPng = false)
                                    finalRender.recycle()
                                    busyMessage = null
                                    Toast.makeText(
                                        context,
                                        if (saved) "Saved in Pictures/Refocus" else "Export fail ho gaya",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            painter = painterResource(R.drawable.ic_action_export),
                            contentDescription = "Export",
                            colorFilter = ColorFilter.tint(PureBlack),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }

        // 2. FULL-BLEED PHOTO CANVAS
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 8.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF09090B)),
            contentAlignment = Alignment.Center
        ) {
            val shown = if (showOriginal) previewSource else (renderedBitmap ?: previewSource)

            if (shown == null) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .border(0.8.dp, glassBorder, RoundedCornerShape(20.dp))
                        .background(GlassDark)
                        .clickable {
                            photoPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        }
                        .padding(horizontal = 28.dp, vertical = 24.dp)
                ) {
                    DynamicApertureIcon(fStop = 1.4f, modifier = Modifier.size(48.dp))
                    Spacer(Modifier.height(14.dp))
                    Text("Select a Photo", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    Spacer(Modifier.height(4.dp))
                    Text("DSLR Bokeh • Zone Grade • AI Restore", color = MutedGrey, fontSize = 12.sp)
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .onSizeChanged { canvasSize = it }
                        .pointerInput(selectedTab, activeDepthBitmap, shown.width, shown.height) {
                            if (selectedTab == EditorTab.BRUSH) {
                                detectDragGestures(
                                    onDragStart = { pos ->
                                        mapTouchToImageUv(pos, shown.width, shown.height, canvasSize)?.let { uv ->
                                            paintDepthAt(uv.x, uv.y)
                                        }
                                    },
                                    onDrag = { change, _ ->
                                        change.consume()
                                        mapTouchToImageUv(change.position, shown.width, shown.height, canvasSize)?.let { uv ->
                                            paintDepthAt(uv.x, uv.y)
                                        }
                                    }
                                )
                            } else {
                                detectTapGestures(
                                    onTap = { pos ->
                                        val dep = activeDepthBitmap ?: return@detectTapGestures
                                        val uv = mapTouchToImageUv(pos, shown.width, shown.height, canvasSize)
                                            ?: return@detectTapGestures
                                        val pxX = (uv.x * dep.width).toInt().coerceIn(0, dep.width - 1)
                                        val pxY = (uv.y * dep.height).toInt().coerceIn(0, dep.height - 1)
                                        val tappedDepth = AndroidColor.red(dep.getPixel(pxX, pxY)) / 255f
                                        params = params.copy(focusX = uv.x, focusY = uv.y, focusDepth = tappedDepth)
                                        reticlePos = pos
                                        reticleVisible = true
                                    },
                                    onPress = {
                                        val holdJob = scope.launch {
                                            delay(220)
                                            showOriginal = true
                                        }
                                        tryAwaitRelease()
                                        holdJob.cancel()
                                        showOriginal = false
                                    }
                                )
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    val alphaAnim by animateFloatAsState(
                        targetValue = if (showOriginal) 0.98f else 1f,
                        animationSpec = tween(150),
                        label = "compareAlpha"
                    )
                    Image(
                        bitmap = shown.asImageBitmap(),
                        contentDescription = "Canvas",
                        contentScale = ContentScale.Fit,
                        alpha = alphaAnim,
                        modifier = Modifier.fillMaxSize()
                    )

                    AnimatedVisibility(
                        visible = reticleVisible,
                        enter = fadeIn(tween(120)),
                        exit = fadeOut(tween(300))
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val r = 28.dp.toPx()
                            drawCircle(
                                color = GoldAccent,
                                radius = r,
                                center = reticlePos,
                                style = Stroke(width = 1.5.dp.toPx())
                            )
                            drawCircle(color = BurgundyAccent, radius = 3.dp.toPx(), center = reticlePos)
                        }
                    }

                    if (showOriginal) {
                        Text(
                            text = "ORIGINAL",
                            color = PureBlack,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 12.dp)
                                .clip(RoundedCornerShape(50))
                                .background(GoldAccent)
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            if (busyMessage != null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.65f)),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(GlassDark)
                            .border(0.6.dp, glassBorder, RoundedCornerShape(16.dp))
                            .padding(horizontal = 24.dp, vertical = 18.dp)
                    ) {
                        CircularProgressIndicator(color = GoldAccent, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
                        Spacer(Modifier.height(10.dp))
                        Text(busyMessage ?: "", color = Color.White, fontSize = 13.sp)
                        if (enhanceProgress > 0f && enhanceProgress < 1f) {
                            Spacer(Modifier.height(6.dp))
                            LinearProgressIndicator(
                                progress = { enhanceProgress },
                                color = GoldAccent,
                                trackColor = Color.White.copy(alpha = 0.15f),
                                modifier = Modifier.width(140.dp)
                            )
                        }
                    }
                }
            }
        }

        // 3. FROSTED GLASS TOOL CONTROLS PANEL
        if (previewSource != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(GlassDark)
                    .border(0.6.dp, glassBorder, RoundedCornerShape(22.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                AnimatedContent(targetState = selectedTab, label = "toolPanel") { tab ->
                    when (tab) {
                        EditorTab.APERTURE -> {
                            Column {
                                MechanicalApertureDial(
                                    selectedIndex = params.fStopIndex,
                                    onStopChanged = { params = params.copy(fStopIndex = it) }
                                )
                                CompactSlider("Highlight Bloom", params.highlightBloom, 0f..1f) {
                                    params = params.copy(highlightBloom = it)
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    BladeShape.entries.forEach { shape ->
                                        SmallPillButton(
                                            label = shape.label,
                                            active = params.bladeShape == shape,
                                            onClick = { params = params.copy(bladeShape = shape) }
                                        )
                                    }
                                    SmallPillButton(
                                        label = "FG Blur",
                                        active = params.foregroundBlur,
                                        onClick = { params = params.copy(foregroundBlur = !params.foregroundBlur) }
                                    )
                                }
                            }
                        }

                        EditorTab.LENS -> {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    LensProfile.entries.forEach { lens ->
                                        val active = params.lensProfile == lens
                                        Column(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(if (active) GoldAccent.copy(alpha = 0.16f) else Color(0xFF1A1A20))
                                                .border(
                                                    0.8.dp,
                                                    if (active) GoldAccent else Color.White.copy(alpha = 0.08f),
                                                    RoundedCornerShape(14.dp)
                                                )
                                                .clickable { params = params.copy(lensProfile = lens) }
                                                .padding(horizontal = 14.dp, vertical = 10.dp)
                                        ) {
                                            Text(
                                                lens.label,
                                                color = if (active) GoldAccent else Color.White,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            Text(lens.subtitle, color = MutedGrey, fontSize = 10.sp)
                                        }
                                    }
                                }
                                CompactSlider("Cat's Eye Edge", params.catsEye, 0f..1f) {
                                    params = params.copy(catsEye = it)
                                }
                            }
                        }

                        EditorTab.BRUSH -> {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        SmallPillButton("Focus Brush", brushFocusMode) { brushFocusMode = true }
                                        SmallPillButton("Blur Brush", !brushFocusMode) { brushFocusMode = false }
                                    }
                                    SmallPillButton("Reset", false) {
                                        baseDepthBitmap?.let {
                                            activeDepthBitmap = it.copy(Bitmap.Config.ARGB_8888, true)
                                            brushRevision++
                                        }
                                    }
                                }
                                CompactSlider("Brush Size", brushRadiusNorm, 0.03f..0.22f) {
                                    brushRadiusNorm = it
                                }
                                Text(
                                    "Photo par finger drag karke focus/blur edges clean karo",
                                    color = MutedGrey,
                                    fontSize = 11.sp
                                )
                            }
                        }

                        EditorTab.ZONE -> {
                            val current = if (editingForeground) params.fgGrade else params.bgGrade
                            fun updateGrade(g: GradeParams) {
                                params = if (editingForeground) params.copy(fgGrade = g) else params.copy(bgGrade = g)
                            }
                            Column {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    SmallPillButton("Subject (FG)", editingForeground) { editingForeground = true }
                                    SmallPillButton("Background (BG)", !editingForeground) { editingForeground = false }
                                }
                                Spacer(Modifier.height(4.dp))
                                CompactSlider("Exposure", current.exposure, -1f..1f) { updateGrade(current.copy(exposure = it)) }
                                CompactSlider("Contrast", current.contrast, -0.5f..0.5f) { updateGrade(current.copy(contrast = it)) }
                                CompactSlider("Warmth", current.warmth, -0.5f..0.5f) { updateGrade(current.copy(warmth = it)) }
                                CompactSlider("Saturation", current.saturation, -0.5f..0.5f) { updateGrade(current.copy(saturation = it)) }
                            }
                        }

                        EditorTab.FILM -> {
                            Column {
                                CompactSlider("35mm Film Grain", params.filmGrain, 0f..1f) { params = params.copy(filmGrain = it) }
                                CompactSlider("Optical Vignette", params.vignette, 0f..1f) { params = params.copy(vignette = it) }
                                CompactSlider("Soft Halation", params.halation, 0f..1f) { params = params.copy(halation = it) }
                                CompactSlider("Subject Clarity", params.clarity, 0f..1f) { params = params.copy(clarity = it) }
                            }
                        }

                        EditorTab.ENHANCE -> {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    EnhanceMode.entries.forEach { mode ->
                                        SmallPillButton(
                                            label = mode.label,
                                            active = false,
                                            onClick = {
                                                val target = fullBitmap ?: return@SmallPillButton
                                                scope.launch {
                                                    busyMessage = "${mode.label} chal raha hai..."
                                                    enhanceProgress = 0.05f
                                                    val improved = enhancerEngine.enhance(
                                                        input = target,
                                                        mode = mode,
                                                        naturalBlendAlpha = naturalTextureBlend
                                                    ) { p -> enhanceProgress = p }
                                                    enhanceProgress = 0f
                                                    loadBitmapIntoEditor(improved)
                                                    Toast.makeText(context, "Photo enhanced!", Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        )
                                    }
                                }
                                CompactSlider("Natural Blend", naturalTextureBlend, 0.35f..1f) {
                                    naturalTextureBlend = it
                                }
                            }
                        }
                    }
                }
            }

            // 4. BOTTOM ICON STRIP
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                EditorTab.entries.forEach { tab ->
                    val isSelected = tab == selectedTab
                    val tint = if (isSelected) GoldAccent else MutedGrey
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { selectedTab = tab }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        if (tab == EditorTab.APERTURE) {
                            DynamicApertureIcon(fStop = params.currentFStop, tint = tint, modifier = Modifier.size(21.dp))
                        } else {
                            val iconRes = when (tab) {
                                EditorTab.LENS -> R.drawable.ic_tool_lens
                                EditorTab.BRUSH -> R.drawable.ic_tool_depth_brush
                                EditorTab.ZONE -> R.drawable.ic_tool_zone
                                EditorTab.FILM -> R.drawable.ic_tool_film
                                EditorTab.ENHANCE -> R.drawable.ic_tool_ai_enhance
                                EditorTab.APERTURE -> R.drawable.ic_tool_lens
                            }
                            Image(
                                painter = painterResource(iconRes),
                                contentDescription = tab.title,
                                colorFilter = ColorFilter.tint(tint),
                                modifier = Modifier.size(21.dp)
                            )
                        }
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = tab.title,
                            color = tint,
                            fontSize = 10.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }
        }
    }

    if (showAbout) {
        Dialog(onDismissRequest = { showAbout = false }) {
            AboutScreen(versionName = "1.0.0", onDismiss = { showAbout = false })
        }
    }
}

@Composable
private fun SmallPillButton(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (active) GoldAccent else Color(0xFF1B1B20))
            .border(
                0.6.dp,
                if (active) GoldAccent else Color.White.copy(alpha = 0.12f),
                RoundedCornerShape(50)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            color = if (active) PureBlack else Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun CompactSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = Color(0xFFC8C8D0), fontSize = 11.sp, modifier = Modifier.width(108.dp))
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = GoldAccent,
                activeTrackColor = GoldAccent,
                inactiveTrackColor = Color.White.copy(alpha = 0.14f)
            ),
            modifier = Modifier
                .weight(1f)
                .height(30.dp)
        )
    }
}
