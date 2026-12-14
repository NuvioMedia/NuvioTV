package com.nuvio.tv.ev.live

import android.os.Bundle
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import com.nuvio.tv.ev.isTelevision
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.nuvio.tv.ev.EvColors
import com.nuvio.tv.ev.EvFocusCard
import com.nuvio.tv.ev.EvText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val CAT_FAV = "__fav"
private const val CAT_RECENT = "__recent"
private const val CAT_ALL = "__all"

class LiveTvActivity : ComponentActivity() {

    private val probeTick = mutableIntStateOf(0)
    private val measuringName = mutableStateOf<String?>(null)
    private val statusNote = mutableStateOf<String?>(null)
    /** Channel cards on screen right now; the background loop keeps their previews and numbers fresh. */
    @Volatile private var windowGroups: List<ChannelGroup> = emptyList()
    @Volatile private var lastInteraction = System.currentTimeMillis()

    private fun touch() { lastInteraction = System.currentTimeMillis() }

    override fun onUserInteraction() {
        super.onUserInteraction()
        touch()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Allows configuring the account over ADB: am start ... --es server .. --es username .. --es password ..
        val s = intent.getStringExtra("server"); val u = intent.getStringExtra("username"); val p = intent.getStringExtra("password")
        if (!s.isNullOrBlank() && !u.isNullOrBlank() && !p.isNullOrBlank()) {
            XtreamStore.save(this, XtreamAccount(s, u, p))
            LiveSession.groups = emptyList()
        }
        setContent { LiveRoot() }
        startBackgroundMeasuring()
    }

