package app.revanced.bilibili.clean

import android.app.AlertDialog
import android.content.Context
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

object AirborneConfigDialog {
    fun rows(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val pad = (12 * resources.displayMetrics.density).toInt()
        val sources = listOf(AirborneSources.AUTO, AirborneSources.PRIMARY, AirborneSources.BACKUP, AirborneSources.LEGACY)
        val names = arrayOf("自动切换", AirborneSources.PRIMARY, AirborneSources.BACKUP, "旧地址 · ${AirborneSources.LEGACY}")
        addView(android.widget.Button(context).apply {
            isAllCaps = false
            fun refresh() { text = "空降源 · ${names[sources.indexOf(AirborneConfig.source(context))]}" }
            refresh()
            setOnClickListener {
                AlertDialog.Builder(context).setTitle("选择空降源")
                    .setSingleChoiceItems(names, sources.indexOf(AirborneConfig.source(context))) { dialog, which ->
                        AirborneConfig.saveSource(context, sources[which])
                        refresh()
                        dialog.dismiss()
                    }.setNegativeButton("取消", null).show()
            }
        })
        addView(TextView(context).apply {
            text = "自动模式先查 ${AirborneSources.PRIMARY}，失败或无匹配标记时改查 ${AirborneSources.BACKUP}。只查询视频编号、分集编号和分类，无需登录。\n" +
                "手选地址只显示该源的标记。若开启「本地识别广告」且赞助分类为「跳过一次」或「总是跳过」，所选源返回空列表时仍会向其余主备源核对。要只查一个地址，请手选该地址并关闭「本地识别广告」。"
            textSize = 14f; setPadding(0, pad, 0, pad)
        })
        addView(TextView(context).apply {
            text = "分类与进度条颜色\n点选每一类可设置行为，返回视频立即生效。全片标签、精彩时刻及静音标记不会自动跳过。"
            textSize = 14f; setPadding(0, pad, 0, pad)
        })
        for (category in AirborneConfig.categories) {
            val row = TextView(context).apply {
                textSize = 16f; minHeight = pad * 5
                setPadding(0, pad, 0, pad)
                isFocusable = true
            }
            fun refresh() {
                row.text = SpannableString("● ${category.title}\n${AirborneConfig.labels[AirborneConfig.mode(context, category.key).ordinal]}  ›").apply {
                    setSpan(ForegroundColorSpan(category.color), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            refresh()
            row.setOnClickListener {
                val modes = if (category.key in setOf("exclusive_access", "poi_highlight"))
                    arrayOf(SkipEngine.Mode.SHOW, SkipEngine.Mode.DISABLED) else SkipEngine.Mode.values()
                AlertDialog.Builder(context).setTitle(category.title)
                    .setSingleChoiceItems(modes.map { AirborneConfig.labels[it.ordinal] }.toTypedArray(),
                        modes.indexOf(AirborneConfig.mode(context, category.key))) { dialog, which ->
                        AirborneConfig.save(context, category.key, modes[which]); refresh(); dialog.dismiss()
                    }.setNegativeButton("取消", null).show()
            }
            addView(row, LinearLayout.LayoutParams(-1, -2))
        }
    }
    fun show(context: Context) {
        val padding = (20 * context.resources.displayMetrics.density).toInt()
        val content = rows(context).apply { setPadding(padding, 0, padding, 0) }
        AlertDialog.Builder(context).setTitle("空降助手设置")
            .setView(ScrollView(context).apply { addView(content) }).setPositiveButton("完成", null).show()
    }
}
