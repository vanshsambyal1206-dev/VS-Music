// LaunchIntro.kt

package com.mochyy.mochymusic.ui.launch

import android.content.Context
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.PathParser
import com.mochyy.mochymusic.ui.component.BlurEffectCache
import com.mochyy.mochymusic.utils.AppIcon
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

// a cold start in order, the system splash shows the filled mark and the overlay draws the same thing in the same spot, the mark holds still while the player service, theme and home come up, then flies into home's logo, and only then does the heavy work get the main thread

/** process-wide: heavy startup work waits here until the launch intro has landed */
object LaunchGate {
    private val introDone = MutableStateFlow(false)
    private val splashGone = MutableStateFlow(false)

    /** a launch that plays the intro shows Home's skeleton first, even when its data is in already */
    @Volatile
    internal var holdHome = false

    /** a fresh launch from the launcher: the intro will play */
    fun begin() {
        holdHome = true
        splashGone.value = false
        introDone.value = false
    }

    /** no intro this time (a deep link, a recreated activity): nothing waits */
    fun skip() {
        holdHome = false
        introDone.value = true
    }

    /** the system splash has stepped aside; the app's own mark is the one on screen now */
    fun onSplashGone() {
        splashGone.value = true
    }

    internal fun finish() {
        introDone.value = true
    }

    internal suspend fun awaitSplashGone(timeoutMillis: Long) {
        withTimeoutOrNull(timeoutMillis) { splashGone.first { it } }
    }

    // suspends until the intro has landed but nevr longer than the timeout, a process started for the player service alone has no intro and shouldn't wait for one
    suspend fun awaitIntro(timeoutMillis: Long = 8_000L) {
        withTimeoutOrNull(timeoutMillis) { introDone.first { it } }
    }
}

// the flight, still then a gentle start then a long settle into the logo, scale leads the move a little so the big mark has shrunk before it crosses the screen
private const val FlightMillis = 660
private val MoveEasing = CubicBezierEasing(0.55f, 0f, 0.1f, 1f)
private val ScaleEasing = CubicBezierEasing(0.45f, 0f, 0.1f, 1f)

// the skeleton: each piece rises a little after the one above it
private const val RiseDelayMillis = 80
private const val RiseMillis = 520
private const val RiseStaggerMillis = 50
private const val RiseOrders = 4
private const val RiseTotalMillis = RiseMillis + (RiseOrders - 1) * RiseStaggerMillis
private val RiseEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
private val RiseDistance = 56.dp

// the essentials get this long then the intro plays regardless, generous because home's first real composition is the heaviest frame of the launch and must land while the mark stands still, a debug build can take a couple of seconds
private const val EssentialsTimeoutMillis = 2_500L

// the splash steps aside once the first frame is up; a launch with no splash at all moves on after this
private const val SplashTimeoutMillis = 1_500L

// blur through the middle of the morph, in the mark's own units (it scales with the mark)
private const val BlurPeak = 8f

// the anime icon bouncing out into the mark, ripple and all
private const val PreludeMillis = 1_100

// an adaptive icon on the splash: its 108dp layers drawn at 240dp, shown through a 160dp circle
private const val IconLayerSize = 240f / 288f * 235f
private const val IconCircleRadius = 80f / 288f * 235f

// the system splash draws an icon with no background at 288dp, masked to a 192dp circle
private val SplashIconSize = 288.dp
private const val SplashViewport = 235f
private const val SplashMaskRadius = 96f / 288f * SplashViewport

// ic_splash_mark and ic_mochy_mark are the same shapes; the splash one sits 58,48 further in
private val MarkOffset = Offset(58f, 48f)
private const val MarkViewportWidth = 128f
private const val MarkViewportHeight = 139f

// the splash viewport's centre: the point the flight scales around
private val Pivot = Offset(SplashViewport / 2f, SplashViewport / 2f)

// everything the marks draw, plus room for the blur, in splash units
private val ArtBounds = RectF(44f, 36f, 204f, 200f)

// the layer the blur runs on: the marks, and the anime icon's circle as it winds up
private val LayerBounds = RectF(28f, 28f, 207f, 207f)

