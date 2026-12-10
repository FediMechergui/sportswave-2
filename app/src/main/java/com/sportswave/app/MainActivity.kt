package com.sportswave.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

class MainActivity : Activity() {
    private val bg = Color.rgb(12, 15, 20)
    private val panel = Color.rgb(25, 29, 36)
    private val muted = Color.rgb(151, 160, 174)
    private val red = Color.rgb(255, 77, 67)
    private lateinit var store: Store
    private val beinPages by lazy { BeinChannelPages.load(this) }
    private lateinit var body: LinearLayout
    private lateinit var nav: LinearLayout
    private var tab = "Discover"
    private var sport = "All sports"
    private var query = ""
    private var day = 0L
    private var eventPageSize=40
    private var demoSchedule = false
    private var football = emptyList<FootballMatch>()
    private var scoreLeague = "All football"
    private var footballDate=LocalDate.now()
    private var calendarEvents=emptyList<Event>()
    private var remainingPlaybackOptions: Event? = null
    private var renderSources=emptyList<Source>()
    private var calendarDate=LocalDate.now()
    private var calendarLoading=false
    private var calendarError=""
    private var calendarGeneration=0
    private val calendarWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var calendarRequest: java.util.concurrent.Future<*>? = null
    private var footballError = ""
    private var footballLoading = false
    private var footballUpdated = ""
    private var race: RaceResult? = null
    private var raceError = ""
    private var raceLoading = false
    private var liveView = "All sports"
    private var liveSportFilter = "All sports"
    private val imageWorkers = java.util.concurrent.Executors.newFixedThreadPool(3)
    private val crestCache = android.util.LruCache<String, android.graphics.Bitmap>(128)
    private val missingCrests = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private var channelPackages = emptyList<ChannelPackage>()
    private var providerPackageId = ""
    private var providerChannels = emptyList<Source>()
    private var providerLoading = false
    private var providerError = ""
    @Volatile private var providerGeneration = 0
    private var providerPageSize = 40
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val refreshLive = object : Runnable {
        override fun run() {
            if (tab == "Live") refreshScoreView()
            if (tab in listOf("Schedule", "Discover", "Saved", "Live") && !demoSchedule) loadCalendar(true)
            handler.postDelayed(this, 30_000)
        }
    }
    private val bitmaps = mutableMapOf<String, Drawable?>()
    private val today get() = LocalDate.now()
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        providerPackageId=""
        channelPackages=store.providerPackages()
        providerChannels=ChannelCatalog.sorted(store.providerSources())
        tab = savedInstanceState?.getString("tab") ?: tab
        sport = savedInstanceState?.getString("sport") ?: sport
        day = savedInstanceState?.getLong("day") ?: 0
        query = savedInstanceState?.getString("query") ?: ""
        liveView = savedInstanceState?.getString("liveView") ?: liveView
        liveSportFilter = savedInstanceState?.getString("liveSportFilter") ?: liveSportFilter
        remainingPlaybackOptions = savedInstanceState?.getString("remainingPlaybackOptions")?.let {
            runCatching { ScheduleFeeds.eventFromJson(org.json.JSONObject(it)) }.getOrNull()
        }
        demoSchedule = false
        window.statusBarColor = bg
        window.navigationBarColor = bg
        window.decorView.systemUiVisibility = 0
        render()
        Thread {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            runCatching { SportsBranding.initialize(applicationContext) }.onSuccess {
                runOnUiThread { if(!isDestroyed && !isFinishing) render(keepScroll=true) }
            }
        }.start()
        if (tab == "Live") refreshScoreView() else if (tab == "Schedule") loadFootball()
        loadCalendar()
        loadYacine()
    }
    override fun onResume() { super.onResume(); if(::body.isInitialized && tab=="Channels") render(keepScroll=true); handler.postDelayed(refreshLive,30_000) }
    override fun onPause() { handler.removeCallbacks(refreshLive); super.onPause() }
    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        calendarRequest?.cancel(true)
        calendarWorker.shutdownNow()
        imageWorkers.shutdownNow()
        super.onDestroy()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("tab", tab); outState.putString("sport", sport); outState.putLong("day", day); outState.putString("query", query)
        outState.putString("liveView", liveView)
        outState.putString("liveSportFilter", liveSportFilter)
        remainingPlaybackOptions?.let { outState.putString("remainingPlaybackOptions", ScheduleFeeds.eventJson(it).toString()) }
        super.onSaveInstanceState(outState)
    }
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun shape(color: Int, radius: Int = 16, stroke: Int? = null): GradientDrawable = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat(); if (stroke != null) setStroke(dp(1), stroke)
    }
    private fun text(value: String, size: Int = 14, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        text = value; textSize = size.toFloat(); setTextColor(color); typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
        includeFontPadding = false
    }
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun space(parent: LinearLayout, height: Int) { parent.addView(View(this), LinearLayout.LayoutParams(1, dp(height))) }
    private fun padded(parent: LinearLayout, child: View, top: Int = 0, bottom: Int = 0) {
        parent.addView(child, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(22), dp(top), dp(22), dp(bottom)) })
    }
    private fun button(label: String, filled: Boolean = false, action: () -> Unit): TextView = text(label, 13, if (filled) Color.WHITE else muted, true).apply {
        gravity = Gravity.CENTER; setPadding(dp(16), dp(13), dp(16), dp(13)); background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33FFFFFF),shape(if (filled) red else panel,12),null)
        isClickable = true; isFocusable = true; minHeight=dp(48); setOnClickListener { action() }
    }
    private fun iconButton(label: String, description: String, action: () -> Unit) = button(label, false, action).apply { contentDescription = description }
    private fun image(name: String): ImageView = ImageView(this).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        val drawable = bitmaps.getOrPut(name) { if(name=="racing.jpg") getDrawable(R.drawable.racetrack) else runCatching { assets.open(name).use { Drawable.createFromStream(it, null) } }.getOrNull() }
        setImageDrawable(drawable?.constantState?.newDrawable())
        setBackgroundColor(panel)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private fun render(keepScroll: Boolean = false) {
        if(keepScroll && currentFocus is EditText) return
        renderSources=store.all()
        val previousY = if(keepScroll && ::body.isInitialized) (body.parent as? ScrollView)?.scrollY ?: 0 else 0
        val root = column().apply { setBackgroundColor(bg); isFocusableInTouchMode=true }
        root.setOnApplyWindowInsetsListener { view, insets ->
            if(android.os.Build.VERSION.SDK_INT>=30) { val bars=insets.getInsets(android.view.WindowInsets.Type.systemBars()); view.setPadding(bars.left,bars.top,bars.right,bars.bottom) }
            else view.setPadding(insets.systemWindowInsetLeft,insets.systemWindowInsetTop,insets.systemWindowInsetRight,insets.systemWindowInsetBottom)
            insets
        }
        setContentView(root)
        val scroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false }
        body = column()
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        nav = row().apply { setPadding(dp(8), dp(10), dp(8), dp(10)); background = shape(bg, 0) }
        listOf("Discover", "Schedule", "Live", "Channels", "Saved").forEach { name ->
            val item = column().apply { gravity = Gravity.CENTER; setPadding(0, dp(7), 0, dp(7)); isClickable = true; isFocusable = true; contentDescription = name; isSelected = tab == name }
            item.addView(NavigationIcon(this,name,if(tab == name) red else muted),LinearLayout.LayoutParams(dp(24),dp(24)))
            item.addView(text(name, 10, if (tab == name) Color.WHITE else muted, tab == name).apply { setPadding(0, dp(5), 0, 0) })
            item.setOnClickListener {
                tab = name
                query = ""
                eventPageSize = 40
                if (name in listOf("Discover", "Live")) { day = 0; demoSchedule = false }
                if (name in listOf("Schedule", "Discover", "Saved", "Live")) loadCalendar()
                if (name == "Live") refreshScoreView()
                if (name == "Schedule") loadFootball()
                render()
            }
            nav.addView(item, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(nav)
        header()
        when(tab) {
            "Discover" -> discover()
            "Schedule" -> schedule()
            "Live" -> liveScores()
            "Channels" -> channels()
            "Saved" -> saved()
        }
        space(body, 24)
        if(keepScroll) scroll.post { scroll.scrollTo(0,previousY) }
    }
    private fun header() {
        val header = row()
        header.addView(ImageView(this).apply { setImageResource(R.mipmap.ic_launcher); importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO },LinearLayout.LayoutParams(dp(34),dp(34)).apply { marginEnd=dp(10) })
        header.addView(text("sportswave", 23, Color.WHITE, true), LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(drawIcon("Add", "Add a playback source") { addSource() })
        padded(body, header, 17, 22)
    }
    private fun section(title: String, action: String = "", callback: (() -> Unit)? = null) {
        val line = row()
        line.addView(text(title, 21, Color.WHITE, true), LinearLayout.LayoutParams(0, -2, 1f))
        if (action.isNotEmpty()) line.addView(text(action, 12, red, true).apply { setPadding(dp(8), dp(12), 0, dp(12)); isFocusable = true; setOnClickListener { callback?.invoke() } })
        padded(body, line, 22, 14)
    }
    private fun sports(selected: String = sport, select: (String) -> Unit = { sport = it }) {
        val scroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val line = row().apply { setPadding(dp(22), 0, dp(14), 0) }
        Catalog.sports.forEach { s ->
            line.addView(button(s.name, selected == s.name) { select(s.name); eventPageSize = 40; render() }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        }
        scroll.addView(line); body.addView(scroll)
    }
    private fun discover() {
        padded(body, text(today.format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH)).uppercase(), 11, muted, true), bottom = 11)
        padded(body, text("Every sport.\nOne place.", 37, Color.WHITE, true), bottom = 22)
        sports()
        val events = eventList().filter {
            !it.demo && ExtraScheduleFeeds.onDate(it, today) && (sport == "All sports" || it.sport == sport) &&
                EventSchedule.phase(it) != AiringPhase.ENDED
        }.sortedWith(compareByDescending<Event> { EventSchedule.confirmedLive(it) }.thenBy { it.startUtc })
        val featured = events.firstOrNull()
        val hero = FrameLayout(this).apply { background = shape(panel, 20); clipToOutline = true }
        hero.addView(image(featured?.image ?: ScheduleFeeds.imageFor(sport)), FrameLayout.LayoutParams(-1, -1))
        hero.addView(View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x05000000, 0xEE080A0D.toInt())) }, FrameLayout.LayoutParams(-1, -1))
        val overlay = column().apply { setPadding(dp(22), dp(20), dp(22), dp(20)) }
        overlay.addView(text(featured?.let { "${it.sport} · ${it.competition}" } ?: "Continuous sports channels", 12, Color.WHITE, true))
        overlay.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        val title = featured?.let { listOf(it.home, it.away).filter(String::isNotBlank).joinToString(" vs ") } ?: "Watch a live channel"
        overlay.addView(text(title, 29, Color.WHITE, true).apply { maxLines=3; ellipsize=android.text.TextUtils.TruncateAt.END })
        space(overlay, 9)
        val subtitle = when {
            featured == null -> "Browse the continuous sports lineup."
            EventSchedule.confirmedLive(featured) -> listOf(featured.status, featured.score).filter(String::isNotBlank).joinToString(" · ")
            EventSchedule.phase(featured) == AiringPhase.AIRING -> "Scheduled now"
            else -> "Starts ${featured.kickoff(today).format(timeFormat)}"
        }
        overlay.addView(text(subtitle, 13, 0xFFDBDFE6.toInt()))
        space(overlay, 16)
        overlay.addView(button(if (featured != null) "View event" else "Browse channels", true) {
            if (featured != null) openEvent(featured) else { tab = "Channels"; render() }
        })
        hero.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        body.addView(hero, LinearLayout.LayoutParams(-1, dp(318)).apply { setMargins(dp(22), dp(22), dp(22), 0) })
        section("Your next watch", "Full schedule  →") { tab = "Schedule"; render() }
        demoNotice()
        if (events.isEmpty()) empty(if (calendarLoading) "Loading today's events" else "No events listed today", "Check the full schedule for other dates.")
        else events.take(3).forEach { eventRow(it) }
        section("Continuous sports channels", "All channels") { tab = "Channels"; render() }
        Catalog.continuousSports.take(3).forEach { sourceRow(it) }
    }
    private fun eventList(): List<Event> {
        if(demoSchedule) return Catalog.events
        val fixtures=if(footballDate==today.plusDays(day)) football.map { matchEvent(it) } else emptyList()
        val calendar = if (calendarDate == today.plusDays(day)) calendarEvents else emptyList()
        val events = EventSchedule.merge(store.events()+calendar+fixtures)
        return OfficialCoverage.guide(this, events, today.plusDays(day))
    }
    private fun matchEvent(m: FootballMatch) = m.asEvent()
    private fun demoNotice() {
        val checked=store.scheduleUpdated(today.plusDays(day)).takeIf { it>0 }?.let { java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).format(timeFormat) }
        padded(body,text(if(demoSchedule) "Illustrative calendar · Player tests only" else if(calendarLoading) "Refreshing broadcast calendar…" else "Broadcast calendar${checked?.let { " · Updated $it" } ?: ""}",11,muted),bottom=12)
    }
    private fun loadCalendar(force:Boolean=false) {
        val date=today.plusDays(day)
        if(calendarLoading && calendarDate==date) return
        if(!force && calendarDate==date && calendarEvents.isNotEmpty() && System.currentTimeMillis()-store.scheduleUpdated(date)<120_000) return
        calendarRequest?.cancel(true)
        val request = ++calendarGeneration
        if (calendarDate != date) calendarEvents = emptyList()
        val needsCache = calendarEvents.isEmpty()
        calendarDate=date; calendarLoading=true; calendarError=""
        val endpoint=store.providerEndpoint()
        calendarRequest = calendarWorker.submit {
            val cached = store.schedule(date)
            if (needsCache && cached.isNotEmpty()) {
                val snapshot = EventSchedule.merge(cached)
                runOnUiThread {
                    if (!isDestroyed && request == calendarGeneration) {
                        calendarEvents = snapshot
                        if (tab != "Channels" && !demoSchedule) render(keepScroll=true)
                    }
                }
            }
            try {
                val loaded = ScheduleFeeds.load(date, endpoint) { partial ->
                    if (needsCache && cached.isEmpty()) {
                        val firstListings = EventSchedule.merge(partial)
                        runOnUiThread {
                            if (!isDestroyed && request == calendarGeneration && calendarLoading) {
                                calendarEvents = firstListings
                                if (tab != "Channels" && !demoSchedule) render(keepScroll=true)
                            }
                        }
                    }
                }
                val retained = loaded.retainedListings(cached)
                val listings = loaded.listings + retained
                val merged = EventSchedule.merge(listings)
                if (Thread.currentThread().isInterrupted) return@submit
                if (loaded.listings.isNotEmpty() || loaded.errors.isEmpty()) store.cacheSchedule(date, listings)
                val errors = loaded.errors.map { it.substringBefore(" / ") }.distinct()
                val message = if (errors.isEmpty()) "" else errors.joinToString(", ") + " unavailable." +
                    if (retained.isEmpty()) "" else " Showing saved listings for affected providers."
                finishCalendar(request, merged, message)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: Exception) {
                finishCalendar(request, null, if (cached.isEmpty()) "Calendar unavailable." else "Calendar unavailable. Showing saved listings.")
            }
        }
    }

    private fun finishCalendar(request: Int, events: List<Event>?, message: String) {
        runOnUiThread {
            if (isDestroyed || request != calendarGeneration) return@runOnUiThread
            if (events != null) calendarEvents = events
            calendarError = message
            calendarLoading = false
            if (tab != "Channels" && !demoSchedule) render(keepScroll=true)
        }
    }
    private fun search(hint: String, refresh: () -> Unit) {
        val field = EditText(this).apply {
            setSingleLine(true); setTextColor(Color.WHITE); setHintTextColor(muted); textSize = 14f; this.hint = hint
            background = shape(panel, 13); setPadding(dp(16), dp(11), dp(16), dp(11)); setText(query)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        }
        padded(body, field, bottom = 18)
        field.setOnEditorActionListener { _, _, _ -> query = field.text.toString(); eventPageSize=40; field.clearFocus(); (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(field.windowToken, 0); refresh(); true }
        // Keep keyboard input smooth; apply queries using the keyboard Search action.
        field.addTextChangedListener(object : TextWatcher { override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {} ; override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { query = s.toString() }; override fun afterTextChanged(s: Editable?) {} })
    }
    private fun schedule() {
        padded(body, text("The schedule", 32, Color.WHITE, true), bottom = 8)
        padded(body, text("Matches, races and sessions. Tap an airing event to watch.", 13, muted), bottom = 21)
        search("Search teams, events or competitions") { render() }
        sports()
        val dates = row()
        for (offset in -1L..5L) {
            val date = today.plusDays(offset)
            val label = if(offset == 0L) "Today\n${date.dayOfMonth}" else date.format(DateTimeFormatter.ofPattern("EEE\ndd", Locale.ENGLISH))
            dates.addView(button(label, day == offset) { day = offset; eventPageSize=40; demoSchedule=false; loadCalendar(); loadFootball(); render() }.apply { textSize=12f; setPadding(dp(4),dp(8),dp(4),dp(8)) }, LinearLayout.LayoutParams(0, dp(63), 1f).apply { marginEnd = dp(5) })
        }
        padded(body, dates, 20, 10)
        padded(body,button(today.plusDays(day).format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy"))+" · Change date") {
            val selected=today.plusDays(day)
            android.app.DatePickerDialog(this,{ _,year,month,date -> day=java.time.temporal.ChronoUnit.DAYS.between(today,LocalDate.of(year,month+1,date)); demoSchedule=false; loadCalendar(); loadFootball(); render() },selected.year,selected.monthValue-1,selected.dayOfMonth).show()
        },bottom=12)
        val tools = row()
        tools.addView(button("Refresh calendar") { loadCalendar(true); loadFootball(); render(keepScroll=true) }, LinearLayout.LayoutParams(0,-2,1f).apply { marginEnd = dp(8) })
        tools.addView(button("Import calendar") { importCatalog() }, LinearLayout.LayoutParams(0,-2,1f))
        padded(body, tools, bottom = 18)
        demoNotice()
        val selected = today.plusDays(day)
        if(!demoSchedule && calendarError.isNotBlank()) padded(body,text(calendarError,12,red),bottom=12)
        if(!demoSchedule && footballLoading && football.isEmpty()) padded(body,text("Loading provider fixtures…",12,muted),bottom=12)
        if(!demoSchedule && footballError.isNotBlank()) padded(body,button("Fixture feed unavailable · Retry") { loadFootball() },bottom=12)
        val events = eventList().filter { (if(it.demo) it.kickoff(today).toLocalDate()==selected else ExtraScheduleFeeds.onDate(it,selected)) && (sport == "All sports" || it.sport == sport) && "${it.home} ${it.away} ${it.competition} ${it.sport}".contains(query.trim(),true) }.sortedWith(compareBy<Event> { if(selected==today) when(EventSchedule.phase(it)) { AiringPhase.AIRING -> 0; AiringPhase.UPCOMING -> 1; AiringPhase.ENDED -> 2 } else 0 }.thenBy { it.kickoff(today) })
        if (events.isEmpty()) empty(if(calendarLoading) "Loading the calendar" else "No events for this selection", "Try another date or sport. Listings appear when a broadcaster publishes them.") else events.take(eventPageSize).forEach { eventRow(it) }
        if(events.size>eventPageSize) padded(body,button("Show more events (${events.size-eventPageSize})") { eventPageSize+=40; render(keepScroll=true) },bottom=12)
        padded(body, text("${java.time.ZoneId.systemDefault().id} · Calendar and broadcast availability vary by region.", 11, muted), 17)
        padded(body, button(if(demoSchedule) "Show provider calendar" else "Explore illustrative calendar") { demoSchedule = !demoSchedule; render() }, 16)
    }
    private fun drawIcon(name:String,description:String,active:Boolean=false,action:()->Unit):FrameLayout=FrameLayout(this).apply {
        contentDescription=description; isClickable=true; isFocusable=true; minimumWidth=dp(48); minimumHeight=dp(48)
        background=android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33FFFFFF),shape(panel,12),null)
        addView(NavigationIcon(this@MainActivity,name,if(active) red else muted),FrameLayout.LayoutParams(dp(22),dp(22),Gravity.CENTER))
        setOnClickListener { action() }
    }
    private fun eventRow(event: Event) {
        val matches=BroadcastRouting.matches(event,renderSources)
        val official = OfficialCoverage.links(this, event)
        val channelPages = beinPages.forEvent(event, matches)
        val phase=EventSchedule.phase(event)
        val watchable=!event.demo && phase==AiringPhase.AIRING && (official.isNotEmpty() || matches.isNotEmpty() || event.watchPages.isNotEmpty() || channelPages.isNotEmpty())
        val viprowOnly = matches.isEmpty() && official.isEmpty() && channelPages.isEmpty() && event.watchPages.isNotEmpty() && event.watchPages.all { it.provider == ViprowGuide.eventProvider }
        val action = when {
            viprowOnly -> "Watch with VIPRow"
            channelPages.isNotEmpty() && matches.isEmpty() && official.isEmpty() && event.watchPages.isEmpty() -> "Watch channel"
            else -> "Watch now"
        }
        val card=column().apply {
            background=android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22FFFFFF),shape(panel,15),null)
            setPadding(dp(16),dp(14),dp(12),dp(14)); isClickable=true; isFocusable=true
            setOnClickListener { openEvent(event) }; setOnLongClickListener { eventDetail(event); true }
            contentDescription="${event.home} ${event.away}, ${event.sport}, ${if(watchable) action else phase.name.lowercase()}"
        }
        val heading=row()
        SportsBranding.glyph(this,event.sport)?.let { mark -> heading.addView(ImageView(this).apply { setImageBitmap(mark); contentDescription=event.sport },LinearLayout.LayoutParams(dp(20),dp(20)).apply { marginEnd=dp(8) }) }
        val timing = when {
            event.demo -> "Sample"
            event.listingSource == "Raceweek" -> "Meeting dates"
            EventSchedule.confirmedLive(event) -> event.status.replaceFirstChar { it.uppercase() }
            event.status.lowercase(Locale.ROOT) in setOf("postponed", "cancelled", "canceled", "delayed", "suspended", "abandoned") -> event.status.replaceFirstChar { it.uppercase() }
            phase == AiringPhase.AIRING -> "Scheduled now"
            phase == AiringPhase.ENDED -> "Ended"
            else -> event.kickoff(today).format(timeFormat)
        }
        heading.addView(text("${event.sport} · $timing",11,if(phase==AiringPhase.AIRING) red else muted,true),LinearLayout.LayoutParams(0,-2,1f))
        heading.addView(drawIcon("Saved","Save ${event.home}",store.isEventSaved(event)) { store.toggleEvent(event); render(keepScroll=true) }.apply { isSelected=store.isEventSaved(event); alpha=if(isSelected) 1f else .65f },LinearLayout.LayoutParams(dp(44),dp(44)))
        card.addView(heading)
        listOf(event.home to event.homeCrest,event.away to event.awayCrest).filter { it.first.isNotBlank() }.forEach { (name,url) ->
            val participant=row()
            if(event.away.isNotBlank()) participant.addView(crest(url,name,event.sport),LinearLayout.LayoutParams(dp(30),dp(30)).apply { marginEnd=dp(10) })
            participant.addView(text(name,if(event.away.isBlank()) 17 else 15,Color.WHITE,true),LinearLayout.LayoutParams(0,-2,1f))
            card.addView(participant); space(card,7)
        }
        if (event.score.isNotBlank() && event.score != "—") {
            card.addView(text(event.score,19,Color.WHITE,true).apply { fontFeatureSettings="tnum" })
            if (event.statusUpdatedAt > 0 && phase == AiringPhase.AIRING && !EventSchedule.confirmedLive(event)) {
                val time = java.time.Instant.ofEpochMilli(event.statusUpdatedAt).atZone(java.time.ZoneId.systemDefault()).format(timeFormat)
                card.addView(text("Score checked at $time", 11, muted))
            }
            space(card,8)
        }
        card.addView(text(event.competition,11,muted)); space(card,10)
        val names=(official.map { it.label } + ChannelCatalog.unique(matches).map { it.name }+event.watchPages.map { it.label.ifBlank { it.provider } } + channelPages.map { it.label }).distinct()
        val label = when {
            official.isNotEmpty() -> "Official coverage · ${official.first().label}"
            viprowOnly && watchable -> "Watch with VIPRow"
            watchable -> "$action · ${names.first()}${if(names.size>1) " +${names.size-1}" else ""}"
            names.isNotEmpty() -> "${names.first()} · ${if(phase==AiringPhase.ENDED) "Broadcast ended" else "Starts ${event.kickoff(today).format(timeFormat)}"}"
            event.broadcasts.isNotEmpty() -> "${event.broadcasts.first().channelName} · Channel not in catalog"
            else -> "Broadcast not listed"
        }
        card.addView(text(label,12,if(watchable) red else muted,watchable))
        padded(body,card,bottom=10)
    }
    private fun openEvent(event:Event) {
        val matches=BroadcastRouting.matches(event,store.all())
        if(!event.demo && EventSchedule.phase(event)==AiringPhase.AIRING && (matches.isNotEmpty() || event.watchPages.isNotEmpty() || OfficialCoverage.links(this,event).isNotEmpty() || beinPages.forEvent(event,matches).isNotEmpty())) chooseEventPlayback(event,matches)
        else eventDetail(event)
    }
    private fun eventAlternatives(matches: List<Source>): List<Source> {
        val catalog = store.providerSources()
        return matches.flatMap { source ->
            if (source.integration == "yacine") listOf(source) + ChannelCatalog.alternatives(source, catalog) else listOf(source)
        }.distinctBy { it.id }
    }
    private fun chooseEventPlayback(event: Event, matches: List<Source>, showChooser: Boolean = false, previousChannelId: String? = null) {
        val official = OfficialCoverage.links(this, event)
        val (webChannels, nativeChannels) = matches.partition { it.integration == "web" }
        val native = ChannelCatalog.unique(nativeChannels)
        val pages = (event.watchPages + webChannels.map { WatchPage("direct", it.url, label=it.name) })
            .distinctBy { Triple(it.provider, it.url, it.eventId) }
        val title = listOf(event.home, event.away).filter(String::isNotBlank).joinToString(" vs ")
        val channelPages = beinPages.forEvent(event, matches).filterNot { it.id == previousChannelId }
        val options = mutableListOf<Pair<String, () -> Unit>>()
        for (link in official) options.add(link.label to { openInBrowser(link.url) })
        for (channel in native) options.add("Channel · ${channel.name}" to { play(channel, eventAlternatives(nativeChannels), event) })
        for (page in pages) {
            val label = if (page.provider == ViprowGuide.eventProvider) "VIPRow" else page.label.ifBlank { page.provider }
            options.add("Watch with $label" to {
                val remaining = pages - page
                val offerAlternatives = official.isNotEmpty() || remaining.isNotEmpty() || native.isNotEmpty() || channelPages.isNotEmpty()
                remainingPlaybackOptions = if (offerAlternatives) event.copy(watchPages=remaining) else null
                WebPlaybackActivity.open(this, page, title, otherEventOptions=offerAlternatives)
            })
        }
        for (channel in channelPages) options.add("${channel.label} · ${channel.provider}" to {
            val offerAlternatives = official.isNotEmpty() || pages.isNotEmpty() || native.isNotEmpty() || channelPages.size > 1
            remainingPlaybackOptions = event.copy(watchPages=pages).takeIf { offerAlternatives }
            WebPlaybackActivity.openChannel(this, channel, offerAlternatives)
        })
        if (options.isEmpty()) {
            Toast.makeText(this, "No other viewing options are listed for this event.", Toast.LENGTH_LONG).show()
            return
        }
        if (options.size == 1 && !showChooser) options.single().second()
        else AlertDialog.Builder(this).setTitle("Choose this event's provider")
            .setItems(options.map { it.first }.toTypedArray()) { _, i -> options[i].second() }.setNegativeButton("Cancel", null).show()
    }
    private fun openInBrowser(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(this, "Install a web browser to open this page.", Toast.LENGTH_LONG).show()
        }
    }
    private fun eventDetail(event: Event) {
        val content=column().apply { setPadding(dp(22),dp(12),dp(22),dp(12)) }
        content.addView(text(event.sport,11,red,true)); space(content,14)
        content.addView(text(event.home+if(event.away.isNotBlank()) "\nvs ${event.away}" else "",24,Color.WHITE,true)); space(content,12)
        content.addView(text(event.competition,13,muted)); space(content,8)
        content.addView(text(event.kickoff(today).format(DateTimeFormatter.ofPattern("EEE d MMM · HH:mm z")),13,muted)); space(content,12)
        val matches=BroadcastRouting.matches(event,store.all()); val phase=EventSchedule.phase(event)
        val channelPages = beinPages.forEvent(event, matches)
        val message=when { event.demo -> "Illustrative event. Player tests are separate videos."; phase==AiringPhase.UPCOMING -> "Starts at ${event.kickoff(today).format(timeFormat)}. Open this event when the broadcast begins."; phase==AiringPhase.ENDED -> "This broadcast window has ended."; event.watchPages.isNotEmpty() -> "Published web providers: ${event.watchPages.joinToString { it.label.ifBlank { it.provider } }}. Player and programme availability may vary."; channelPages.isNotEmpty() -> "Channel pages: ${channelPages.joinToString { it.label }}."; matches.isEmpty() -> if(event.broadcasts.isEmpty()) "The broadcaster has not listed a channel for this event." else "The listed channel is not available in your channel catalog. Refresh Channels to check again."; else -> "Watch on ${ChannelCatalog.unique(matches).joinToString { it.name }}." }
        content.addView(text(message,13,muted)); space(content,12)
        if(event.listingSource.isNotBlank()) content.addView(text("Listing: ${event.listingSource}",11,muted))
        if(event.description.isNotBlank() && event.description!=event.home) { space(content,10); content.addView(text(event.description,12,muted)) }
        val scroll=ScrollView(this).apply { addView(content) }
        val dialog=AlertDialog.Builder(this).setView(scroll).setNegativeButton("Close",null).create()
        OfficialCoverage.links(this, event).forEach { link ->
            space(content, 8)
            content.addView(button(link.label) { dialog.dismiss(); openInBrowser(link.url) })
        }
        if(!event.demo && phase==AiringPhase.AIRING && (matches.isNotEmpty() || event.watchPages.isNotEmpty() || channelPages.isNotEmpty())) {
            val action = when {
                matches.isEmpty() && event.watchPages.isEmpty() -> "Watch channel"
                matches.isEmpty() && channelPages.isEmpty() && event.watchPages.all { it.provider == ViprowGuide.eventProvider } -> "Watch with VIPRow"
                else -> "Watch now"
            }
            space(content,18); content.addView(button(action,true) { dialog.dismiss(); chooseEventPlayback(event,matches) })
        } else if (!event.demo && phase == AiringPhase.UPCOMING) {
            event.watchPages.firstOrNull { it.provider == ViprowGuide.eventProvider }?.let { listing ->
                space(content, 18)
                content.addView(button("View VIPRow event") {
                    dialog.dismiss()
                    WebPlaybackActivity.open(this, listing, event.home)
                })
            }
        }
        dialog.show()
    }
    private fun channels() {
        padded(body, text("Your channels",28,Color.WHITE,true), bottom=6)
        padded(body,text("Live channels and provider listings.",13,muted),bottom=14)
        search("Search channels") { render() }
        sports()
        val tools = row()
        tools.addView(button("＋ Add source",true) { addSource() },LinearLayout.LayoutParams(0,-2,1f).apply { marginEnd=dp(8) })
        tools.addView(button("Import catalog") { importCatalog() },LinearLayout.LayoutParams(0,-2,1f))
        padded(body,tools,8)
        val included=Catalog.channels.filter { (sport=="All sports" || it.sport==sport || it.sport=="Multi-sport") && (it.aliases+it.name).any { name -> name.contains(query,true) } }
        val (continuous, others) = included.partition { channel -> Catalog.continuousSports.any { it.id == channel.id } }
        if (continuous.isNotEmpty()) {
            section("Continuous sports channels")
            padded(body, text("Open a channel at any time. Programming and availability vary by region.", 12, muted), bottom=12)
            continuous.forEach { sourceRow(it) }
        }
        val channelPages = beinPages.pages.filter { (it.label + " " + it.provider).contains(query.trim(), true) }
        if (channelPages.isNotEmpty()) {
            section("beIN sports channels")
            for (page in channelPages) {
                padded(body, button("${page.label}\nWatch with ${page.provider}") { WebPlaybackActivity.openChannel(this, page) }, bottom=8)
            }
        }
        if (others.isNotEmpty()) {
            section("Other included channels")
            others.forEach { sourceRow(it) }
        }
        section("Yacine channels",if(providerLoading) "Loading…" else "${providerChannels.size} listings")
        val providerTools=row()
        providerTools.addView(button(channelPackages.firstOrNull { it.id==providerPackageId }?.name ?: "All channels - sports first") { choosePackage(channelPackages) },LinearLayout.LayoutParams(0,-2,1f).apply { marginEnd=dp(8) })
        providerTools.addView(button("Refresh") { loadYacine(true); render() },LinearLayout.LayoutParams(-2,-2))
        padded(body,providerTools,bottom=12)
        if (providerError.isNotBlank()) {
            padded(body, text(providerError, 12, red), bottom=10)
            val alternatives = Catalog.continuousSports.filter { it.integration == "yacine" }
            if (alternatives.isNotEmpty()) padded(body, button("Choose a broadcaster feed") {
                AlertDialog.Builder(this).setTitle("Watch from the broadcaster")
                    .setItems(alternatives.map { it.name }.toTypedArray()) { _, index -> play(alternatives[index]) }
                    .setNegativeButton("Cancel", null).show()
            }, bottom=12)
        }
        if(providerLoading && providerChannels.isEmpty()) padded(body,text("Loading the provider's channel catalog…",12,muted),bottom=12)
        val visible=ChannelCatalog.unique(providerChannels.filter { (providerPackageId.isBlank() || it.catalogCategoryId==providerPackageId) && (sport=="All sports" || it.sport==sport || it.sport=="Multi-sport") && (it.name+" "+it.catalogCategory).contains(query,true) })
        padded(body,text("${visible.size} channel${if(visible.size==1) "" else "s"} in this view · ${channelPackages.size} packages. Quality variants are available in the player.",11,muted),bottom=12)
        visible.take(providerPageSize).forEach { sourceRow(it) }
        if(visible.size>providerPageSize) padded(body,button("Show more channels (${visible.size-providerPageSize})") { providerPageSize+=40; render(keepScroll=true) },bottom=12)
        if(!providerLoading && providerChannels.isEmpty() && providerError.isEmpty()) padded(body,text("The provider returned an empty catalog. Refresh or check the service address.",12,muted),bottom=10)
        padded(body,button("Service address") { editServiceAddress() },bottom=14)
        val sources = store.custom().filter { (sport=="All sports" || it.sport==sport || it.sport=="Multi-sport") && it.name.contains(query,true) }
        if(sources.isNotEmpty()) { section("Your collection", "${sources.size} sources"); sources.forEach { sourceRow(it) } }
        val samples=Catalog.samples.filter { it.name.contains(query,true) }
        if(samples.isNotEmpty()) {
            section("Player test streams")
            padded(body,text("Public sample videos for testing HLS and DASH. These are not live sports channels.",12,muted),bottom=14)
            samples.forEach { sourceRow(it) }
        }
    }
    private fun openChannel(source: Source) {
        val variants = if (source.integration == "yacine") ChannelCatalog.alternatives(source, store.providerSources()) else listOf(source)
        val pages = beinPages.forSource(source)
        if (pages.isEmpty()) {
            play(source, variants)
            return
        }
        val labels = listOf("Play native channel") + pages.map { "Watch with ${it.provider}" }
        AlertDialog.Builder(this).setTitle(source.name).setItems(labels.toTypedArray()) { _, index ->
            if (index == 0) play(source, variants) else WebPlaybackActivity.openChannel(this, pages[index - 1])
        }.setNegativeButton("Cancel", null).show()
    }
    private fun sourceRow(source: Source) {
        val card = row().apply { background=android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22FFFFFF),shape(panel,13),null); setPadding(dp(14),dp(12),dp(10),dp(12)); minimumHeight=dp(58); isFocusable=true; setOnClickListener { openChannel(source) } }
        if(source.logoUrl.isNotBlank()) card.addView(crest(source.logoUrl,source.name).apply { contentDescription="${source.name} logo" },LinearLayout.LayoutParams(dp(34),dp(34)).apply { marginEnd=dp(8) })
        else card.addView(NavigationIcon(this,"Channels",red),LinearLayout.LayoutParams(dp(28),dp(28)).apply { marginEnd=dp(14) })
        val info=column(); info.addView(text(source.name,14,Color.WHITE,true)); space(info,4)
        val check=store.playbackCheck(source)
        val subtitle=when { source.demo -> "Player test · ${if(source.id.contains("hls")) "HLS" else "DASH"}"; check==true -> "${source.provider.ifBlank { source.sport }} · Last playback worked"; check==false -> "Last attempt failed · Tap to retry"; source.integration=="yacine" -> "${source.catalogCategory.ifBlank { source.provider }} · Not checked yet"; else -> "${source.provider.ifBlank { source.sport }} · Open channel" }
        info.addView(text(subtitle,11,if(check==false) red else muted))
        card.addView(info,LinearLayout.LayoutParams(0,-2,1f))
        if(!source.demo && source.integration.isBlank() && Catalog.channels.none { it.id == source.id }) card.addView(iconButton("×","Remove ${source.name}") { AlertDialog.Builder(this).setTitle("Remove channel?").setMessage(source.name).setNegativeButton("Cancel",null).setPositiveButton("Remove") { _,_ -> store.remove(source.id); render() }.show() })
        padded(body,card,bottom=9)
    }
    private fun saved() {
        padded(body,text("Worth coming back for.",30,Color.WHITE,true),bottom=10)
        padded(body,text("Your saved events, all in one place.",13,muted),bottom=22)
        val selected=EventSchedule.merge((eventList()+store.events()+Catalog.events+store.savedEvents()).filter { store.isEventSaved(it) })
            .distinctBy { OfficialCoverage.roundId(this, it) ?: it.id }
        if(selected.isEmpty()) empty("Your front-row collection", "Tap the heart on any event to save it here.") else selected.forEach { eventRow(it) }
    }
    private fun empty(title: String, message: String) {
        val box=column().apply { setPadding(dp(21),dp(26),dp(21),dp(26)); background=shape(panel,16) }
        box.addView(text(title,17,Color.WHITE,true)); space(box,9); box.addView(text(message,13,muted))
        padded(body,box,bottom=10)
    }
    private fun addSource() {
        val content=column().apply { setPadding(dp(24),dp(8),dp(24),0) }
        fun field(hint:String)=EditText(this).apply { this.hint=hint; setSingleLine(true); setTextColor(Color.WHITE); setHintTextColor(muted); textSize=14f; content.addView(this) }
        val name=field("Channel name")
        val url=field("https://provider.example/live.m3u8")
        url.inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        val spinner=Spinner(this)
        val choices=Catalog.sports.drop(1).map { it.name }
        spinner.adapter=ArrayAdapter(this,android.R.layout.simple_spinner_dropdown_item,choices)
        spinner.setSelection(choices.indexOf("Other")); content.addView(spinner)
        val error=text("",12,red); content.addView(error)
        val dialog=AlertDialog.Builder(this).setTitle("Add a channel").setView(content).setNegativeButton("Cancel",null).setPositiveButton("Save",null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if(name.text.isBlank() || !Catalog.validUrl(url.text.toString().trim())) error.text="Enter a name and a valid HTTPS playback URL."
            else { val value=url.text.toString().trim(); store.put(Source("custom-${value.hashCode()}",name.text.toString().trim(),choices[spinner.selectedItemPosition],value)); dialog.dismiss(); tab="Channels"; sport="All sports"; render() }
        } }
        dialog.show()
    }
    private fun importCatalog() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type="*/*"; putExtra(Intent.EXTRA_MIME_TYPES,arrayOf("application/json","text/plain")) },41)
    }
    @Deprecated("Activity result API used without external activity dependency")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if (requestCode == WebPlaybackActivity.EVENT_OPTIONS_REQUEST) {
            val event = remainingPlaybackOptions
            remainingPlaybackOptions = null
            if (resultCode == RESULT_OK && event != null) {
                val native = BroadcastRouting.matches(event, store.all()).filterNot { it.integration == "web" }
                chooseEventPlayback(event, native, showChooser=true, previousChannelId=data?.getStringExtra("previousChannelId"))
            }
            return
        }
        if(requestCode!=41 || resultCode!=RESULT_OK) return
        val uri=data?.data ?: return
        Thread {
            val result=runCatching {
                val bytes=contentResolver.openInputStream(uri)!!.use { input -> val out=java.io.ByteArrayOutputStream(); val buffer=ByteArray(8192); while(true) { val count=input.read(buffer); if(count<0) break; out.write(buffer,0,count); require(out.size()<=2_000_000) { "Catalog files must be smaller than 2 MB." } }; out.toByteArray() }
                store.import(bytes.toString(Charsets.UTF_8))
            }
            runOnUiThread { if(!isFinishing && !isDestroyed) { result.onSuccess { count -> demoSchedule=false; Toast.makeText(this,"Imported $count items",Toast.LENGTH_LONG).show(); render() }.onFailure { AlertDialog.Builder(this).setTitle("Couldn't import catalog").setMessage(it.message ?: "Check the JSON format.").setPositiveButton("OK",null).show() } } }
        }.start()
    }
    private fun loadYacine(force: Boolean = false) {
        if(!force && providerChannels.isNotEmpty() && channelPackages.isNotEmpty() && System.currentTimeMillis()-store.catalogSyncedAt()<3_600_000) return
        val request=++providerGeneration
        val endpoint=store.providerEndpoint()
        providerLoading=true; providerError=""
        Thread {
            var processed=0
            val result=runCatching {
                YacineApi.syncCatalog(endpoint) { category,sources ->
                    if(request!=providerGeneration || isDestroyed) throw java.util.concurrent.CancellationException("Catalog refresh superseded.")
                    store.cacheProviderChannels(category.id,sources); processed++
                    if(processed<=2 || processed%4==0) runOnUiThread { if(!isDestroyed && request==providerGeneration) {
                        providerChannels=ChannelCatalog.sorted(store.providerSources())
                        if(tab=="Channels") render(keepScroll=true)
                    } }
                }.also { store.cacheProviderPackages(it.packages,it.failed.isEmpty(),endpoint) }
            }
            runOnUiThread { if(!isDestroyed && request==providerGeneration) {
                providerLoading=false
                providerChannels=ChannelCatalog.sorted(store.providerSources()); channelPackages=store.providerPackages()
                val cacheNote = if (providerChannels.isEmpty()) "" else " Showing saved channel listings."
                result.onSuccess { if(it.failed.isNotEmpty()) providerError="${it.failed.size} Yacine packages could not refresh.$cacheNote" }
                    .onFailure { providerError="Yacine’s catalog is unavailable.$cacheNote You can open a broadcaster feed directly or retry Refresh." }
                if(tab=="Channels") render(keepScroll=true)
            } }
        }.start()
    }
    private fun choosePackage(packages: List<ChannelPackage>) {
        if(packages.isEmpty()) { loadYacine(true); render(); return }
        AlertDialog.Builder(this).setTitle("Channel package").setItems((listOf("All channels - sports first")+packages.map { it.name }).toTypedArray()) { _,i ->
            providerPackageId=if(i==0) "" else packages[i-1].id
            providerPageSize=40; render()
        }.setNegativeButton("Close",null).show()
    }
    private fun editServiceAddress() {
        val field=EditText(this).apply { setSingleLine(true); setText(store.providerEndpoint()); inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI }
        val dialog=AlertDialog.Builder(this).setTitle("Yacine service address").setMessage("The provider can change its API host. Enter the current base address ending in /api/.").setView(field).setNegativeButton("Cancel",null).setPositiveButton("Save",null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value=field.text.toString().trim()
            if(!YacineApi.validEndpoint(value)) field.error="Enter an HTTP(S) address ending in /api/, without credentials or query parameters."
            else {
                providerGeneration++
                store.setProviderEndpoint(value)
                providerChannels = ChannelCatalog.sorted(store.providerSources())
                channelPackages = store.providerPackages()
                if (channelPackages.none { it.id == providerPackageId }) providerPackageId = ""
                dialog.dismiss()
                loadYacine(true)
                render()
            }
        } }
        dialog.show()
    }
    private fun crest(url:String,name:String,sport:String=""): FrameLayout {
        val box=FrameLayout(this).apply { contentDescription="$name crest" }
        val initials=text(ParticipantNames.initials(name),10,muted,true).apply { gravity=Gravity.CENTER }
        box.addView(initials,FrameLayout.LayoutParams(-1,-1))
        val image=ImageView(this).apply { scaleType=ImageView.ScaleType.FIT_CENTER; importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        box.addView(image,FrameLayout.LayoutParams(-1,-1))
        fun show(bitmap:android.graphics.Bitmap) { image.setImageBitmap(bitmap); initials.visibility=View.GONE }
        val candidates=(listOf(url)+SportsBranding.logos(sport,name)).filter { Catalog.validUrl(it) }.distinct()
        val cacheKey=candidates.firstOrNull().orEmpty()
        val cached=crestCache.get(cacheKey)
        if(cached!=null) show(cached)
        else if(candidates.any { !missingCrests.contains(it) }) imageWorkers.execute {
            val bitmap=candidates.filterNot { missingCrests.contains(it) }.firstNotNullOfOrNull { candidate -> runCatching {
                val connection=java.net.URL(candidate).openConnection() as javax.net.ssl.HttpsURLConnection
                connection.connectTimeout=8000; connection.readTimeout=8000
                try {
                    check(connection.responseCode in 200..299)
                    val bytes=connection.inputStream.use { input ->
                        val out=java.io.ByteArrayOutputStream(); val buffer=ByteArray(8192)
                        while(true) { val n=input.read(buffer); if(n<0) break; out.write(buffer,0,n); check(out.size()<=1_000_000) }; out.toByteArray()
                    }
                    val bounds=android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds=true }
                    android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
                    val options=android.graphics.BitmapFactory.Options().apply { inSampleSize=(maxOf(bounds.outWidth,bounds.outHeight)/128).coerceAtLeast(1) }
                    android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size,options) ?: run {
                        val svg=com.caverock.androidsvg.SVG.getFromString(bytes.toString(Charsets.UTF_8))
                        svg.setDocumentWidth(128f); svg.setDocumentHeight(128f)
                        android.graphics.Bitmap.createBitmap(128,128,android.graphics.Bitmap.Config.ARGB_8888).also { svg.renderToCanvas(android.graphics.Canvas(it)) }
                    }
                } finally { connection.disconnect() }
            }.onFailure { missingCrests.add(candidate) }.getOrNull() }
            runOnUiThread { if(!isDestroyed && bitmap!=null) { crestCache.put(cacheKey,bitmap); show(bitmap) } }
        }
        return box
    }
    private fun loadFootball() {
        if(footballLoading) return
        footballLoading=true
        val requestedLeague=scoreLeague
        val requestedDate=if(tab=="Schedule") today.plusDays(day) else today
        Thread {
            val result=runCatching { SportsFeeds.scoreboard(requestedLeague,requestedDate) }
            runOnUiThread { if(!isDestroyed) {
                footballLoading=false
                if(requestedLeague!=scoreLeague || requestedDate!=(if(tab=="Schedule") today.plusDays(day) else today)) { loadFootball(); return@runOnUiThread }
                result.onSuccess { football=it; footballDate=requestedDate; footballError=""; footballUpdated=java.time.LocalTime.now().format(timeFormat) }.onFailure { footballError="Scores unavailable. Retry shortly." }
                if(tab=="Live" || (tab=="Schedule" && !demoSchedule)) render(keepScroll=true)
            } }
        }.start()
    }
    private fun loadRace() {
        if(raceLoading) return
        raceLoading=true
        Thread {
            val result=runCatching { SportsFeeds.race() }
            runOnUiThread { if(!isDestroyed) {
                raceLoading=false
                result.onSuccess { race=it; raceError="" }.onFailure { raceError="Race results unavailable. The provider may still be processing this session." }
                if(tab=="Live") render(keepScroll=true)
            } }
        }.start()
    }
    private fun refreshScoreView() {
        when (liveView) {
            "Competitions" -> loadFootball()
            "F1 results" -> loadRace()
        }
    }

    private fun liveScores() {
        padded(body, text("Live sports", 28, Color.WHITE, true), bottom=16)
        val tabs = row()
        listOf("All sports", "Competitions", "F1 results").forEach { name ->
            tabs.addView(button(name, liveView == name) {
                liveView = name
                eventPageSize = 40
                refreshScoreView()
                render()
            }.apply { setPadding(dp(5), dp(12), dp(5), dp(12)) }, LinearLayout.LayoutParams(0,-2,1f).apply { marginEnd=dp(6) })
        }
        padded(body, tabs, bottom=16)
        if (liveView == "All sports") {
            sports(liveSportFilter) { liveSportFilter = it }
            padded(body, button("Refresh live guide") { loadCalendar(true); render(keepScroll=true) }, top=12, bottom=12)
            demoNotice()
            if (calendarError.isNotBlank()) padded(body, text(calendarError, 12, red), bottom=12)
            val airing = eventList().filter {
                !it.demo && (liveSportFilter == "All sports" || it.sport == liveSportFilter) &&
                    it.listingSource != "Raceweek" && EventSchedule.phase(it) == AiringPhase.AIRING
            }
            val (live, scheduled) = airing.partition { EventSchedule.confirmedLive(it) }
            if (live.isNotEmpty()) {
                section("Confirmed live", "${live.size}")
                live.take(eventPageSize).forEach { eventRow(it) }
            }
            if (scheduled.isNotEmpty() && live.size < eventPageSize) {
                section("Scheduled now", "${scheduled.size}")
                scheduled.take(eventPageSize - live.size).forEach { eventRow(it) }
            }
            if (airing.size > eventPageSize) padded(body, button("Show more events (${airing.size - eventPageSize})") {
                eventPageSize += 40; render(keepScroll=true)
            })
            if (airing.isEmpty()) empty(if (calendarLoading) "Checking today's events" else "No current events listed", "The schedule includes upcoming matches and sessions.")
            padded(body, button("Today's schedule") { sport = liveSportFilter; tab = "Schedule"; eventPageSize = 40; loadCalendar(); loadFootball(); render() }, bottom=8)
            padded(body, button("Continuous sports channels") { tab = "Channels"; sport = "All sports"; render() })
        } else if (liveView == "Competitions") {
            padded(body,button("$scoreLeague · Change competition") {
                val choices=SportsFeeds.leagues.keys.toTypedArray()
                AlertDialog.Builder(this).setTitle("Score competition").setItems(choices) { _,i -> scoreLeague=choices[i]; football=emptyList(); footballError=""; loadFootball(); render() }.setNegativeButton("Cancel",null).show()
            },bottom=12)
            padded(body,text("$scoreLeague · ${if(scoreLeague=="Bundesliga") "OpenLigaDB" else "ESPN"} · ${if(footballLoading) "Refreshing…" else "Checked $footballUpdated"}",11,muted),bottom=12)
            padded(body,button("Refresh scores") { loadFootball(); render() },bottom=12)
            if(footballError.isNotBlank()) padded(body,text("$footballError${if(football.isNotEmpty()) " Showing the last fetched scores." else ""}",13,red),bottom=12)
            if(football.isEmpty()) empty(if(footballLoading) "Loading the current matchday" else "No matches available","The provider may have no games for its current date. Try another competition.")
            football.forEach { m ->
                val event=EventSchedule.enrich(matchEvent(m),calendarEvents+store.events())
                val box=column().apply { background=shape(panel,14); setPadding(dp(16),dp(16),dp(16),dp(16)); isFocusable=true; setOnClickListener { openEvent(event) } }
                val local=java.time.Instant.parse(m.start).atZone(java.time.ZoneId.systemDefault())
                box.addView(text("${local.format(DateTimeFormatter.ofPattern("EEE d MMM · HH:mm"))} · ${m.status}",10,muted)); space(box,14)
                val teams=row()
                val names=column()
                listOf(m.home to m.homeCrest,m.away to m.awayCrest).forEach { (name,url) -> val team=row(); team.addView(crest(url,name,m.sport),LinearLayout.LayoutParams(dp(28),dp(28))); team.addView(text(name,13,Color.WHITE,true).apply { setPadding(dp(10),0,0,0) }); names.addView(team); space(names,8) }
                teams.addView(names,LinearLayout.LayoutParams(0,-2,1f))
                teams.addView(text(m.score,20,Color.WHITE,true)); box.addView(teams)
                if(m.scoreDetail.isNotBlank()) { space(box,10); box.addView(text(m.scoreDetail,12,muted)) }
                val matches=BroadcastRouting.matches(event,renderSources)
                if(matches.isNotEmpty()) { space(box,10); box.addView(text(if(EventSchedule.phase(event)==AiringPhase.AIRING) "Watch now · ${matches.first().name}" else "Broadcast · ${matches.first().name}",12,red,true)) }
                padded(body,box,bottom=10)
            }
            padded(body,text("Updates every 30 seconds while this screen is open. Community data may be delayed; no match clock is inferred.",11,muted),top=8)
        } else {
            padded(body,text("Formula 1 · OpenF1 · Latest available classification",11,muted),bottom=12)
            padded(body,button(if(raceLoading) "Refreshing results…" else "Refresh classification") { loadRace(); render() },bottom=12)
            padded(body,text("Public access provides session results. Live positions and timing are not connected; these rows are not a live leaderboard.",12,muted),bottom=16)
            if(raceError.isNotBlank()) padded(body,text(raceError,13,red),bottom=12)
            val data=race
            if(data==null) empty(if(raceLoading) "Loading race classification" else "No classification loaded","Select Refresh to load the latest available session results.")
            else {
                section(data.title)
                padded(body,text(java.time.OffsetDateTime.parse(data.date).atZoneSameInstant(java.time.ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM yyyy · HH:mm")),12,muted),bottom=16)
                if(data.rows.isEmpty()) empty("Results not published yet","Refresh once the provider has published this session's classification.")
                data.rows.forEach { r ->
                    val line=row().apply { setPadding(dp(14),dp(14),dp(14),dp(14)); background=shape(panel,10) }
                    line.addView(text(if(r.position==99) "—" else r.position.toString(),20,red,true),LinearLayout.LayoutParams(dp(34),-2))
                    val driver=column(); driver.addView(text(r.driver,14,Color.WHITE,true)); space(driver,5); driver.addView(text(r.team,11,muted))
                    line.addView(driver,LinearLayout.LayoutParams(0,-2,1f))
                    val timing=column().apply { gravity=Gravity.END }; timing.addView(text(r.gap,12,Color.WHITE,true).apply { maxLines=2; ellipsize=android.text.TextUtils.TruncateAt.END }); space(timing,5); timing.addView(text("${r.laps} laps",10,muted)); line.addView(timing,LinearLayout.LayoutParams(dp(84),-2))
                    padded(body,line,bottom=7)
                }
            }
        }
    }
    private fun openGuide() { startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://www.beinsports.com/en-mena/tv-guide"))) }
    private fun play(source: Source, alternatives: List<Source> = listOf(source), event: Event? = null) {
        if (source.integration == "web") {
            WebPlaybackActivity.open(this, WatchPage("direct", source.url, label=source.name), source.name)
            return
        }
        val intent = Intent(this, PlayerActivity::class.java)
            .putExtra("sourceId", source.id)
            .putExtra("bundledChannel", Catalog.channels.any { it === source })
            .putExtra("alternatives", alternatives.map { it.id }.toTypedArray())
            .putExtra("eventTitle", event?.let { listOf(it.home,it.away).filter(String::isNotBlank).joinToString(" vs ") })
        startActivity(intent)
    }
}
