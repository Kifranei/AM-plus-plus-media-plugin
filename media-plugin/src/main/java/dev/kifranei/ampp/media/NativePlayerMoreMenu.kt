package dev.kifranei.ampp.media

import android.app.Activity
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.TextView

internal data class NativePlayerMenuEntry(
    val action: PlayerMenuAction,
    val title: String,
    val subtitle: String?,
    val icon: Drawable?,
    val enabled: Boolean,
    val checked: Boolean,
    val perform: (View) -> Unit,
) {
    val signature get() = listOf(action.key, title, subtitle, enabled, checked)
}

internal data class ResolvedMoreMenuRow(
    val key: String,
    val index: Int,
    val model: Any,
)

/** Read the native data source and dispatch with its original adapter index and model. */
internal class NativePlayerMoreMenu(private val activity: Activity, private val owner: Any, private val list: ViewGroup,
    private val downloads: ContentDownloadsIntegration? = null, private val dismiss: () -> Unit = {}) {
    private val adapter = checkNotNull(PluginProfiles.field("more-fragment-adapter").get(owner))
    private val source = checkNotNull(PluginProfiles.field("more-adapter-source").get(adapter))
    private val dispatcher = checkNotNull(PluginProfiles.field("more-fragment-actions").get(owner))
    private val commands = PluginProfiles.field("more-source-commands")
    private val footer = PluginProfiles.field("more-source-footer")
    private val sourceItem = PluginProfiles.field("more-source-item")
    private val getCount = PluginProfiles.method("more-source-count")
    private val getItem = PluginProfiles.method("more-source-at")
    private val makeItem = PluginProfiles.method("more-source-make-item")
    private val click = PluginProfiles.method("more-action-click")
    private val title = PluginProfiles.method("more-item-title")
    private val subtitle = PluginProfiles.method("more-item-subtitle")
    private val icon = PluginProfiles.method("more-item-icon")
    private val enabled = PluginProfiles.method("more-item-enabled")
    private val checked = PluginProfiles.method("more-item-checked")
    private val headerType = title.declaringClass
    private var navigation: List<NativePlayerMenuEntry> = emptyList()
    private val navigationText = mutableMapOf<String, TextView>()

    fun entries(): List<NativePlayerMenuEntry> {
        val main = commands.get(source) as List<*>
        val pinned = footer.get(source) as? List<*> ?: emptyList<Any>()
        val totalCount = getCount.invoke(source) as Int
        val currentSourceItem = sourceItem.get(source)
        val rows = resolveMoreMenuRows(
            totalCount = totalCount,
            main = main,
            pinned = pinned,
            getItem = { pos -> getItem.invoke(source, pos) },
            makeItem = { cmd -> runCatching { makeItem.invoke(source, activity, cmd, currentSourceItem) }.getOrNull() },
            isRowModel = { model -> headerType.isInstance(model) },
            readTitle = { model -> title.invoke(model) as? String ?: "" },
        )
        val result = rows.map { row ->
            val model = row.model
            val key = row.key
            val identity = PlayerMenuAction(key, row.index)
            NativePlayerMenuEntry(identity, title.invoke(model) as? String ?: "", subtitle.invoke(model) as? String,
                icon.invoke(model) as? Drawable, enabled.invoke(model) as Boolean, checked.invoke(model) as Boolean) { view ->
                // Resolve again so a changed native list cannot execute a stale index.
                val current = entries().firstOrNull { it.action.key == key } ?: return@NativePlayerMenuEntry
                if (current.enabled) {
                    val position = current.action.index
                    val currentCount = getCount.invoke(source) as Int
                    val item = if (position in 0 until currentCount) {
                        getItem.invoke(source, position)
                    } else {
                        val currentFooter = footer.get(source) as? List<*> ?: emptyList<Any>()
                        currentFooter.getOrNull(position - currentCount)?.let { cmd ->
                            makeItem.invoke(source, activity, cmd, sourceItem.get(source))
                        }
                    } ?: return@NativePlayerMenuEntry
                    // The native click parameters are (int, View, item) in 1606-1609 and 1613, (item, View, int) in 1611; bind by type.
                    click.invoke(dispatcher, *bindMoreMenuClickArguments(click.parameterTypes, position, view, item))
                }
            }
        }
        val download = downloads?.let { integration ->
            val item = sourceItem.get(source)
            val id = item?.let { PluginProfiles.method("content-download-item-id").invoke(it) as? String }?.toLongOrNull()
            val name = item?.let { PluginProfiles.method("content-download-item-title").invoke(it) as? String }
            if (id == null || name.isNullOrBlank()) emptyList() else listOf(
                NativePlayerMenuEntry(PlayerMenuAction("DOWNLOAD_TTML", -1), ContentExportKind.TTML_LYRICS.label(activity.resources.configuration.locales[0].language),
                    null, activity.getDrawable(android.R.drawable.stat_sys_download), true, false) {
                    dismiss()
                    integration.downloadTtml(activity, id, name)
                })
        } ?: emptyList()
        return result + navigation.map { entry ->
            val text = checkNotNull(navigationText[entry.action.key])
            entry.copy(subtitle = text.text.toString(), enabled = text.isEnabled)
        } + download
    }

    fun prepareNavigation(hiddenParent: ViewGroup) {
        val totalCount = getCount.invoke(source) as Int
        if (totalCount <= 0) return
        val first = getItem.invoke(source, 0)
        if (first == null || headerType.isInstance(first)) return
        val type = PluginProfiles.method("more-adapter-item-type").invoke(adapter, 0)
        val holder = PluginProfiles.method("more-adapter-create-holder").invoke(adapter, list, type)
        val view = PluginProfiles.field("more-holder-view").get(holder) as View
        hiddenParent.addView(view, ViewGroup.LayoutParams(0, 0))
        PluginProfiles.method("more-adapter-bind-holder").invoke(adapter, holder, 0, emptyList<Any>())
        // DataBinding clears XML binding tags. Read its verified view fields instead.
        val binding = PluginProfiles.field("more-holder-binding").get(holder)
        navigation = listOf("OPEN_ALBUM" to "more-header-album", "OPEN_ARTIST" to "more-header-artist").mapNotNull { (key, field) ->
            val text = (PluginProfiles.field(field).get(binding) as TextView)
                .takeIf { it.text.isNotBlank() && it.hasOnClickListeners() } ?: return@mapNotNull null
            val label = activity.getString(activity.resources.getIdentifier(
                if (key == "OPEN_ALBUM") "player_go_to_album" else "player_go_to_artist", "string", activity.packageName).takeIf { it != 0 }
                ?: android.R.string.untitled)
            navigationText[key] = text
            NativePlayerMenuEntry(PlayerMenuAction(key, 0), label, text.text.toString(), null, text.isEnabled, false) { text.performClick() }
        }
    }
}

