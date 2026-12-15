package dev.glass.launcher.recents

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.compose.runtime.key
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Kendi son kullanılanlar ekranımız (Honor / MagicOS 11 son kullanılanlar ekranından ölçülerek):
 * - kart = uygulamanın son görüntüsü, ekranın %68'i, köşe ≈ 27 dp; kart merkezi ekranın %48'inde;
 * - iOS gibi DESTE: en son kullanılan en sağda ve en önde; ortadaki kartın solundakiler sıkışıp altına girer
 *   (ilk kart ekranın %13'ü kadar görünür, sonrakiler giderek daha az), sağdakiler ekranın %40'ı aralıkla yayılır;
 *   arkadakiler %2 küçük ve hafif koyu;
 * - kartın 26 dp üstünde: uygulama simgesi + adı;
 * - altta ortada yarı saydam gri yuvarlak çöp kutusu (hepsini kapatır);
 * - kart yukarı atılınca uygulama kapanır; karta dokununca uygulama kaldığı yerden açılır; boşluğa dokununca kapanır.
 * Görev listesi, görüntüler, açma ve kapatma Shizuku ile (bkz. RecentTasks).
 */
@Composable
fun RecentsScreen(
    onClose: () -> Unit,
    onLaunched: () -> Unit = onClose,
    /** Ayrı pencerede (alttan kaydırma): kartlar daha hızlı gelir, uygulama açılınca pencere hemen kapanır. */
    standalone: Boolean = false,
    /** Uygulama açıldı, pencere kapanmak üzere: hiçbir şey çizme (kapanırken uygulamanın üstünde küçülen kart kalmasın). */
    onHide: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val tasks = remember { mutableStateListOf<RecentTask>() }
    val shots = remember { mutableStateMapOf<Int, Bitmap?>() }
    val icons = remember { mutableStateMapOf<String, androidx.compose.ui.graphics.ImageBitmap>().apply { putAll(RecentTasks.cachedIcons) } }
    var loaded by remember { mutableStateOf(false) }
    // Deste konumu: 0 = en son kullanılan kart ortada; 1 = bir önceki ortada …
    // Ayrı pencere: telefonun kendi son kullanılanlar ekranı (aynı düzen) bir an önce zaten göründü; kartlar ilk karede
    // yerinde ve tam görünür çizilir, böylece geçiş fark edilmez (önceden sağdan solarak geliyor, çift görüntü oluyordu).
    val pos = remember { Animatable(if (standalone) 0f else -0.55f) }
    // Açılış: kartlar sağdan kayarak gelir.
    val enter = remember { Animatable(if (standalone) 1f else 0f) }
    var launching by remember { mutableStateOf(-1) }
    val launchAnim = remember { Animatable(0f) }

    // Önbellekten hemen doldur (kartlar ilk karede görüntülü), sonra arka planda tazele.
    remember {
        val c = RecentTasks.cachedList
        tasks.addAll(c)
        c.forEach { t -> RecentTasks.cachedShots[t.taskId]?.let { shots[t.taskId] = it } }
        if (c.isNotEmpty()) loaded = true
        0
    }
    LaunchedEffect(Unit) {
        if (!standalone) {
            launch { enter.animateTo(1f, tween(220)) }
            launch { pos.animateTo(0f, spring(dampingRatio = 0.86f, stiffness = 300f)) }
        }
        val list = withContext(Dispatchers.IO) {
            val l = RecentTasks.list(ctx)
            l.forEach { t -> if (!icons.containsKey(t.pkg)) RecentTasks.iconOf(ctx, t.pkg)?.let { icons[t.pkg] = it } }
            l
        }
        // Liste değiştiyse güncelle (sıra korunur).
        if (list.map { it.taskId } != tasks.map { it.taskId }) { tasks.clear(); tasks.addAll(list) }
        loaded = true
        RecentTasks.cachedList = list
        withContext(Dispatchers.IO) {
            // Önce eksik olanlar düşük çözünürlükte (hızlı), sonra hepsi yüksek çözünürlükte.
            list.forEach { t -> if (shots[t.taskId] == null) RecentTasks.snapshot(t.taskId, lowRes = true)?.let { shots[t.taskId] = it } }
            list.forEach { t -> RecentTasks.snapshot(t.taskId, lowRes = false)?.let { shots[t.taskId] = it; RecentTasks.cachedShots[t.taskId] = it } }
        }
    }

    // Kapanış tek hareket: kartların sönmesi (katmanın kendi geçişi) ile arka planın netleşmesi aynı anda başlar
    // (önceden önce kartlar sönüyor, sonra bulanıklık kalkıyordu; arada boş bir an kalıyordu).
    fun close() = onClose()
    BackHandler { close() }
    val view = androidx.compose.ui.platform.LocalView.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP && launching != -1) onLaunched()
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    fun removeTask(t: RecentTask) {
        tasks.remove(t)
        shots.remove(t.taskId)
        scope.launch(Dispatchers.IO) { RecentTasks.remove(t.taskId) }
        if (tasks.isEmpty()) close()
        else scope.launch { pos.animateTo(pos.value.roundToInt().coerceIn(0, tasks.size - 1).toFloat(), spring(0.86f, 400f)) }
    }

    BoxWithConstraints(
        Modifier.fillMaxSize()
            .pointerInput(Unit) { detectTapGestures { close() } }
    ) {
        val density = LocalDensity.current
        val sw = with(density) { maxWidth.toPx() }
        val sh = with(density) { maxHeight.toPx() }
        val cw = sw * 0.684f
        val ch = sh * 0.684f
        val cardTop = sh * 0.48f - ch / 2f
        val unit = sw * 0.40f // sağa yayılma aralığı = parmağın kartı bir konum taşıması
        val n = tasks.size

        if (loaded && n == 0) {
            Text(
                "Son kullanılan uygulama yok", color = Color.White.copy(alpha = 0.8f), fontSize = 17.sp,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // Yatay kaydırma: tüm ekranda.
        val drag = Modifier.pointerInput(n) {
            val tracker = VelocityTracker()
            detectHorizontalDragGestures(
                onDragStart = { tracker.resetTracking() },
                onDragEnd = {
                    val v = tracker.calculateVelocity().x / unit
                    scope.launch {
                        // Atış: bırakılan hızla kayar, en yakın karta yaylı oturur.
                        val target = (pos.value + v * 0.28f).roundToInt().coerceIn(0, maxOf(0, n - 1)).toFloat()
                        pos.animateTo(target, spring(dampingRatio = 0.86f, stiffness = 260f), initialVelocity = v)
                    }
                },
                onDragCancel = { scope.launch { pos.animateTo(pos.value.roundToInt().coerceIn(0, maxOf(0, n - 1)).toFloat(), spring(0.86f, 300f)) } },
            ) { change, dx ->
                change.consume()
                tracker.addPosition(change.uptimeMillis, change.position)
                // Sağa sürükleme eski kartları getirir (konum artar); uçlarda lastik direnci.
                var next = pos.value + dx / unit
                val max = maxOf(0, n - 1).toFloat()
                if (next < 0f) next = pos.value + dx / unit * 0.35f
                if (next > max) next = pos.value + dx / unit * 0.35f
                scope.launch { pos.snapTo(next) }
            }
        }

        Box(Modifier.fillMaxSize().then(drag)) {
            tasks.forEachIndexed { i, t ->
                key(t.taskId) {
                    val d = i - pos.value // + = eski (sola), - = yeni (sağa)
                    // Sol: üstel sıkışma (1 kart %13, 2 kart %19,5, 3 kart %22,75 …), sağ: düz yayılma.
                    val shift = if (d >= 0f) -sw * 0.26f * (1f - 0.5f.pow(d)) else -d * unit
                    val centerLeft = (sw - cw) / 2f
                    val x = centerLeft + shift + (1f - enter.value) * sw * 0.35f
                    val depth = d.coerceIn(0f, 3f)
                    val scale = 1f - 0.02f * depth
                    val isLaunch = launching == t.taskId
                    val lk = if (isLaunch) launchAnim.value else 0f
                    val dismiss = remember(t.taskId) { Animatable(0f) }
                    val visible = x > -cw && x < sw
                    if (visible || isLaunch) Box(
                        Modifier
                            .zIndex(if (isLaunch) 1000f else -i.toFloat())
                            .offset { androidx.compose.ui.unit.IntOffset(0, 0) }
                            .graphicsLayer {
                                val full = sw / cw
                                val s = scale + (full - scale) * lk
                                translationX = x * (1f - lk) + ((sw - cw) / 2f) * lk
                                translationY = cardTop * (1f - lk) + ((sh - ch) / 2f) * lk + dismiss.value
                                scaleX = s; scaleY = s
                                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0.5f)
                                alpha = (enter.value * (1f - (-dismiss.value / sh).coerceIn(0f, 1f))).coerceIn(0f, 1f)
                            }
                    ) {
                        // Başlık: simge + ad (kartın 26 dp üstünde).
                        // Honor: başlıkta yazı yalnızca öndeki ve sağdaki kartlarda; sola sıkışan kartlarda yalnızca küçük
                        // simge görünür (yazılar üst üste biniyordu). Yazı, kart sola kayarken solarak kaybolur.
                        val textA = (1f - d.coerceAtLeast(0f) * 1.6f).coerceIn(0f, 1f) * (1f - lk)
                        Row(
                            Modifier.offset(y = (-38).dp).padding(start = 2.dp).graphicsLayer { alpha = 1f - lk },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            icons[t.pkg]?.let { Image(it, null, Modifier.size(26.dp)) } // uygulamanın kendi simge biçimi (kırpılmaz)
                            if (textA > 0.01f) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    t.label, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.width(with(density) { (cw * 0.7f).toDp() }).graphicsLayer { alpha = textA },
                                )
                            }
                        }
                        val shape = RoundedCornerShape(27.dp * (1f - lk))
                        Box(
                            Modifier
                                .size(with(density) { cw.toDp() }, with(density) { ch.toDp() })
                                .clip(shape)
                                .background(Color(0xFF2A2A2E))
                                .pointerInput(t.taskId) {
                                    // Dikey: yukarı atınca kapanır; dokunma: uygulamayı aç.
                                    val tr = VelocityTracker()
                                    detectVerticalDragGestures(
                                        onDragStart = { tr.resetTracking() },
                                        onDragEnd = {
                                            val vy = tr.calculateVelocity().y
                                            scope.launch {
                                                // Kolay kapatma: kart yüksekliğinin %15'i kadar yukarı çekmek ya da hafif bir fiske yeter.
                                                if (dismiss.value < -ch * 0.15f || vy < -650f) {
                                                    dismiss.animateTo(-sh, tween(200))
                                                    removeTask(t)
                                                } else dismiss.animateTo(0f, spring(0.7f, 400f))
                                            }
                                        },
                                        onDragCancel = { scope.launch { dismiss.animateTo(0f, spring(0.7f, 400f)) } },
                                    ) { ch2, dy ->
                                        ch2.consume()
                                        tr.addPosition(ch2.uptimeMillis, ch2.position)
                                        val next = dismiss.value + dy
                                        scope.launch { dismiss.snapTo(if (next > 0f) next * 0.25f else next) }
                                    }
                                }
                                .pointerInput(t.taskId) {
                                    detectTapGestures {
                                        // Honor gibi: hangi karta dokunulursa (arkadaki de) o uygulama doğrudan açılır.
                                        if (launching == -1) {
                                            launching = t.taskId
                                            scope.launch {
                                                launchAnim.animateTo(1f, tween(if (standalone) 200 else 260))
                                                // Sistem açılışı TAM EKRANDAN başlasın (küçükten büyüyen beyaz kart olmasın).
                                                // Ayrı pencerede animasyonsuz: uygulamanın üstünde küçülen eski kart kalıyordu.
                                                // Honor "animasyonsuz" isteği yok sayıp uygulamayı ortadaki küçük karttan büyütüyordu
                                                // (tam ekran → bir kare küçük kart → tekrar tam ekran). Tam ekrandan başlayan büyütme
                                                // görünürde hareketsizdir.
                                                val opts = runCatching {
                                                    android.app.ActivityOptions.makeScaleUpAnimation(view, 0, 0, view.width, view.height).toBundle()
                                                }.getOrNull()
                                                RecentTasks.open(t.taskId, opts)
                                                if (standalone) {
                                                    // Uygulama penceresi üste gelsin, sonra bizimki boş çizilip kapansın: hemen
                                                    // kapanınca sistem penceremizi uygulamanın üstünde küçülterek kapatıyordu
                                                    // (açılan uygulamanın üstünde küçük hayalet kart).
                                                    kotlinx.coroutines.delay(90)
                                                    onHide()
                                                    kotlinx.coroutines.delay(48)
                                                    onLaunched(); return@launch
                                                }
                                                // Katman, uygulama gerçekten öne gelince (launcher durunca) kapanır; önceden hemen
                                                // kapanıyor, uygulama çizilene kadar boş duvar kâğıdı görünüyordu. Yedek: 1,5 sn.
                                                kotlinx.coroutines.delay(1500)
                                                onLaunched()
                                            }
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            val b = shots[t.taskId]
                            if (b != null) Image(b.asImageBitmap(), t.label, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            else icons[t.pkg]?.let { Image(it, null, Modifier.size(72.dp)) }
                            // Arkadaki kartlar hafif koyu.
                            if (depth > 0.01f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.10f * depth)))
                        }
                    }
                }
            }
        }

        // Çöp kutusu: hepsini kapat.
        if (n > 0) Box(
            Modifier
                .align(Alignment.TopCenter)
                .offset(y = with(density) { (cardTop + ch).toDp() } + 52.dp)
                .size(46.dp)
                .graphicsLayer { alpha = enter.value }
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.28f))
                .clickable(remember { MutableInteractionSource() }, null) {
                    val all = tasks.toList()
                    onClose()
                    scope.launch(Dispatchers.IO) { all.forEach { RecentTasks.remove(it.taskId) } }
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size(20.dp)) {
                val w = size.width; val h = size.height; val st = w * 0.09f
                val c = Color.White
                drawLine(c, Offset(w * 0.10f, h * 0.22f), Offset(w * 0.90f, h * 0.22f), st, StrokeCap.Round)
                drawLine(c, Offset(w * 0.38f, h * 0.08f), Offset(w * 0.62f, h * 0.08f), st, StrokeCap.Round)
                val p = androidx.compose.ui.graphics.Path().apply {
                    moveTo(w * 0.2f, h * 0.30f); lineTo(w * 0.27f, h * 0.95f); lineTo(w * 0.73f, h * 0.95f); lineTo(w * 0.8f, h * 0.30f)
                }
                drawPath(p, c, style = androidx.compose.ui.graphics.drawscope.Stroke(st, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
                drawLine(c, Offset(w * 0.42f, h * 0.45f), Offset(w * 0.44f, h * 0.80f), st * 0.8f, StrokeCap.Round)
                drawLine(c, Offset(w * 0.58f, h * 0.45f), Offset(w * 0.56f, h * 0.80f), st * 0.8f, StrokeCap.Round)
            }
        }
    }
}
