package dev.glass.launcher.ui

import androidx.compose.foundation.gestures.detectDragGestures

import androidx.compose.foundation.gestures.detectHorizontalDragGestures

import kotlinx.coroutines.launch

import androidx.compose.ui.graphics.graphicsLayer

import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.Text
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.glass.launcher.data.AppInfo
import dev.glass.launcher.data.FolderItem
import dev.glass.launcher.data.LauncherSettings
import kotlinx.coroutines.delay

/**
 * Açık klasör: ekranın ortasında cam panel, üstte düzenlenebilir ad, 3×3 sayfalar (yatay kaydırma).
 * Panel içinde sürükleyince yeniden sıralanır; panel dışına bırakılan uygulama ana ekrana taşınır.
 */
@Composable
fun FolderOverlay(
    folder: FolderItem,
    byKey: Map<String, AppInfo>,
    vm: LauncherViewModel,
    settings: LauncherSettings,
    drag: DragState,
    jiggle: State<Float>,
    edit: Boolean,
    initialPage: Int,
    onPageChanged: (Int) -> Unit,
    onRename: (String) -> Unit,
    onReorder: (String, Int) -> Unit,
    onDropOutside: (String, Offset, String?) -> Unit,
    onDragLeftPanel: () -> Unit,
    onClose: () -> Unit,
    /** Klasör kapanıyor: iOS 26 gibi küçülürken ilk sayfaya kayar. */
    closing: Boolean = false,
    /** Ana ekrandaki çoklu seçim: açıkken uygulamalara dokunmak seçer. */
    selection: SelectionState? = null,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val view = androidx.compose.ui.platform.LocalView.current

    var name by remember(folder.id) { mutableStateOf(folder.name) }
    val nameNow by rememberUpdatedState(name)
    val renameNow by rememberUpdatedState(onRename)
    val originalName = remember(folder.id) { folder.name }
    // Panel kapanırken (Geri tuşu dahil) değişen ad kaydedilir.
    DisposableEffect(folder.id) {
        onDispose {
            val n = nameNow.trim()
            if (n.isNotEmpty() && n != originalName) renameNow(n)
        }
    }

    var panelRect by remember { mutableStateOf(Rect.Zero) }

    BoxWithConstraints(
        Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onTap = { keyboard?.hide(); onClose() }) },
        contentAlignment = Alignment.Center,
    ) {
        // iOS 26 ölçüleri (402 pt genişlikte): panel ≈304×344 pt, köşe 34 pt, iç kenar 27.5 pt yan / 29 pt üst;
        // simgeler, sütun ve satır aralığı ANA EKRANLA AYNI. "Açık klasör boyutu" ayarı aralığı ölçekler.
        val hm = LocalHomeMetrics.current
        val u = hm?.pt ?: (maxWidth / 402f)
        val icon = hm?.icon ?: (u * 65f)
        val k = (settings.folderSize / 0.756f).coerceIn(0.75f, 1.3f)
        val pitch = ((hm?.pitchX ?: (u * 92f)) * k).coerceAtLeast(icon + 4.dp)
        val rowH = ((hm?.pitchY ?: (u * 98f)) * k).coerceAtLeast(icon + 24.dp)
        val sidePad = u * 27.5f
        val topPad = u * 29f
        val bottomPad = u * 15f
        // Bildirim rozetinin simgenin üstüne taşan payı (sayfa görüntüsünün içinde kalsın diye).
        val badgeRoom = u * 12f
        // Sayfaların kırpıldığı çerçevenin panel kenarından içerideki payı.
        val edgeIn = u * 6f
        // Kenardaki yumuşak kaybolma bandının genişliği.
        val fadeW = u * 14f
        // Kaydırırken solma bandı (yaklaşık bir simge genişliğinin yarısından fazlası).
        val fadeWide = u * 46f
        val panelW = (pitch * 2f + icon + sidePad * 2f).coerceAtMost(maxWidth - 16.dp)
        val panelShape = appShape((u * settings.folderCorner).coerceAtMost(panelW / 2f))
        val pages = folder.keys.chunked(9)
        val pagerState = rememberPagerState(initialPage = initialPage.coerceIn(0, maxOf(pages.size - 1, 0))) {
            maxOf(pages.size, 1)
        }
        val pageChanged by rememberUpdatedState(onPageChanged)
        LaunchedEffect(pagerState) {
            snapshotFlow { pagerState.currentPage }.collect { pageChanged(it) }
        }
        // Kapanırken sayfa değiştirilmez: klasör o anki sayfasıyla küçülür, ilk sayfaya dönüşü ana ekrandaki
        // küçük klasör yaylı kayarak yapar (iOS). Önceden küçülürken sayfalar hızla geri sarıyordu.
        // Esnek çekme (iOS lastik bandı): ekranın HERHANGİ bir yerinden çekince tek sayfalı klasörün simgeleri yana,
        // klasör (ad + panel) yukarı/aşağı direnç artarak kayar; bırakınca yaylı geri döner.
        val rubber = remember { androidx.compose.animation.core.Animatable(0f) }
        val rubberY = remember { androidx.compose.animation.core.Animatable(0f) }
        val rubberScope = androidx.compose.runtime.rememberCoroutineScope()
        val singlePage = pages.size <= 1
        // Sayfa kaydırıcısının kenarı (tek sayfalı klasörde her yön; çok sayfalıda ilk sayfadan sola, son sayfadan sağa):
        // kaydırıcının kullanamadığı parmak hareketi iOS lastik bandına çevrilir. Simgelerin üstünden çekince de
        // çalışır. Önceden burada Android'in zayıf "gerilme" efekti vardı; tek sayfada içerik neredeyse kımıldamıyordu.
        val edgeW = with(androidx.compose.ui.platform.LocalDensity.current) {
            androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp.toPx()
        }
        val edgeConn = remember(edgeW) {
            object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
                var raw = 0f
                fun band(r: Float): Float {
                    val a = kotlin.math.abs(r)
                    return kotlin.math.sign(r) * (1f - 1f / (a * 0.55f / edgeW + 1f)) * edgeW
                }
                fun unband(v: Float): Float {
                    val a = kotlin.math.abs(v).coerceAtMost(edgeW * 0.98f)
                    return kotlin.math.sign(v) * (1f / (1f - a / edgeW) - 1f) * edgeW / 0.55f
                }
                fun show() { val v = band(raw); rubberScope.launch { rubber.snapTo(v) } }

                override fun onPreScroll(available: Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): Offset {
                    if (source != androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput) return Offset.Zero
                    if (rubber.isRunning) { rubberScope.launch { rubber.stop() }; raw = unband(rubber.value) }
                    if (raw == 0f || available.x == 0f || kotlin.math.sign(available.x) == kotlin.math.sign(raw)) return Offset.Zero
                    // Esneme varken ters yöne çekmek önce esnemeyi geri alır, sonra sayfa kayar.
                    val next = raw + available.x
                    val used = if (kotlin.math.sign(next) != kotlin.math.sign(raw)) -raw else available.x
                    raw += used; show()
                    return Offset(used, 0f)
                }

                override fun onPostScroll(consumed: Offset, available: Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): Offset {
                    if (source != androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput || available.x == 0f) return Offset.Zero
                    raw += available.x; show()
                    return Offset(available.x, 0f)
                }

                override suspend fun onPreFling(available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
                    if (raw == 0f && rubber.value == 0f) return androidx.compose.ui.unit.Velocity.Zero
                    raw = 0f
                    rubberScope.launch { rubber.animateTo(0f, androidx.compose.animation.core.spring(dampingRatio = 0.62f, stiffness = 340f)) }
                    return available
                }
            }
        }

        // Sürüklenen uygulama panelden çıkıp kısa süre dışarıda kalırsa klasör kapanır (iOS davranışı).
        val outside by remember {
            derivedStateOf { drag.isDragging && panelRect != Rect.Zero && !panelRect.contains(drag.pos) }
        }
        val leftPanel by rememberUpdatedState(onDragLeftPanel)
        LaunchedEffect(outside) {
            if (outside) {
                delay(450)
                leftPanel()
            }
        }

        // Sürüklerken iOS gibi: başka bir simgenin üstünde kısa süre durunca simgeler yer açar (anında yeniden
        // sıralanır); panelin sol/sağ kenarında bekleyince önceki/sonraki sayfaya geçilir. Önceden yalnızca tam bir
        // simgenin üstüne bırakınca sıralanıyordu, kenarda sayfa geçişi hiç yoktu.
        val keysNow by rememberUpdatedState(folder.keys)
        val reorderNow by rememberUpdatedState(onReorder)
        val pageScope = androidx.compose.runtime.rememberCoroutineScope()
        val edgePx = with(androidx.compose.ui.platform.LocalDensity.current) { (u * 22f).toPx() }
        LaunchedEffect(drag.key) {
            val k = drag.key ?: return@LaunchedEffect
            if (k !in keysNow) return@LaunchedEffect
            var edgeSince = 0L
            var hoverId: String? = null
            var hoverSince = 0L
            while (drag.key == k) {
                androidx.compose.runtime.withFrameMillis { now ->
                    val p = drag.pos
                    val r = panelRect
                    if (r == Rect.Zero || !r.contains(p) || k !in keysNow) { edgeSince = 0L; hoverId = null; return@withFrameMillis }
                    val dir = when {
                        p.x < r.left + edgePx -> -1
                        p.x > r.right - edgePx -> 1
                        else -> 0
                    }
                    val target = pagerState.currentPage + dir
                    if (dir != 0 && target in 0 until pages.size) {
                        hoverId = null
                        if (edgeSince == 0L) edgeSince = now
                        else if (now - edgeSince > 550L && !pagerState.isScrollInProgress) {
                            pageScope.launch { pagerState.animateScrollToPage(target) }
                            edgeSince = now + 350L // sayfa geçerken bir sonraki geçiş için kısa bekleme
                        }
                        return@withFrameMillis
                    }
                    edgeSince = 0L
                    if (pagerState.isScrollInProgress) return@withFrameMillis
                    val hit = drag.targetsIn(DragLayer.Folder)
                        .firstOrNull { it.itemId != k && it.itemId in keysNow && it.cellRect.contains(p) }?.itemId
                    if (hit != hoverId) { hoverId = hit; hoverSince = now }
                    else if (hit != null && now - hoverSince > 180L) {
                        reorderNow(k, keysNow.indexOf(hit))
                        hoverId = null
                    }
                }
            }
        }

        fun reorderAt(key: String, pos: Offset) {
            // GÜNCEL sıra ve konumlarla (bırakma işlemi sürükleme başında kaydedilir; eski sırayla hesaplanınca
            // sürüklerken yapılan canlı sıralamayı geri alıyordu). Sürüklenen simgenin kendi (boş) yerine bırakılırsa
            // sıra olduğu gibi kalır; başka bir simgenin üstüne bırakılırsa onun yerine, boş alana bırakılırsa sona geçer.
            drag.refreshActive()
            val keys = keysNow
            if (key !in keys) return
            val hit = drag.targetsIn(DragLayer.Folder).firstOrNull { it.itemId in keys && it.cellRect.contains(pos) }?.itemId
            if (hit == key) return
            val idx = hit?.let { keys.indexOf(it) } ?: (keys.size - 1)
            if (idx != keys.indexOf(key)) reorderNow(key, idx)
        }

        // Sayfa kayarken ve esneme geri dönerken her karede TÜM ekran "değişti" sayılır (ana ekrandaki gibi): telefonun
        // kısmi yeniden çizimi, hazır görüntü olarak kayan sayfaları yarı kaymış karede bırakıyordu. Görünmezdir;
        // sayfalar yeniden çizilmez. Durduktan sonra kısa bir süre daha sürer (son kare de tam yenilensin).
        val folderMoving by remember {
            derivedStateOf { pagerState.isScrollInProgress || rubber.isRunning || rubber.value != 0f || rubberY.value != 0f }
        }
        var fullDamageTick by remember { androidx.compose.runtime.mutableIntStateOf(0) }
        LaunchedEffect(folderMoving) {
            val until = { System.nanoTime() }
            var stopAt = Long.MAX_VALUE
            while (true) {
                androidx.compose.runtime.withFrameNanos { fullDamageTick++ }
                if (!folderMoving) {
                    if (stopAt == Long.MAX_VALUE) stopAt = until() + 250_000_000L
                    if (until() > stopAt) break
                }
            }
        }
        Box(Modifier.fillMaxSize().drawBehind { if (fullDamageTick >= 0) drawRect(Color.Transparent) })

        // iOS: klasör adı panel büyüyüp yerine oturduktan sonra yavaşça belirir.
        val titleIn = remember { androidx.compose.animation.core.Animatable(0f) }
        val titleSpeed = LocalMotion.current.speed.coerceAtLeast(0.1f)
        LaunchedEffect(Unit) {
            kotlinx.coroutines.delay((240 / titleSpeed).toLong())
            titleIn.animateTo(1f, androidx.compose.animation.core.tween((220 / titleSpeed).toInt()))
        }
        // Panel ekranın TAM ortasında (üstten/alttan eşit); ad, panelin hemen üstüne yerleşir.
        Layout(content = {
        // Klasör adı panelin ÜSTÜNDE, iOS'taki gibi büyük ve kalın; dokununca düzenlenir.
        BasicTextField(
            value = name,
            onValueChange = { name = it.take(30) },
            singleLine = true,
            // Açık klasörün adı, klasörün dışındaki etiketle aynı stilde.
            // iOS 26 (iDroid ölçümü): başlık kalın, büyük (≈34 u) ve panelin sol iç kenarına yaslı (panel kenarından
            // 22 u içeride); panel yerine oturduktan sonra belirir.
            textStyle = CellLabelStyle.copy(
                fontSize = (settings.openFolderTitleSize * u.value).sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                textAlign = androidx.compose.ui.text.style.TextAlign.Start,
                letterSpacing = 0.sp,
            ).onWallpaper(),
            cursorBrush = SolidColor(ink(Color.White)),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { keyboard?.hide() }),
            modifier = Modifier.width(panelW).padding(start = u * 22f).graphicsLayer { alpha = titleIn.value },
        )
        val clearGlass = LocalGlass.current.clear
        val panelCorner = (u * settings.folderCorner).coerceAtMost(panelW / 2f)
        Box {
        // Şeffaf cam: panelin arkasındaki ana ekran görüntüsü kenarda mercek gibi bükülür (yalnızca alt katmanda).
        // Kapanırken panelle birlikte söner: önceden tam boyutta kalıp animasyon sonunda birden kayboluyor, bulanık
        // arka planın içinde bir an net bir alan gibi görünüyordu.
        // Açılışta da panelle birlikte belirir (panelin solma süresiyle aynı): önceden hemen tam görünürdü, panel
        // küçükken simgenin yanında bulanık bir leke gibi görünüyordu.
        val lensAnim = remember { androidx.compose.animation.core.Animatable(0f) }
        LaunchedEffect(closing) { lensAnim.animateTo(if (closing) 0f else 1f, androidx.compose.animation.core.tween(if (closing) 160 else 200)) }
        val lensVis by remember { derivedStateOf { lensAnim.value * lensAnim.value } }
        if (clearGlass) BlurBackdrop(panelCorner, Modifier.matchParentSize(), rootOnly = true, shape = panelShape, alpha = { lensVis })
        // Açık tonlu buzlu cam: ince beyaz dolgu + parlak ince kenar. İçerikten AYRI katmanda (arkada) çizilir: önceden
        // sayfalar camın yumuşak kenarlı kırpma katmanının içindeydi; sayfa kaydırırken bu panel boyu katman her
        // karede baştan çiziliyordu. Şimdi cam hazır kalır, sayfaları kaydırıcının kendi kırpması sınırlar.
        Box(Modifier.matchParentSize().lightGlass(panelShape, 0.75f, 0.35f).drawBehind { DrawCount.hit("Klasör camı") })
        Column(
            Modifier
                .width(panelW)
                .onGloballyPositioned { panelRect = it.boundsInRoot() }
                .pointerInput(Unit) { detectTapGestures { } }
                // Kayan simgeler camın kenarının biraz İÇİNDE, yuvarlak köşeyi izleyerek kaybolur (iOS gibi): önceden
                // panelin dış kenarında düz bir çizgiyle kesiliyor, kenarın üstünden dışarı taşıyor gibi görünüyordu.
                // (Yuvarlak köşeli kırpma telefonun hızlı yolunu kullanır: ek katman ya da her karede yol çizimi yok.)
                .padding(edgeIn)
                .clip(RoundedCornerShape((panelCorner - edgeIn).coerceAtLeast(0.dp)))
                // Üst boşluğun bir kısmı sayfanın içine alınır (badgeRoom): bildirim rozeti simgenin üstüne taşar,
                // sayfa hazır görüntüsünün sınırında kesiliyordu. Simgelerin yeri değişmez.
                .padding(top = topPad - badgeRoom - edgeIn, bottom = bottomPad - edgeIn),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            MeasureFrames(pagerState.isScrollInProgress, "Son kaydırma (klasör)")
            // Sayfalar panelin içinde kırpılır; çerçeve SABİT kalır, esneme yalnızca içeriği kaydırır (önceden kırpma
            // da içerikle birlikte kayıyor, tek sayfalı klasörde simgeler panelin dışına taşıyordu).
            // Kenarlarda yumuşak kaybolma (uygulama arşivindeki gibi): kayan simgeler kenara yaklaştıkça solar; keskin
            // kesik yok. Durağan sayfada simgeler bu bandın içine girmez (yan boşluk daha geniş).
            // Solma bandı sayfanın ne kadar kaydığıyla orantılı: kayarken geniş ve yumuşak, sayfa yerine oturduğu AN dar
            // (dururken simgelere dokunmaz). Önceden süreyle daralıyordu; kaydırma bitince kenardaki simgeler bir an soluk
            // kalıyordu (silik iz).
            val rubberRefPx = with(androidx.compose.ui.platform.LocalDensity.current) { (u * 40f).toPx() }
            Box(
                Modifier.fillMaxWidth().height(rowH * 3 + badgeRoom).clipToBounds()
                    .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
                    .drawWithContent {
                        drawContent()
                        val w = size.width
                        if (w <= 0f) return@drawWithContent
                        val k = maxOf(
                            kotlin.math.abs(pagerState.currentPageOffsetFraction) * 3f,
                            kotlin.math.abs(rubber.value) / rubberRefPx,
                        ).coerceIn(0f, 1f)
                        val bandDp = fadeW.value + (fadeWide.value - fadeW.value) * k
                        val f = (bandDp.dp.toPx() / w).coerceIn(0f, 0.3f)
                        drawRect(
                            Brush.horizontalGradient(0f to Color.Transparent, f to Color.Black, (1f - f) to Color.Black, 1f to Color.Transparent),
                            blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
                        )
                    }
            ) {
            // Android'in kendi kenar gerilmesi kapalı: kenardaki çekmeyi yukarıdaki iOS lastik bandı karşılar.
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.LocalOverscrollFactory provides null) {
            HorizontalPager(
                state = pagerState,
                // Tek sayfalı klasörde de sayfa kaydırma açık: kenardaki fazla hareket lastik bandına gider; simgelerin
                // üstünden çekince de çalışır, çok sayfalı klasörlerin ilk/son sayfasıyla aynı his.
                userScrollEnabled = drag.key == null,
                modifier = Modifier
                    .nestedScroll(edgeConn)
                    .fillMaxWidth()
                        .height(rowH * 3 + badgeRoom),
            ) { page ->
                val keys = pages.getOrNull(page).orEmpty()
                // Her sayfa hazır görüntü olarak kayar (ana ekran sayfaları gibi): kaydırırken simgeler, gölgeleri ve
                // camları her karede yeniden çizilmez; yalnızca düzenleme modunda (sallanma) yeniden çizilir.
                Column(
                    Modifier.fillMaxSize()
                        // Esneme sayfa İÇERİĞİNE uygulanır, kaydırıcının kendisine değil: dokunuşu algılayan düğüm kayarsa
                        // parmak altındaki hareket küçülür ve titrer.
                        .graphicsLayer {
                            compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen
                            translationX = rubber.value
                        }
                        .drawBehind { DrawCount.hit("Klasör sayfası") }
                        .padding(top = badgeRoom)
                ) {
                    keys.chunked(3).forEach { row ->
                        Row(
                            Modifier.height(rowH).padding(start = sidePad - edgeIn),
                            horizontalArrangement = Arrangement.spacedBy(pitch - icon),
                        ) {
                            row.forEach { k ->
                                val app = byKey[k]
                                if (app != null) {
                                    DraggableCell(
                                        id = k, place = CellPlace.Folder, label = app.label, showLabel = settings.showLabels,
                                        icon = icon, pitchX = pitch, cellHeight = rowH,
                                        drag = drag, layer = DragLayer.Folder, isApp = true,
                                        acceptsMerge = false, edit = edit, jiggle = jiggle,
                                        onClick = { r ->
                                            if (selection?.active == true) selection.toggle(k)
                                            else if (!edit) { vm.launchFrom(app, view, r); onClose() }
                                        },
                                        onDrop = { pos, hover ->
                                            val group = selection?.isGroupDrag(k) == true
                                            if (panelRect.contains(pos) && !group) reorderAt(k, pos)
                                            else if (!panelRect.contains(pos)) onDropOutside(k, pos, hover)
                                        },
                                        selected = if (selection?.active == true) k in selection.ids else null,
                                        hidden = selection?.isGroupDrag(drag.key) == true && k in selection.ids,
                                    ) { AppIconImage(app, vm, icon, settings.iconGlass, settings.glassStrength) }
                                }
                            }
                        }
                    }
                }
            }
            } // CompositionLocalProvider
            }

            if (pages.size > 1) {
                Row(Modifier.padding(top = 2.dp)) {
                    repeat(pages.size) { i ->
                        Box(
                            Modifier.padding(3.dp).size(7.dp).clip(CircleShape)
                                .background(if (i == pagerState.currentPage) ink(Color.White) else ink(Color(0x66FFFFFF)))
                        )
                    }
                }
            }
        }
        } // Box (panel + arka mercek alanı)
        }, modifier = Modifier
            .fillMaxSize()
            .pointerInput(singlePage) {
                // iOS lastik formülü: çekildikçe direnç artar; d = o yöndeki boyut.
                fun band(raw: Float, d: Float): Float {
                    val a = kotlin.math.abs(raw)
                    val b = (1f - 1f / (a * 0.55f / d + 1f)) * d
                    return if (raw < 0f) -b else b
                }
                var rawX = 0f
                var rawY = 0f
                fun settle() {
                    rawX = 0f; rawY = 0f
                    val spec = androidx.compose.animation.core.spring<Float>(dampingRatio = 0.62f, stiffness = 340f)
                    rubberScope.launch { rubber.animateTo(0f, spec) }
                    rubberScope.launch { rubberY.animateTo(0f, spec) }
                }
                detectDragGestures(
                    onDragStart = {
                        rubberScope.launch { rubber.stop(); rubberY.stop() }
                        // Geri dönerken yakalanırsa kaldığı yerden devam eder (ters formülle ham değere çevir).
                        fun inv(v: Float, d: Float): Float {
                            val a = kotlin.math.abs(v).coerceAtMost(d * 0.98f)
                            val r = (1f / (1f - a / d) - 1f) * d / 0.55f
                            return if (v < 0f) -r else r
                        }
                        rawX = inv(rubber.value, size.width.toFloat())
                        rawY = inv(rubberY.value, size.height.toFloat())
                    },
                    onDragEnd = { settle() },
                    onDragCancel = { settle() },
                ) { change, d ->
                    if (drag.key != null) return@detectDragGestures
                    change.consume()
                    // Açık klasörde yalnızca yana esner (yukarı/aşağı esneme yok).
                    if (!singlePage) return@detectDragGestures
                    rawX += d.x
                    val x = band(rawX, size.width.toFloat())
                    rubberScope.launch { rubber.snapTo(x) }
                }
            }
        ) { ms, c ->
            val loose = c.copy(minWidth = 0, minHeight = 0)
            val title = ms[0].measure(loose)
            val panel = ms[1].measure(loose)
            // iOS ölçümü: başlığın taban çizgisi panelin üst kenarından ≈36 u yukarıda.
            val gap = (u * 28f).roundToPx()
            layout(c.maxWidth, c.maxHeight) {
                val px = (c.maxWidth - panel.width) / 2
                val py = (c.maxHeight - panel.height) / 2
                panel.place(px, py)
                val above = py - gap - title.height
                if (c.maxWidth > c.maxHeight && above < (u * 40f).roundToPx()) {
                    // Yatay: panelin üstünde yer yok (ad durum çubuğuna giriyordu). Ad, panelin solundaki boşluğun
                    // ortasına, ilk simge satırı hizasına yerleşir (alan ortalı yazıyla panel genişliğinde).
                    title.place(px / 2 - title.width / 2, py + (u * 40f).roundToPx())
                } else {
                    title.place(px, above.coerceAtLeast(0))
                }
            }
        }
    }
}