/**
 * Resolve every visible action-sheet row with its real adapter index.
 * Supports both unmodified native data sources and third-party hooks that insert or remove
 * rows in getItemCount()/getItemAtIndex() without mutating the backing commands list.
 */
internal fun resolveMoreMenuRows(
    totalCount: Int,
    main: List<*>,
    pinned: List<*>,
    getItem: (Int) -> Any?,
    makeItem: (Any) -> Any?,
    isRowModel: (Any) -> Boolean,
    readTitle: (Any) -> String,
): List<ResolvedMoreMenuRow> {
    val safeTotal = totalCount.coerceAtLeast(0)
    val first = if (safeTotal > 0) getItem(0) else null
    val hasHeader = first != null && !isRowModel(first)
    val headerOffset = if (hasHeader) 1 else 0

    fun commandKey(command: Any, index: Int): String =
        (command as? Enum<*>)?.name ?: "${command.javaClass.name}:$index"

    val rows = mutableListOf<ResolvedMoreMenuRow>()
    if (safeTotal == main.size + headerOffset) {
        main.forEachIndexed { index, command ->
            command ?: return@forEachIndexed
            val pos = index + headerOffset
            val model = if (pos == 0) first else getItem(pos)
            if (model != null && isRowModel(model)) {
                rows += ResolvedMoreMenuRow(commandKey(command, index), pos, model)
            }
        }
    } else {
        // Another hook modified getItemCount()/getItemAtIndex(); match native command keys by rendered title
        // so shortcuts and iOS sections keep their native identities while preserving exact live positions.
        val nativeKeysByTitle = mutableMapOf<String, ArrayDeque<String>>()
        main.forEachIndexed { index, command ->
            command ?: return@forEachIndexed
            val refModel = makeItem(command)
            if (refModel != null && isRowModel(refModel)) {
                val refTitle = readTitle(refModel)
                nativeKeysByTitle.getOrPut(refTitle) { ArrayDeque() }.addLast(commandKey(command, index))
            }
        }
        val extraCounts = mutableMapOf<String, Int>()
        for (pos in headerOffset until safeTotal) {
            val model = if (pos == 0) first else getItem(pos)
            if (model == null || !isRowModel(model)) continue
            val rowTitle = readTitle(model)
            val matchedKey = nativeKeysByTitle[rowTitle]?.removeFirstOrNull()
            val key = matchedKey ?: run {
                val n = (extraCounts[rowTitle] ?: 0) + 1
                extraCounts[rowTitle] = n
                if (n == 1) "EXTRA:$rowTitle" else "EXTRA:$rowTitle#$n"
            }
            rows += ResolvedMoreMenuRow(key, pos, model)
        }
    }

    pinned.forEachIndexed { footerIndex, command ->
        command ?: return@forEachIndexed
        val model = makeItem(command)
        if (model != null && isRowModel(model)) {
            rows += ResolvedMoreMenuRow(commandKey(command, main.size + footerIndex), safeTotal + footerIndex, model)
        }
    }
    return rows
}

/** Native click parameters are (int, View, item) in 1606-1609 and 1613, (item, View, int) in 1611; bind by type. */
internal fun bindMoreMenuClickArguments(types: Array<Class<*>>, position: Int, view: Any?, item: Any?): Array<Any?> =
    types.map { type ->
        when {
            type == Integer.TYPE -> position
            View::class.java.isAssignableFrom(type) -> view
            else -> item
        }
    }.toTypedArray()