@Stable
class LaunchIntroState internal constructor(
    val plays: Boolean,
    // the anime icon the splash showed (android 13+); null starts from the filled mark as always
    internal val icon: AppIcon? = null,
) {
    internal val prelude = Animatable(if (plays && icon != null) 0f else 1f)
    internal val flight = Animatable(if (plays) 0f else 1f)
    internal val rise = Animatable(if (plays) 0f else 1f)

    /** Home's logo in root coordinates: where the mark lands */
    internal var markBounds by mutableStateOf<Rect?>(null)

    /** the real Home (not its shell) has composed once */
    internal var homeComposed by mutableStateOf(false)

    /** the mark has reached the logo; the real logo shows from this frame on */
    internal var landed by mutableStateOf(!plays)

    /** everything has settled; the overlay and every launch modifier step out of the way */
    var done by mutableStateOf(!plays)
        internal set

    internal fun riseAt(order: Int): Float {
        val millis = rise.value * RiseTotalMillis - order * RiseStaggerMillis
        return RiseEasing.transform((millis / RiseMillis).coerceIn(0f, 1f))
    }
}

val LocalLaunchIntro = staticCompositionLocalOf<LaunchIntroState?> { null }

@Composable
fun rememberLaunchIntroState(plays: Boolean): LaunchIntroState = remember { LaunchIntroState(plays) }

// home's logo is the spot the launch mark lands on, it reports where it is and stays hidden until the flying mark gets there and then takes over in the same frame
@Composable
fun Modifier.launchMarkTarget(): Modifier {
    val state = LocalLaunchIntro.current ?: return this
    if (state.done) return this
    return this
        .onGloballyPositioned { state.markBounds = it.boundsInRoot() }
        .graphicsLayer { alpha = if (state.landed) 1f else 0f }
}

// a piece of the skeleton that rises into place during the intro, order staggers it after the pieces above, read in the draw phase only so the rise never recomposes anything
@Composable
fun Modifier.launchRise(order: Int, distance: Dp = RiseDistance): Modifier {
    val state = LocalLaunchIntro.current ?: return this
    if (state.done) return this
    return graphicsLayer {
        val e = state.riseAt(order)
        alpha = e
        translationY = (1f - e) * distance.toPx()
        // faded per draw rather than through a buffer: some of these pieces are screen-sized
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }
}

/** the real Home calls this once it has composed; the mark doesn't take off before then */
@Composable
fun ReportLaunchHomeComposed() {
    val state = LocalLaunchIntro.current ?: return
    if (state.done || state.homeComposed) return
    LaunchedEffect(state) { state.homeComposed = true }
}

// home holds its skeleton while this is true, the first home after a launch starts from bones so its content always arrives with its reveal instead of popping in under the intro
@Composable
fun rememberLaunchHold(): Boolean {
    var held by remember { mutableStateOf(LaunchGate.holdHome) }
    if (held) {
        LaunchedEffect(Unit) {
            // the intro always ends (its waits all time out), so this is only a backstop
            LaunchGate.awaitIntro(timeoutMillis = 15_000L)
            LaunchGate.holdHome = false
            held = false
        }
    }
    return held
}

/** where the mark is and how big, at one point of its flight */
private class MarkPlacement(val origin: Offset, val unit: Float)