    /**
     * While this screen is in front (nothing playing), measure unmeasured links one at a time.
     * Stops as soon as a channel is opened: many accounts allow only one connection.
     */
    private fun startBackgroundMeasuring() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                delay(1_500)
                val ctx = this@LiveTvActivity
                val cache = ProbeCache(ctx)
                var refreshTurn = false
                while (isActive) {
                    val acc = LiveSession.account
                    if (acc == null || LiveSession.allChannels.isEmpty()) { delay(1_500); continue }
                    // Phones: never pull streams just for previews over mobile data.
                    val metered = getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered == true
                    if (metered) {
                        measuringName.value = null
                        statusNote.value = "Mobil veride ölçüm ve önizleme duraklatıldı"
                        delay(5_000); continue
                    }
                    statusNote.value = null
                    // After 10 minutes without a key press, stop refreshing (no need to pull streams all night).
                    val idle = System.currentTimeMillis() - lastInteraction > 10 * 60_000L
                    val window = windowGroups
                    val now = System.currentTimeMillis()

                    // 1) Every card on screen gets a first picture + measurement (its best-guess link).
                    var job: Pair<ChannelGroup, LiveStream>? = window.firstNotNullOfOrNull { g ->
                        if (Thumbs.forGroup(ctx, g, null) != null) return@firstNotNullOfOrNull null
                        LiveSession.candidates(ctx, g).firstOrNull { cache.get(it.stream.streamId) == null }?.let { g to it.stream }
                    }
                    var refresh = false
                    if (job == null && !idle) {
                        // 2) Then alternate: rank the remaining links, and refresh the oldest preview.
                        val unmeasured = (window + LiveSession.favorites(ctx).mapNotNull { k -> LiveSession.allChannels.firstOrNull { it.key == k } })
                            .asSequence()
                            .flatMap { g -> g.variants.asSequence().map { g to it } }
                            .firstOrNull { (_, v) -> cache.get(v.streamId) == null }
                        val stale = window.mapNotNull { g ->
                            val best = LiveSession.candidates(ctx, g).firstOrNull { it.probe?.ok == true } ?: return@mapNotNull null
                            val age = now - (Thumbs.forGroup(ctx, g, best.stream.streamId)?.lastModified() ?: 0L)
                            Triple(g, best.stream, age)
                        }.filter { it.third > 12_000 }.maxByOrNull { it.third }
                        if (refreshTurn && stale != null || unmeasured == null) {
                            if (stale != null) { job = stale.first to stale.second; refresh = true }
                        } else {
                            job = unmeasured
                        }
                        refreshTurn = !refreshTurn
                    }
                    val current = job
                    if (current == null) { measuringName.value = null; delay(if (idle) 5_000 else 1_500); continue }
                    val (g, v) = current
                    measuringName.value = g.displayName
                    val r = withContext(Dispatchers.IO) {
                        StreamProber.probe(
                            acc.liveUrl(v.streamId), cacheDir,
                            thumb = Thumbs.file(ctx, v.streamId),
                            maxMs = 2_000L
                        )
                    }
                    cache.put(v.streamId, r)
                    probeTick.intValue++
                    delay(500) // let the provider close the previous connection (single-connection accounts)
                }
            }
        }
    }

    @Composable
    private fun LiveRoot() {
        var account by remember { mutableStateOf(XtreamStore.load(this)) }
        var loading by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        var reloadKey by remember { mutableIntStateOf(0) }

        Box(Modifier.fillMaxSize().background(EvColors.Background)) {
            val acc = account
            if (acc == null) {
                SetupScreen(initialError = error) { newAcc ->
                    XtreamStore.save(this@LiveTvActivity, newAcc)
                    error = null
                    account = XtreamStore.load(this@LiveTvActivity)
                }
                return@Box
            }
            LaunchedEffect(acc, reloadKey) {
                if (LiveSession.account == acc && LiveSession.groups.isNotEmpty() && reloadKey == 0) return@LaunchedEffect
                loading = true; error = null
                try {
                    withContext(Dispatchers.IO) {
                        val client = XtreamClient(acc, cacheDir)
                        if (reloadKey > 0) client.clearCache()
                        val cats = client.categories()
                        val streams = client.streams()
                        LiveSession.account = acc
                        LiveSession.categories = cats
                        val grouped = ChannelGrouper.group(streams)
                        LiveSession.groups = grouped
                        val (all, secs) = ChannelDirectory.build(cats, grouped)
                        LiveSession.setDirectory(all, secs)
                    }
                } catch (e: Exception) {
                    error = e.message ?: e.javaClass.simpleName
                } finally {
                    loading = false
                }
            }
            when {
                loading -> Center("Kanallar yükleniyor…")
                error != null && LiveSession.groups.isEmpty() -> ErrorScreen(
                    error!!,
                    onRetry = { reloadKey++ },
                    onChangeAccount = { XtreamStore.clear(this@LiveTvActivity); account = null }
                )
                else -> BrowseScreen(
                    onReload = { reloadKey++ },
                    onChangeAccount = { XtreamStore.clear(this@LiveTvActivity); LiveSession.groups = emptyList(); account = null }
                )
            }
        }
    }

    @Composable
    private fun Center(text: String) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { EvText(text, size = 24) }
    }

    @Composable
    private fun ErrorScreen(message: String, onRetry: () -> Unit, onChangeAccount: () -> Unit) {
        val focus = remember { FocusRequester() }
        Column(Modifier.fillMaxSize().padding(64.dp), verticalArrangement = Arrangement.Center) {
            EvText("Kanallar alınamadı", size = 30, bold = true)
            Spacer(Modifier.height(8.dp))
            EvText(message, size = 18, color = EvColors.TextDim, maxLines = 4)
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                EvFocusCard(Modifier.focusRequester(focus), onClick = onRetry) { EvText("Tekrar dene", size = 20) }
                EvFocusCard(onClick = onChangeAccount) { EvText("Hesabı değiştir", size = 20) }
            }
        }
        LaunchedEffect(Unit) { delay(100); runCatching { focus.requestFocus() } }
    }

    @Composable
    private fun SetupScreen(initialError: String?, onSave: (XtreamAccount) -> Unit) {
        var server by remember { mutableStateOf("") }
        var user by remember { mutableStateOf("") }
        var pass by remember { mutableStateOf("") }
        var error by remember { mutableStateOf(initialError) }
        var checking by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        val first = remember { FocusRequester() }
        Column(Modifier.fillMaxSize().padding(horizontal = if (isTelevision()) 160.dp else 20.dp, vertical = if (isTelevision()) 64.dp else 24.dp)) {
            EvText("IPTV hesabı (Xtream Codes)", size = 32, bold = true)
            Spacer(Modifier.height(8.dp))
            EvText("Sağlayıcınızın verdiği sunucu adresi, kullanıcı adı ve şifre.", size = 18, color = EvColors.TextDim)
            Spacer(Modifier.height(24.dp))
            Field("Sunucu (ör. http://ornek.com:8080)", server, { server = it }, Modifier.focusRequester(first), KeyboardType.Uri)
            Field("Kullanıcı adı", user, { user = it })
            Field("Şifre", pass, { pass = it }, password = true)
            Spacer(Modifier.height(16.dp))
            EvFocusCard(onClick = {
                if (checking) return@EvFocusCard
                if (server.isBlank() || user.isBlank() || pass.isBlank()) { error = "Üç alanı da doldurun"; return@EvFocusCard }
                val acc = XtreamAccount(XtreamStore.normalizeServer(server), user.trim(), pass.trim())
                checking = true; error = null
                scope.launch {
                    val result = withContext(Dispatchers.IO) { runCatching { XtreamClient(acc, cacheDir).verifyLogin() } }
                    checking = false
                    result.onSuccess { onSave(acc) }.onFailure { error = it.message ?: "Bağlanılamadı" }
                }
            }) { EvText(if (checking) "Kontrol ediliyor…" else "Kaydet ve bağlan", size = 20, bold = true) }
            error?.let { Spacer(Modifier.height(12.dp)); EvText(it, color = EvColors.Accent, size = 18, maxLines = 3) }
        }
        LaunchedEffect(Unit) { delay(100); runCatching { first.requestFocus() } }
    }

    @Composable
    private fun Field(
        label: String,
        value: String,
        onChange: (String) -> Unit,
        modifier: Modifier = Modifier,
        keyboard: KeyboardType = KeyboardType.Text,
        password: Boolean = false
    ) {
        EvText(label, size = 16, color = EvColors.TextDim)
        Spacer(Modifier.height(4.dp))
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = TextStyle(color = EvColors.Text, fontSize = 22.sp),
            cursorBrush = SolidColor(Color.White),
            keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else keyboard),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            modifier = modifier
                .fillMaxWidth()
                .background(EvColors.Surface, RoundedCornerShape(10.dp))
                .border(1.dp, EvColors.TextDim, RoundedCornerShape(10.dp))
                .padding(14.dp)
        )
        Spacer(Modifier.height(14.dp))
    }

    @Composable
    private fun BrowseScreen(onReload: () -> Unit, onChangeAccount: () -> Unit) {
        val tick by probeTick
        val all = LiveSession.allChannels
        val sections = LiveSession.sections
        var favVersion by remember { mutableIntStateOf(0) }
        val favs = remember(favVersion) { LiveSession.favorites(this) }
        val recents = remember(favVersion, tick) { LiveSession.recents(this) }
        val byKey = remember(all) { all.associateBy { it.key } }

        val catEntries: List<Pair<String, String>> = remember(sections) {
            listOf(CAT_FAV to "★ Favoriler", CAT_RECENT to "Son izlenenler", CAT_ALL to "Tüm kanallar (${all.size})") +
                sections.map { it.id to it.name }
        }
        var selectedCat by remember { mutableStateOf(if (favs.isNotEmpty()) CAT_FAV else CAT_ALL) }
        val channelList: List<ChannelGroup> = when (selectedCat) {
            CAT_FAV -> favs.mapNotNull { byKey[it] }.sortedBy { LiveSession.numbers[it.key] ?: Int.MAX_VALUE }
            CAT_RECENT -> recents.mapNotNull { byKey[it] }
            CAT_ALL -> all
            else -> sections.firstOrNull { it.id == selectedCat }?.groups.orEmpty()
        }
        var detailFor by remember { mutableStateOf<ChannelGroup?>(null) }
        val catFocus = remember { FocusRequester() }
        val gridState = rememberLazyGridState()
        LaunchedEffect(selectedCat) { runCatching { gridState.scrollToItem(0) } }
        // The cards on screen are what the background loop keeps fresh.
        LaunchedEffect(gridState, channelList) {
            snapshotFlow { gridState.layoutInfo.visibleItemsInfo.map { it.index } }.collect { idx ->
                windowGroups = idx.mapNotNull { channelList.getOrNull(it) }
            }
        }

        BackHandler(enabled = detailFor != null) { detailFor = null }
        val tv = remember { isTelevision() }
        val status = statusNote.value ?: measuringName.value?.let { "Ölçülüyor: $it" } ?: " "
        val grid: @Composable (Modifier, GridCells) -> Unit = { m, cells ->
            if (channelList.isEmpty()) {
                EvText(
                    if (selectedCat == CAT_FAV) "Henüz favori yok. Bir kanala basılı tutup favoriye ekleyin." else "Bu listede kanal yok.",
                    size = 17, color = EvColors.TextDim, maxLines = 3
                )
            }
            LazyVerticalGrid(
                columns = cells,
                state = gridState,
                modifier = m,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(6.dp)
            ) {
                gridItemsIndexed(channelList, key = { _, g -> g.key }) { index, g ->
                    ChannelCard(
                        number = LiveSession.numbers[g.key] ?: (index + 1),
                        group = g,
                        isFavorite = g.key in favs,
                        tick = tick,
                        onOpen = { LivePlayerActivity.start(this@LiveTvActivity, channelList, index) },
                        onDetails = { detailFor = g }
                    )
                }
            }
        }
        if (detailFor == null) BoxWithConstraints(Modifier.fillMaxSize()) {
            if (maxWidth < 700.dp) {
                // Phone: categories as a scrolling strip on top, cards fill the rest.
                Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp)) {
                    EvText("Canlı TV", size = 24, bold = true)
                    EvText(status, size = 12, color = EvColors.TextDim)
                    Spacer(Modifier.height(6.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(catEntries.size) { i ->
                            val (id, name) = catEntries[i]
                            EvFocusCard(selected = id == selectedCat, onClick = { selectedCat = id; touch() }) {
                                EvText(name, size = 14, maxLines = 1)
                            }
                        }
                        if (recents.isNotEmpty()) item {
                            EvFocusCard(onClick = { LiveSession.clearRecents(this@LiveTvActivity); favVersion++ }) {
                                EvText("Son izlenenleri sil", size = 14, color = EvColors.TextDim)
                            }
                        }
                        item {
                            EvFocusCard(onClick = onReload) { EvText("Yenile", size = 14, color = EvColors.TextDim) }
                        }
                        item {
                            EvFocusCard(onClick = onChangeAccount) { EvText("Hesap", size = 14, color = EvColors.TextDim) }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    grid(Modifier.weight(1f), GridCells.Adaptive(150.dp))
                }
            } else Row(Modifier.fillMaxSize().padding(20.dp)) {
                Column(Modifier.width(250.dp).fillMaxHeight()) {
                    EvText("Canlı TV", size = 28, bold = true)
                    EvText(status, size = 12, color = EvColors.TextDim)
                    Spacer(Modifier.height(8.dp))
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.weight(1f)) {
                        itemsIndexed(catEntries, key = { _, e -> e.first }) { i, (id, name) ->
                            EvFocusCard(
                                modifier = Modifier.fillMaxWidth().then(if (i == 0) Modifier.focusRequester(catFocus) else Modifier),
                                selected = id == selectedCat,
                                onFocus = { if (tv) { selectedCat = id; touch() } },
                                onClick = { selectedCat = id }
                            ) { EvText(name, size = 16, maxLines = 1) }
                        }
                        item {
                            Spacer(Modifier.height(14.dp))
                            if (recents.isNotEmpty()) {
                                EvFocusCard(Modifier.fillMaxWidth(), onClick = { LiveSession.clearRecents(this@LiveTvActivity); favVersion++ }) {
                                    EvText("Son izlenenleri sil", size = 14, color = EvColors.TextDim)
                                }
                                Spacer(Modifier.height(5.dp))
                            }
                            EvFocusCard(Modifier.fillMaxWidth(), onClick = onReload) { EvText("Listeyi yenile", size = 14, color = EvColors.TextDim) }
                            Spacer(Modifier.height(5.dp))
                            EvFocusCard(Modifier.fillMaxWidth(), onClick = onChangeAccount) { EvText("Hesabı değiştir", size = 14, color = EvColors.TextDim) }
                        }
                    }
                }
                Spacer(Modifier.width(18.dp))
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    EvText(
                        if (tv) "OK: en iyi linkle aç   ·   OK'a basılı tut / MENU: linkler, ölçüm, favori"
                        else "Dokun: en iyi linkle aç   ·   Basılı tut: linkler, ölçüm, favori",
                        size = 13, color = EvColors.TextDim
                    )
                    Spacer(Modifier.height(8.dp))
                    grid(Modifier.weight(1f), if (tv) GridCells.Fixed(4) else GridCells.Adaptive(170.dp))
                }
            }
        }
        detailFor?.let { g ->
            VariantsDialog(
                group = g,
                tick = tick,
                isFavorite = g.key in favs,
                onToggleFavorite = { LiveSession.toggleFavorite(this, g.key); favVersion++ },
                onPlayVariant = { v ->
                    LiveSession.setPinnedVariant(this, g.key, v?.streamId)
                    detailFor = null
                    val list = channelList.ifEmpty { listOf(g) }
                    LivePlayerActivity.start(this, list, list.indexOf(g).coerceAtLeast(0))
                },
                onDismiss = { detailFor = null }
            )
        }
        LaunchedEffect(Unit) { if (isTelevision()) { delay(150); runCatching { catFocus.requestFocus() } } }
    }

    @Composable
    private fun ChannelCard(number: Int, group: ChannelGroup, isFavorite: Boolean, tick: Int, onOpen: () -> Unit, onDetails: () -> Unit) {
        val best = remember(group.key, tick) { LiveSession.candidates(this, group).firstOrNull() }
        val thumbFile = remember(group.key, tick) { Thumbs.forGroup(this, group, best?.stream?.streamId) }
        val stamp = thumbFile?.lastModified() ?: 0L
        var picture by remember(group.key) { mutableStateOf<ImageBitmap?>(null) }
        LaunchedEffect(thumbFile?.path, stamp) {
            val f = thumbFile ?: return@LaunchedEffect
            val bmp = withContext(Dispatchers.IO) {
                runCatching {
                    BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 })?.asImageBitmap()
                }.getOrNull()
            }
            if (bmp != null) picture = bmp
        }
        var longPressed by remember { mutableStateOf(false) }
        EvFocusCard(
            modifier = Modifier
                .fillMaxWidth()
                .onPreviewKeyEvent { e ->
                    val n = e.nativeKeyEvent
                    val isOk = n.keyCode == AndroidKeyEvent.KEYCODE_DPAD_CENTER || n.keyCode == AndroidKeyEvent.KEYCODE_ENTER
                    when {
                        n.keyCode == AndroidKeyEvent.KEYCODE_MENU && e.type == KeyEventType.KeyUp -> { onDetails(); true }
                        isOk && e.type == KeyEventType.KeyDown && n.repeatCount == 0 -> { longPressed = false; false }
                        isOk && e.type == KeyEventType.KeyDown && !longPressed && (n.repeatCount >= 1 || n.isLongPress) -> { longPressed = true; onDetails(); true }
                        isOk && e.type == KeyEventType.KeyDown -> true
                        isOk && e.type == KeyEventType.KeyUp && longPressed -> { longPressed = false; true }
                        else -> false
                    }
                },
            onFocus = { touch() },
            onLongClick = onDetails,
            onClick = onOpen
        ) {
            Column {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF15151C)),
                    contentAlignment = Alignment.Center
                ) {
                    val pic = picture
                    if (pic != null) {
                        Image(pic, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    } else {
                        EvText(group.displayName, size = 13, color = EvColors.TextDim, maxLines = 2)
                    }
                    val ageSec = if (stamp > 0) (System.currentTimeMillis() - stamp) / 1000 else Long.MAX_VALUE
                    if (ageSec < 90) {
                        Box(
                            Modifier.align(Alignment.TopStart).padding(5.dp)
                                .background(EvColors.Accent, RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 1.dp)
                        ) { EvText("CANLI", size = 9, bold = true) }
                    }
                }
                Spacer(Modifier.height(6.dp))
                EvText((if (isFavorite) "★ " else "") + "$number  ${group.displayName}", size = 14, bold = true, maxLines = 1)
                val p = best?.probe
                val ageSec = if (p != null) (System.currentTimeMillis() - p.measuredAt) / 1000 else 0
                val ago = when {
                    p == null -> ""
                    ageSec < 60 -> " · ${ageSec} sn önce"
                    ageSec < 3600 -> " · ${ageSec / 60} dk önce"
                    else -> " · ${ageSec / 3600} sa önce"
                }
                EvText(
                    when {
                        p == null -> "${group.variants.size} link · ölçülmedi"
                        p.ok -> p.label + ago
                        else -> "açılmıyor$ago"
                    },
                    size = 11,
                    color = when { p == null -> EvColors.TextDim; p.ok -> EvColors.Good; else -> EvColors.Warn },
                    maxLines = 1
                )
            }
        }
    }

    @Composable
    private fun VariantsDialog(
        group: ChannelGroup,
        tick: Int,
        isFavorite: Boolean,
        onToggleFavorite: () -> Unit,
        onPlayVariant: (LiveStream?) -> Unit,
        onDismiss: () -> Unit
    ) {
        val scope = rememberCoroutineScope()
        var measuring by remember { mutableStateOf(false) }
        var localTick by remember { mutableIntStateOf(0) }
        val ranked = remember(group.key, tick, localTick) { LiveSession.candidates(this, group) }
        val pinned = remember(group.key, localTick) { LiveSession.pinnedVariant(this, group.key) }
        val first = remember { FocusRequester() }
        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0xCC000000)),
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier
                    .fillMaxWidth(0.96f)
                    .widthIn(max = 900.dp)
                    .background(EvColors.Surface, RoundedCornerShape(16.dp))
                    .padding(if (isTelevision()) 28.dp else 16.dp)
            ) {
                EvText(group.displayName, size = 28, bold = true)
                EvText("Linkler en iyiden kötüye. Seçtiğiniz link bu kanal için sabitlenir.", size = 15, color = EvColors.TextDim)
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    EvFocusCard(Modifier.focusRequester(first), onClick = { onPlayVariant(null) }) {
                        EvText(if (pinned != null) "Otomatik seçime dön" else "Otomatik (en iyi)", size = 17, bold = true)
                    }
                    EvFocusCard(onClick = {
                        if (measuring) return@EvFocusCard
                        val acc = LiveSession.account ?: return@EvFocusCard
                        measuring = true
                        scope.launch {
                            StreamProber.rank(this@LiveTvActivity, acc, group, forceRefresh = true) { _, _ -> localTick++ }
                            measuring = false
                            localTick++
                        }
                    }) { EvText(if (measuring) "Ölçülüyor…" else "Hepsini şimdi ölç", size = 17) }
                    EvFocusCard(onClick = onToggleFavorite) { EvText(if (isFavorite) "Favoriden çıkar" else "Favoriye ekle", size = 17) }
                }
                Spacer(Modifier.height(14.dp))
                LazyColumn(Modifier.height(420.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(ranked, key = { _, c -> c.stream.streamId }) { i, c ->
                        EvFocusCard(Modifier.fillMaxWidth(), selected = c.stream.streamId == pinned, onClick = { onPlayVariant(c.stream) }) {
                            Column {
                                EvText("${i + 1}. ${c.stream.name}", size = 17)
                                val p = c.probe
                                EvText(
                                    when {
                                        p == null -> "ölçülmedi"
                                        p.ok -> p.label
                                        else -> "çalışmıyor (${p.error ?: "?"})"
                                    },
                                    size = 14,
                                    color = when { p == null -> EvColors.TextDim; p.ok -> EvColors.Good; else -> EvColors.Warn }
                                )
                            }
                        }
                    }
                }
            }
        }
        LaunchedEffect(Unit) { delay(100); runCatching { first.requestFocus() } }
    }
}
