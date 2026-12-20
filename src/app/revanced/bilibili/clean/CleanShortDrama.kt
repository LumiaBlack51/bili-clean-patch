package app.revanced.bilibili.clean

import android.net.Uri

/** Classify recommendation entry points only. No blacklist of individual videos or creators. */
internal object CleanShortDrama {
    // PlayletComicDramaConfig.comic_drama_app_id in the pinned host. This is a service, not a video.
    private const val COMIC_APP = "biliaf83c642b5ce025e"
    private val routes: Set<Any?> = setOf("playlet", "short_drama", "short_play", "comic_drama", "micro_drama")
    private val labels = setOf("短剧", "漫剧", "AI短剧", "AI漫剧", "精彩短剧", "追短剧", "看短剧",
        "追漫剧", "看漫剧", "短剧剧场", "漫剧剧场", "观看短剧", "观看漫剧", "短剧全集", "漫剧全集")
    private fun label(value: Any?) = (value as? String)?.trim() in labels
    private fun get(value: Any?, method: String): Any? = if (value == null) null else
        runCatching { value.javaClass.getMethod(method).invoke(value) }.getOrNull()

    private fun link(raw: Any?): Boolean {
        if (raw !is String || raw.isBlank()) return false
        val uri = Uri.parse(raw)
        val app = uri.scheme == "bilibili"
        val web = uri.scheme == "https" || uri.scheme == "http"
        val mini = (app && uri.host in setOf("smallapp", "miniapp")) ||
            (web && uri.host == "miniapp.bilibili.com")
        if (!mini) return false
        val path = uri.pathSegments
        return path == listOf("playletPlugin", "detail") || path == listOf("playlet", "home") ||
            path.firstOrNull() == COMIC_APP || uri.getQueryParameter("appId") == COMIC_APP ||
            uri.getQueryParameter("app_id") == COMIC_APP || uri.getQueryParameter("appid") == COMIC_APP
    }

    // Exact edition tags, not a keyword search over creator-supplied content.
    private val preview = Regex("""^\s*(?:【(?:抢先版|先看版|试看版|预览版|抢先看)】|\[(?:抢先版|先看版|试看版|预览版|抢先看)])""")
    private val full = Regex("""^\s*(?:【(?:完整版|全集版|全集)】|\[(?:完整版|全集版|全集)])""")
    private val binge = Regex("""^\s*(?:【一口气看完】|\[一口气看完])""")
    private val episode = Regex("""^\s*(?:分集\s*[·•]\s*)?第\s*\d+\s*[集话]\s*[|｜·:：]\s*""")
    private fun theater(name: Any?) = name is String && name.trim().let {
        it.endsWith("剧院") || it.endsWith("剧场") || it.endsWith("短剧") || it.endsWith("漫剧")
    }

    private fun previewTitle(title: Any?) = title is String && matches(title.replaceFirst(episode, ""), preview)
    private fun matches(value: Any?, tag: Regex) = value is String && tag.containsMatchIn(value)
    private fun positive(value: Any?) = value is Number && value.toLong() > 0

    // The native charge-collection diversion widget renders icon_text and title separately.
    // A regular series, an AI warning or an uploader's generic charge button never suffices.
    private fun chargeSeries(item: Any, bar: Any?, cart: Any?): Boolean {
        val guideTitle = if (get(bar, "getIconText") == "充电") get(bar, "getTitle") else null
        val entryTitle = if (get(cart, "getEntryText") == "充电") get(cart, "getEntryTitle") else null
        // A multi-part upload can show the episode name without a season ID.
        // The promo widget can also arrive after the initial recommendation.
        val title = get(item, "getTitle")
        val isPreview = previewTitle(title) || previewTitle(get(item, "getPageTitle"))
        val warning = (get(item, "getArgueMsg") as? String)?.trim()
        val ai = warning == "含AI生成内容" || warning == "可能含AI生成内容"
        val hasPaidFull = matches(guideTitle, full) || matches(entryTitle, full)
        if (isPreview && theater(get(get(item, "getOwner"), "getName")) &&
            (hasPaidFull || ai || get(item, "isMultiPageVideo") == true)) return true
        if (guideTitle == null && entryTitle == null) return false
        // A binge label also occurs on ordinary recaps. Require an explicit preview for it.
        fun diversion(title: Any?) = matches(title, full) || (isPreview && matches(title, binge))
        val guide = diversion(guideTitle)
        if (!guide && !diversion(entryTitle)) return false
        val series = get(item, "getCollection")
        if (!(hasPaidFull && isPreview && get(item, "isMultiPageVideo") == true) &&
            !positive(get(series, "getSeasonId")) && ((get(series, "getTotal") as? Number)?.toInt() ?: 0) < 2 &&
            !positive(get(item, "getCollectionSeasonId")) && !(guide && positive(get(bar, "getSeasonId"))))
            return false
        return isPreview || ai
    }

    // Home cards can omit the Story diversion widget. Only consider edition-tagged
    // previews with a short-drama category or a dedicated theater brand.
    private fun homePreview(item: Any, legacy: Boolean): Boolean {
        val title = if (legacy) CleanContent.field(item, "title") else get(item, "getTitle")
        if (!previewTitle(title)) return false
        val args = if (legacy) CleanContent.field(item, "args") else get(item, "getArgs")
        val up = if (legacy) CleanContent.field(item, "upArgs") else get(item, "getUpArgs")
        fun prop(obj: Any?, name: String) = if (legacy) CleanContent.field(obj, name)
            else get(obj, "get" + name.replaceFirstChar { it.uppercaseChar() })
        if (label(prop(args, "tname")) || label(prop(args, "rname"))) return true
        val publisher = (prop(up, "upName") as? String)?.takeIf { it.isNotBlank() }
            ?: prop(args, "upName") as? String ?: return false
        return theater(publisher)
    }

    fun home(item: Any, cardType: String?, cardGoto: String?): Boolean {
        if (cardType in routes || cardGoto in routes) return true
        val legacy = item.javaClass.name == "com.bilibili.pegasus.api.model.BasicIndexItem"
        val target = if (legacy) CleanContent.field(item, "goTo") else get(item, "getGoTo")
        return target in routes || link(get(item, "getUri") ?: CleanContent.field(item, "uri")) ||
            link(get(get(item, "getDescButton"), "getUri")) || homePreview(item, legacy)
    }

    fun story(item: Any): Boolean {
        if (get(item, "getGoto") in routes || get(item, "getCardGoto") in routes ||
            link(get(item, "getUri")) || link(get(item, "getFeatureUri"))) return true
        val cart = get(item, "getCartIconInfo")
        if (cart != null && (get(cart, "getEntryGoto") in routes || link(get(cart, "getJumpUrl")) ||
                (label(get(cart, "getEntryText")) && get(cart, "isValid") == true))) return true
        val bottom = get(item, "getBottomInfo")
        if (get(bottom, "getType") in routes) return true
        val bar = get(item, "getDramaPromptBar")
        if (chargeSeries(item, bar, cart)) return true
        // Generic pages, seasons and autoplay also occur on regular uploader videos.
        if (bar != null && (get(bar, "getSeasonId") as? Number)?.toLong()?.let { it > 0 } == true &&
            (label(get(bar, "getIconText")) || get(bar, "getCmd") in routes)) return true
        return buttons(bottom) || buttons(get(item, "getSeriesGuide"))
    }

    private fun buttons(group: Any?): Boolean {
        val buttons = get(group, "getButtons") as? List<*> ?: return false
        return buttons.any { get(it, "getType") in routes || label(get(it, "getText")) }
    }
}