// sits on top of the whole app for the intro, the black of the splash and the mark flying from the splash's spot into home's logo, the mark waits for the essentials before it moves
@Composable
internal fun LaunchIntroOverlay(
    state: LaunchIntroState,
    essentialsReady: Boolean,
    hold: Boolean = false,
    animationPreload: kotlinx.coroutines.Job? = null,
    // a pack's own scene, played around the mark before it flies; whether there is one is only known once the hold is over
    scene: PackOpeningState? = null,
    sceneDue: () -> Boolean = { false },
) {
    if (state.done) return
    val ready by rememberUpdatedState(essentialsReady)
    val currentHold by rememberUpdatedState(hold)
    val currentSceneDue by rememberUpdatedState(sceneDue)
    val art = remember { LaunchMarkArt() }
    val context = LocalContext.current
    // read once for the first frame: it has to match what the splash showed
    val iconArt = remember { state.icon?.let { LaunchIconArt(context, it) } }

    LaunchedEffect(state) {
        // while Who's Listening is on screen, hold the mark still instead of letting the essentials timeout fly underneath it
        if (currentHold) snapshotFlow { !currentHold }.first { it }
        val sceneReady = scene?.takeIf { currentSceneDue() }?.let { async { it.load(context, context.resources.displayMetrics.widthPixels) } }
        val shownAt = SystemClock.uptimeMillis()
        val inTime = withTimeoutOrNull(EssentialsTimeoutMillis) {
            snapshotFlow { ready && state.homeComposed && state.markBounds != null }.first { it }
        } != null
        // the system splash still covers us until the first frame is up, and flying unnder it would spend the start of the flight where nobody can see it
        LaunchGate.awaitSplashGone(SplashTimeoutMillis)
        // a slow driver must never hold the mark still indefinitely
        if (animationPreload?.isActive == true) withTimeoutOrNull(80L) { animationPreload.join() }
        Timber.tag("LaunchIntro").d(
            "take-off after %dms, essentials %s (player+theme=%b home=%b logo=%b)",
            SystemClock.uptimeMillis() - shownAt, if (inTime) "ready" else "timed out",
            ready, state.homeComposed, state.markBounds != null,
        )
        // whatever just came up draws its first (heavy) frame while the mark is still standing
        withFrameNanos { }
        withFrameNanos { }
        if (state.prelude.value < 1f) {
            state.prelude.animateTo(1f, tween(PreludeMillis, easing = LinearEasing))
        }
        // mochy's own mark first, then the pack's scene builds up around it
        if (sceneReady?.await() == true) scene?.play(context)
        val flightAt = SystemClock.uptimeMillis()
        var worstFrame = 0L
        coroutineScope {
            val watch = if (com.mochyy.mochymusic.BuildConfig.DEBUG) launch {
                var last = withFrameNanos { it }
                while (true) {
                    val now = withFrameNanos { it }
                    worstFrame = maxOf(worstFrame, (now - last) / 1_000_000L)
                    last = now
                }
            } else null
            launch { state.rise.animateTo(1f, tween(RiseTotalMillis, RiseDelayMillis, LinearEasing)) }
            state.flight.animateTo(1f, tween(FlightMillis, easing = LinearEasing))
            state.landed = true
            watch?.cancel()
        }
        Timber.tag("LaunchIntro").d(
            "landed %dms after take-off, worst frame %dms", SystemClock.uptimeMillis() - flightAt, worstFrame,
        )
        LaunchGate.finish()
        state.done = true
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // the splash's black, fading off the skeleton; it also keeps taps off the skeleton
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            // a tap means get on with it
                            if (event.changes.any { it.pressed && !it.previousPressed }) scene?.skip()
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
                .drawBehind {
                    val backdrop = 1f - smoothstep(0.18f, 0.7f, state.flight.value)
                    if (backdrop > 0f) drawRect(Color.Black.copy(alpha = backdrop))
                }
        )

        if (scene != null) PackOpeningLayers(scene, front = false, flight = { state.flight.value })

        // the anime icon's ripple, running out from under the mark as it bounces in; drawn flat, never blurred
        if (iconArt != null) {
            Spacer(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind {
                        val ripple = rippleAt(state.prelude.value) ?: return@drawBehind
                        drawCircle(
                            color = Color.White.copy(alpha = 0.32f * (1f - ripple)),
                            radius = IconCircleRadius * (0.9f + 1.3f * ripple) * SplashIconSize.toPx() / SplashViewport,
                            center = center,
                            style = Stroke(width = (7f * (1f - ripple) + 1.5f) * SplashIconSize.toPx() / SplashViewport),
                        )
                    }
            )
        }

        // fixed-size layer scaled by graphicsLayer so skia reuses one fbo instead of allocating ~50 scratch render targets across the flight
        Spacer(
            modifier = Modifier
                .layout { measurable, constraints ->
                    val windowSize = IntSize(constraints.maxWidth, constraints.maxHeight)
                    val baseUnit = SplashIconSize.toPx() / SplashViewport
                    val baseW = ceil(LayerBounds.width() * baseUnit).toInt().coerceAtLeast(1)
                    val baseH = ceil(LayerBounds.height() * baseUnit).toInt().coerceAtLeast(1)
                    val placeable = measurable.measure(Constraints.fixed(baseW, baseH))
                    layout(windowSize.width, windowSize.height) {
                        // the mark keeps its size in layout so flying across the screen only moves its layer
                        placeable.placeWithLayer(0, 0) {
                            val placement = placementAt(state, windowSize)
                            val ratio = placement.unit / baseUnit
                            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
                            translationX = placement.origin.x + LayerBounds.left * placement.unit
                            translationY = placement.origin.y + LayerBounds.top * placement.unit
                            scaleX = ratio
                            scaleY = ratio
                            val p = state.prelude.value
                            val blur = if (p < 1f) preludeLook(p).blur else BlurPeak * bell((state.flight.value - 0.04f) / 0.76f)
                            renderEffect = BlurEffectCache.element(blur * baseUnit)
                        }
                    }
                }
                .drawBehind {
                    val t = state.flight.value
                    if (state.landed) return@drawBehind
                    val baseUnit = SplashIconSize.toPx() / SplashViewport
                    val p = state.prelude.value
                    if (p < 1f && iconArt != null) {
                        val look = preludeLook(p)
                        drawIntoCanvas { canvas ->
                            val native = canvas.nativeCanvas
                            native.save()
                            native.translate(-LayerBounds.left * baseUnit, -LayerBounds.top * baseUnit)
                            native.scale(baseUnit, baseUnit)
                            iconArt.draw(native, look.iconAlpha, look.iconScale)
                            art.draw(native, look.markAlpha, 0f, look.markScale)
                            native.restore()
                        }
                        return@drawBehind
                    }
                    val fade = if (state.markBounds == null) 1f - smoothstep(0.55f, 1f, t) else 1f
                    val filledAlpha = (1f - smoothstep(0.3f, 0.78f, t)) * fade
                    val outlineAlpha = smoothstep(0.12f, 0.6f, t) * fade
                    drawIntoCanvas { canvas ->
                        val native = canvas.nativeCanvas
                        native.save()
                        native.translate(-LayerBounds.left * baseUnit, -LayerBounds.top * baseUnit)
                        native.scale(baseUnit, baseUnit)
                        art.draw(native, filledAlpha, outlineAlpha)
                        native.restore()
                    }
                }
        )

        if (scene != null) PackOpeningLayers(scene, front = true, flight = { state.flight.value })
    }
}

