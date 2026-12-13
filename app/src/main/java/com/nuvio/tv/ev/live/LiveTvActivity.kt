package com.nuvio.tv.ev.live

import android.os.Bundle
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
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

class LiveTvActivity : ComponentActivity() {

    private val probeTick = mutableIntStateOf(0)
    private val measuringName = mutableStateOf<String?>(null)
    /** Groups the user is looking at right now; measured first in the background. */
    @Volatile private var visibleGroups: List<ChannelGroup> = emptyList()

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
                delay(2_500)
                val cache = ProbeCache(this@LiveTvActivity)
                while (isActive) {
                    val acc = LiveSession.account
                    if (acc == null || LiveSession.groups.isEmpty()) { delay(2_000); continue }
                    val favKeys = LiveSession.favorites(this@LiveTvActivity)
                    val recentKeys = LiveSession.recents(this@LiveTvActivity).toSet()
                    val byKey = LiveSession.groups.associateBy { it.key }
                    val priority = (favKeys + recentKeys).mapNotNull { byKey[it] } + visibleGroups
                    val next = priority.asSequence()
                        .flatMap { g -> g.variants.asSequence().map { g to it } }
                        .firstOrNull { (_, v) -> cache.get(v.streamId) == null }
                    if (next == null) { measuringName.value = null; delay(5_000); continue }
                    val (g, v) = next
                    measuringName.value = g.displayName
                    val r = withContext(Dispatchers.IO) { StreamProber.probe(acc.liveUrl(v.streamId), cacheDir) }
                    cache.put(v.streamId, r)
                    probeTick.intValue++
                    delay(700) // let the provider close the previous connection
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
                        LiveSession.groups = ChannelGrouper.group(streams)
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
        Column(Modifier.fillMaxSize().padding(horizontal = 160.dp, vertical = 64.dp)) {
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
        val groups = LiveSession.groups
        val categories = LiveSession.categories
        val byCategory = remember(groups) {
            val map = LinkedHashMap<String, MutableList<ChannelGroup>>()
            for (g in groups) for (catId in g.variants.map { it.categoryId }.distinct()) map.getOrPut(catId) { mutableListOf() } += g
            map
        }
        var favVersion by remember { mutableIntStateOf(0) }
        val favs = remember(favVersion) { LiveSession.favorites(this) }
        val recents = remember(favVersion, tick) { LiveSession.recents(this) }
        val byKey = remember(groups) { groups.associateBy { it.key } }

        val catEntries: List<Pair<String, String>> = remember(categories, byCategory) {
            listOf(CAT_FAV to "★ Favoriler", CAT_RECENT to "Son izlenenler") +
                categories.filter { byCategory.containsKey(it.id) }.map { it.id to it.name }
        }
        var selectedCat by remember { mutableStateOf(if (favs.isNotEmpty()) CAT_FAV else catEntries.getOrNull(2)?.first ?: CAT_FAV) }
        val channelList: List<ChannelGroup> = when (selectedCat) {
            CAT_FAV -> favs.mapNotNull { byKey[it] }.sortedBy { it.displayName }
            CAT_RECENT -> recents.mapNotNull { byKey[it] }
            else -> byCategory[selectedCat].orEmpty()
        }
        visibleGroups = channelList.take(25)
        var detailFor by remember { mutableStateOf<ChannelGroup?>(null) }
        val catFocus = remember { FocusRequester() }

        BackHandler(enabled = detailFor != null) { detailFor = null }
        if (detailFor == null) Row(Modifier.fillMaxSize().padding(24.dp)) {
            // Categories
            Column(Modifier.width(340.dp).fillMaxHeight()) {
                EvText("Canlı TV", size = 30, bold = true)
                measuringName.value?.let { EvText("Ölçülüyor: $it", size = 13, color = EvColors.TextDim) }
                Spacer(Modifier.height(10.dp))
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                    itemsIndexed(catEntries, key = { _, e -> e.first }) { i, (id, name) ->
                        EvFocusCard(
                            modifier = Modifier.fillMaxWidth().then(if (i == 0) Modifier.focusRequester(catFocus) else Modifier),
                            selected = id == selectedCat,
                            onFocus = { selectedCat = id },
                            onClick = { selectedCat = id }
                        ) { EvText(name, size = 18) }
                    }
                    item {
                        Spacer(Modifier.height(16.dp))
                        EvFocusCard(Modifier.fillMaxWidth(), onClick = onReload) { EvText("Listeyi yenile", size = 16, color = EvColors.TextDim) }
                        Spacer(Modifier.height(6.dp))
                        EvFocusCard(Modifier.fillMaxWidth(), onClick = onChangeAccount) { EvText("Hesabı değiştir", size = 16, color = EvColors.TextDim) }
                    }
                }
            }
            Spacer(Modifier.width(24.dp))
            // Channels
            Column(Modifier.weight(1f).fillMaxHeight()) {
                EvText(
                    "OK: en iyi linkle aç   ·   OK'a basılı tut: linkler, ölçüm, favori",
                    size = 14, color = EvColors.TextDim
                )
                Spacer(Modifier.height(10.dp))
                if (channelList.isEmpty()) {
                    EvText(
                        if (selectedCat == CAT_FAV) "Henüz favori yok. Bir kanalda OK'a basılı tutup favoriye ekleyin." else "Bu kategoride kanal yok.",
                        size = 18, color = EvColors.TextDim, maxLines = 3
                    )
                }
                val listState = rememberLazyListState()
                LaunchedEffect(selectedCat) { runCatching { listState.scrollToItem(0) } }
                LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(channelList, key = { _, g -> g.key }) { index, g ->
                        ChannelRow(
                            group = g,
                            isFavorite = g.key in favs,
                            tick = tick,
                            onOpen = { LivePlayerActivity.start(this@LiveTvActivity, channelList, index) },
                            onDetails = { detailFor = g }
                        )
                    }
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
        LaunchedEffect(Unit) { delay(150); runCatching { catFocus.requestFocus() } }
    }

    @Composable
    private fun ChannelRow(group: ChannelGroup, isFavorite: Boolean, tick: Int, onOpen: () -> Unit, onDetails: () -> Unit) {
        val best = remember(group.key, tick) { LiveSession.candidates(this, group).firstOrNull() }
        val measured = remember(group.key, tick) {
            val c = ProbeCache(this); group.variants.count { c.get(it.streamId) != null }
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
            onClick = onOpen
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    EvText((if (isFavorite) "★ " else "") + group.displayName, size = 20, bold = true)
                    val bestLabel = best?.probe?.takeIf { it.ok }?.label ?: "ölçülmedi"
                    EvText(
                        "${group.variants.size} link · ölçülen $measured · en iyi: $bestLabel",
                        size = 14, color = if (best?.probe?.ok == true) EvColors.Good else EvColors.TextDim
                    )
                }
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
                    .width(900.dp)
                    .background(EvColors.Surface, RoundedCornerShape(16.dp))
                    .padding(28.dp)
            ) {
                EvText(group.displayName, size = 28, bold = true)
                EvText("Linkler en iyiden kötüye. Seçtiğiniz link bu kanal için sabitlenir.", size = 15, color = EvColors.TextDim)
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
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
