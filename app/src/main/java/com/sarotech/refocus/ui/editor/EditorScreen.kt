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

                    androidx.compose.animation.AnimatedVisibility(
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
                  