/** the mark's place at the flight's current point, for an overlay of [size] */
private fun Density.placementAt(state: LaunchIntroState, size: IntSize): MarkPlacement {
    val t = state.flight.value
    val splashSize = SplashIconSize.toPx()
    val startUnit = splashSize / SplashViewport
    val startOrigin = Offset(size.width / 2f - splashSize / 2f, size.height / 2f - splashSize / 2f)

    val target = state.markBounds
    val endUnit: Float
    val endOrigin: Offset
    if (target != null) {
        // the logo is an Icon: its art is fitted and centred in the logo's box
        endUnit = min(target.width / MarkViewportWidth, target.height / MarkViewportHeight)
        val artLeft = target.left + (target.width - MarkViewportWidth * endUnit) / 2f
        val artTop = target.top + (target.height - MarkViewportHeight * endUnit) / 2f
        endOrigin = Offset(artLeft, artTop) - MarkOffset * endUnit
    } else {
        // nowhere to land (Home never laid out): settle smaller where it is and fade
        endUnit = startUnit * 0.6f
        endOrigin = startOrigin + Pivot * (startUnit - endUnit)
    }

    val unit = startUnit * (endUnit / startUnit).pow(ScaleEasing.transform(t))
    val pivot = lerp(startOrigin + Pivot * startUnit, endOrigin + Pivot * endUnit, MoveEasing.transform(t))
    return MarkPlacement(origin = pivot - Pivot * unit, unit = unit)
}

/** the two marks, in the splash drawable's units, ready to draw at any scale */
private class LaunchMarkArt {
    // ic_splash_mark and ic_mochy_mark are the same filled shape, so the intro keeps one path;
    // the cross-fade now only carries the mark out of the splash icon's circle
    private val mark = path(
        "M101.36 83.3C98.95 88.12 96.63 92.95 94.23 97.77C93.44 99.35 92.63 100.91 91.86 102.44C91.27 103.04 " +
        "91.32 103.93 90.73 104.51C90.36 104.51 89.7 102.76 89.7 102.39C89.16 101.85 87.93 99.47 87.93 98.7C84.11 " +
        "91.06 80.93 83.59 77.1 75.92C77.1 74.27 74.16 74.2 73.02 74.2C67.21 74.2 61.4 74.2 55.6 74.2C55.12 74.68 " +
        "55.95 75.94 56.19 76.41C56.19 77.46 57.92 80.56 58.45 81.63C58.45 82.21 59.69 84.93 60.13 85.37C61.04 " +
        "86.28 61.19 88.84 62.14 89.8C63.48 92.48 64.56 95.16 65.88 97.82C66.11 98.28 66.19 98.82 66.42 " +
        "99.29C66.72 99.89 67.51 100.78 67.51 101.46C67.51 101.8 67.9 102.03 67.9 102.34C68.23 103.01 71.09 " +
        "108.76 70.95 109.04C70.95 109.83 72.46 112.25 72.87 113.07C72.87 113.7 74.3 116.87 74.79 117.35C74.79 " +
        "117.82 75.35 118.67 75.58 119.12C75.58 119.64 76.18 120.58 76.41 121.04C76.69 121.32 76.57 121.64 76.86 " +
        "121.93C77.3 122.37 77.41 123.34 77.69 123.9C78.14 124.79 78.55 125.7 78.97 126.55C79.19 126.99 80.52 " +
        "129.31 80.3 129.75C80.94 130.39 80.95 131.25 81.33 132.02C81.68 132.71 81.96 133.47 82.32 134.18C82.8 " +
        "134.67 84.04 137.55 84.04 138.22C85.01 139.18 85.6 141.44 86.2 142.64C86.2 143.89 87.78 145.04 87.78 " +
        "146.29C88.17 147.07 90.02 151.75 90.63 151.75C91.57 149.87 92.24 147.94 93.19 146.04C93.53 145.35 93.86 " +
        "143.95 94.37 143.43C94.87 142.43 96.34 139.96 96.34 138.9C97.49 136.6 98.38 134.33 99.44 132.21C100 " +
        "131.65 101.11 129.33 101.11 128.47C102.2 126.3 103.14 124.12 104.17 122.08C104.56 121.29 104.84 120.17 " +
        "105.44 119.57C105.44 119.03 106.07 117.96 106.43 117.6C106.43 116.81 107.13 115.9 107.46 115.24C108.02 " +
        "114.12 108.48 113 109.04 111.89C109.36 111.24 109.61 110.33 110.12 109.82C110.28 109.49 110.24 109.07 " +
        "110.56 108.74C110.56 108.35 111.19 107.38 111.4 106.97C111.85 106.07 112.26 105.14 112.73 104.21C112.88 " +
        "103.91 113.03 103.37 113.27 103.13C114.76 100.14 116.06 97.2 117.55 94.23C118.41 93.36 118.41 91.45 " +
        "119.32 90.53C119.66 90.19 121.78 85.72 121.78 85.32C121.78 84.74 123.19 82.58 123.6 82.17C125.45 80.32 " +
        "127.42 80.45 129.75 80.45C130.16 80.45 130.49 80.84 130.93 80.84C131.36 81.06 132.44 81.35 132.66 " +
        "81.78C133.13 82.02 133.65 82.28 134.03 82.66C134.46 83.09 135.14 83.08 135.56 83.5C136.07 84.53 138.69 " +
        "85.21 139.64 86.16C140.02 86.16 143.01 88.05 143.38 88.42C143.66 88.42 145.42 89.64 145.84 89.85C148.25 " +
        "91.05 150.44 93.06 152.88 94.27C153.22 94.27 154.43 95.09 154.7 95.36C155.12 95.78 162.08 100.13 162.33 " +
        "100.13C162.97 100.45 163.89 101.7 164.59 101.7C165.95 103.07 167.96 103.94 169.31 105.3C169.91 105.59 " +
        "171.57 106.96 171.87 107.56C172.51 108.2 173.57 108.69 173.99 109.53C174.72 109.9 175.29 111.64 176.06 " +
        "111.64C176.73 111.31 178.27 103.05 178.27 101.85C178.27 100.8 178.61 99.59 178.61 98.56C178.61 97.25 " +
        "178.47 96.16 178.47 94.91C178.47 94.53 178.27 94.25 178.27 93.83C178.27 93.06 177.83 92.3 177.83 " +
        "91.57C177.61 91.35 176.7 88.71 176.7 88.32C176.41 87.74 175.02 85.8 175.02 85.32C174.27 84.57 173.75 " +
        "83.56 173 82.81C172.7 82.19 171.7 81.65 171.18 81.14C170.45 80.77 169.84 80.12 169.12 79.76C166.11 78.25 " +
        "163.6 76.24 160.6 74.74C157.27 73.07 154.43 70.76 151.06 69.08C150.3 68.7 147.55 66.62 146.93 " +
        "66.62C145.98 65.67 143.79 64.66 142.6 64.06C142.27 63.73 141.64 63.62 141.41 63.18C140.4 63.18 139.71 " +
        "61.9 138.61 61.9C137.87 61.15 133.74 59.83 132.7 59.83C131.89 59.83 131.21 59.44 130.44 59.44C129.26 " +
        "59.44 128.08 59.44 126.9 59.44C117.7 59.44 109.46 66.27 105.49 74.2C105.49 74.74 104.73 76.24 104.31 " +
        "76.66C104.31 77.63 102.98 79.52 102.54 80.4C102.93 81.19 100.96 82.51 101.36 83.3ZM155.24 116.32C153.33 " +
        "117.28 151.47 117.59 149.58 118.53C148.52 119.06 146.97 119.23 146.14 120.06C144.9 120.06 141.5 121.79 " +
        "140.33 122.37C136.98 124.05 133.28 125.13 129.95 126.8C129.27 127.14 127.31 128.13 126.6 128.13C126.32 " +
        "128.13 125.15 128.71 124.83 128.87C122.88 129.84 120.7 130.56 118.68 131.57C117.27 131.57 115.57 133.49 " +
        "114.1 133.49C111 135.04 107.48 136.24 104.31 137.82C103.55 139.35 102.88 140.94 102.1 142.5C101.84 " +
        "143.02 101.23 144.88 100.77 145.1C100.46 145.71 99.39 147.45 99.39 148.11C99.02 148.86 97.87 152.07 " +
        "97.23 152.39C97.23 152.98 96.64 153.36 96.64 153.91C97.39 154.29 105.59 150.59 106.63 150.07C107.08 " +
        "149.62 107.84 149.79 108.3 149.34C109.08 149.34 110.62 148.47 111.35 148.11C111.68 147.77 114.12 146.78 " +
        "114.65 146.78C117.27 145.46 120.08 144.75 122.72 143.43C123.03 143.28 123.56 143.04 123.9 143.04C124.35 " +
        "142.81 124.84 142.35 125.37 142.35C125.86 142.35 126.18 141.86 126.65 141.86C127.17 141.34 128.32 141.47 " +
        "128.82 140.97C129.62 140.57 130.78 140.48 131.38 139.89C132.66 139.89 134.21 138.31 135.36 138.31C135.72 " +
        "138.31 135.97 137.92 136.35 137.92C136.72 137.73 137.11 137.53 137.53 137.53C138.22 137.53 139.63 136.67 " +
        "140.28 136.35C141.11 136.35 141.99 135.36 142.84 135.36C143.5 134.7 144.89 134.98 145.5 134.38C146.4 " +
        "134.38 147.25 133.59 148.2 133.59C149.19 132.61 152.68 132.61 154.21 132.61C154.84 132.61 155.32 133.05 " +
        "155.93 133.05C156.66 133.78 157.14 134.65 157.8 135.31C157.8 135.73 157.95 136.2 157.95 136.54C157.95 " +
        "139.01 156.33 141.02 154.6 142.74C154.19 142.95 153.65 143.68 153.22 143.68C152.38 144.1 151.46 144.39 " +
        "150.62 144.81C150.03 145.1 148.87 145.7 148.16 145.7C146.91 146.32 144.18 147.61 142.84 147.61C138.57 " +
        "149.75 133.94 150.61 129.7 152.73C128.85 152.73 126.53 153.63 125.77 154.01C123.76 155.02 121.54 155.44 " +
        "119.47 156.47C118.57 156.47 117.47 157.08 116.71 157.46C115.77 157.46 114.25 158.22 113.42 158.64C112.04 " +
        "159.33 110.39 159.56 108.99 160.26C108.45 160.79 107.48 160.63 106.92 161.2C106.22 161.2 104.88 161.66 " +
        "104.36 162.18C103.82 162.18 98.97 163.72 98.8 164.05C98.8 165.33 104.01 169.14 105.15 169.71C105.8 " +
        "170.36 107.94 171.07 108.3 171.77C109.38 171.77 112.68 174.28 113.56 173.84C115.79 174.96 120.51 175.51 " +
        "123.06 175.51C124.38 175.51 125.85 175.12 127.19 175.12C127.89 175.12 128.7 174.68 129.46 174.68C130.3 " +
        "174.68 131.43 173.74 132.21 173.74C132.59 173.74 132.82 173.35 133.2 173.35C133.7 173.35 134.16 172.76 " +
        "134.67 172.76C135.18 172.51 136.21 171.77 136.84 171.77C137.18 171.77 137.44 171.38 137.82 171.38C138.4 " +
        "171.09 139.45 170.4 140.09 170.4C141.3 169.79 143.39 169.41 144.32 168.48C144.88 168.19 145.56 168.12 " +
        "146.04 167.64C146.77 167.64 154.7 164.3 155.24 163.75C155.51 163.49 156.23 163.28 156.57 163.11C157.4 " +
        "163.11 159.55 161.97 160.41 161.54C161.16 161.54 162.67 160.41 163.36 160.06C167.15 158.17 172.38 153.84 " +
        "174.28 150.03C174.71 149.18 176.7 146.7 176.7 145.89C176.7 145.57 177.36 144.05 177.58 143.83C177.79 " +
        "143.62 177.74 143.15 177.88 142.89C178 142.65 178.27 142.04 178.27 141.81C178.27 141.1 178.76 140.54 " +
        "178.76 139.79C178.76 139.39 179.16 136.74 179.35 136.54C180.12 135.77 179.06 131.04 179.06 130.1C179.06 " +
        "129.22 178.75 127.09 178.17 126.5C177.95 126.29 177.98 125.72 177.83 125.42C177.45 124.67 177.11 123.48 " +
        "176.5 122.86C176.12 122.48 175.62 121.7 175.37 121.19C175.14 120.74 174.7 120.5 174.48 120.06C171.41 " +
        "116.99 167.23 115.14 162.82 115.14C161.62 115.14 160.72 115.33 159.52 115.33C159.02 115.33 158.49 115.68 " +
        "157.95 115.68C157 115.68 156.16 116.32 155.24 116.32ZM128.08 118.83C129.31 118.83 130.58 117.53 131.62 " +
        "117.01C134.16 115.74 136.43 113.62 139 112.33C140.38 111.64 143.26 110.09 144.32 109.04C145.43 108.48 " +
        "147.18 107.65 148.06 106.77C148.43 106.4 148.4 105.72 148.4 105.2C148.31 105.02 148.16 104.81 148.16 " +
        "104.61C147.76 103.81 146.72 103.76 146.14 103.18C145.51 102.87 144.69 102.52 144.17 102C143.4 101.61 " +
        "142.33 101.14 141.71 100.52C140.55 99.36 138.55 99.04 137.38 97.87C136.69 97.52 135.03 96.05 134.38 " +
        "96.05C133.8 95.76 132.06 94.81 131.62 94.37C131.3 93.74 129.57 93.45 129.01 92.9C127.32 92.9 125.62 " +
        "93.84 125.62 95.75C125.62 102.25 125.62 108.62 125.62 115.24C125.62 116.87 126.09 118.83 128.08 118.83Z"
    )
    private val mask = Path().apply { addCircle(Pivot.x, Pivot.y, SplashMaskRadius, Path.Direction.CW) }

    // the filled mark, as ic_splash_mark and ic_mochy_mark both draw it
    private val fill = paint(android.graphics.Color.WHITE) { style = Paint.Style.FILL }

    fun draw(canvas: android.graphics.Canvas, filledAlpha: Float, outlineAlpha: Float, filledScale: Float = 1f) {
        // each state is faded as a whole, so nothing shows through itself
        if (filledAlpha > 0.002f) {
            canvas.saveLayerAlpha(LayerBounds, (filledAlpha * 255f).toInt())
            canvas.scale(filledScale, filledScale, Pivot.x, Pivot.y)
            canvas.clipPath(mask)
            canvas.drawPath(mark, fill)
            canvas.restore()
        }
        if (outlineAlpha > 0.002f) {
            canvas.saveLayerAlpha(ArtBounds, (outlineAlpha * 255f).toInt())
            canvas.drawPath(mark, fill)
            canvas.restore()
        }
    }

    private fun path(data: String): Path = PathParser.createPathFromPathData(data)

    private inline fun paint(color: Int, setup: Paint.() -> Unit) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            setup()
        }
}

/** the launcher icon as the splash drew it: its background and art through a circle, in splash units */
private class LaunchIconArt(context: Context, icon: AppIcon) {
    private val fill = icon.background?.let { color -> Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = context.getColor(color) } }
    // drawn into a fixed box and scaled, so a vector renders sharp at whatever size the canvas asks
    private val art = ContextCompat.getDrawable(context, icon.foreground)?.mutate()?.apply { setBounds(0, 0, ArtBox, ArtBox) }
    private val circle = Path().apply { addCircle(Pivot.x, Pivot.y, IconCircleRadius, Path.Direction.CW) }

    fun draw(canvas: android.graphics.Canvas, alpha: Float, scale: Float) {
        if (alpha <= 0.002f) return
        canvas.saveLayerAlpha(LayerBounds, (alpha * 255f).toInt())
        canvas.scale(scale, scale, Pivot.x, Pivot.y)
        canvas.clipPath(circle)
        fill?.let { canvas.drawPath(circle, it) }
        art?.let {
            canvas.translate(Pivot.x - IconLayerSize / 2f, Pivot.y - IconLayerSize / 2f)
            canvas.scale(IconLayerSize / ArtBox, IconLayerSize / ArtBox)
            it.draw(canvas)
        }
        canvas.restore()
    }

    private companion object {
        const val ArtBox = 1024
    }
}

/** the icon and the mark at one point of the prelude, and the blur over both */
private class PreludeLook(val iconAlpha: Float, val iconScale: Float, val markAlpha: Float, val markScale: Float, val blur: Float)

// mochy winds up a little and zooms out, then the mark pops in past its size and settles while the ripple runs out
private fun preludeLook(t: Float): PreludeLook {
    val out = (t / 0.5f).coerceIn(0f, 1f)
    val pop = ((t - 0.38f) / 0.62f).coerceIn(0f, 1f)
    return PreludeLook(
        iconAlpha = 1f - smoothstep(0.55f, 1f, out),
        iconScale = 1f - 0.7f * backIn(out),
        markAlpha = smoothstep(0f, 0.25f, pop),
        markScale = 0.35f + 0.65f * springOut(pop),
        blur = BlurPeak * 1.4f * bell((t - 0.12f) / 0.5f),
    )
}

/** how far the ripple has run, 0 to 1, or null while there's none */
private fun rippleAt(t: Float): Float? = ((t - 0.5f) / 0.5f).takeIf { it in 0f..1f }

// starts by pulling back a little before it goes, the wind-up of a zoom out
private fun backIn(x: Float): Float = x * x * (2.70158f * x - 1.70158f)

// a spring let go: past 1 by about a sixth, back under, then still, landing on exactly 1
private fun springOut(x: Float): Float = (1f - exp(-6f * x) * cos(10f * x)) / (1f - exp(-6f) * cos(10f))

private fun smoothstep(from: Float, to: Float, x: Float): Float {
    val t = ((x - from) / (to - from)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** 0 at both ends, 1 in the middle, soft all the way */
private fun bell(x: Float): Float {
    if (x <= 0f || x >= 1f) return 0f
    val s = sin(PI.toFloat() * x)
    return s * s
}
