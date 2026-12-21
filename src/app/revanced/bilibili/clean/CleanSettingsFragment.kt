package app.revanced.bilibili.clean

import android.os.Bundle
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.annotation.Keep
import androidx.fragment.app.Fragment
import app.revanced.bilibili.settings.BooleanSetting
import app.revanced.bilibili.settings.Settings

/** Native controls inside the host settings activity; no obfuscated PreferenceManager dependency. */
@Keep
class CleanSettingsFragment : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
        val context = requireContext()
        val padding = (20 * resources.displayMetrics.density).toInt()
        val rows = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
        }
        fun text(value: String) = TextView(context).apply {
            text = value; textSize = 14f; setPadding(0, padding / 2, 0, padding)
        }
        rows.addView(TextView(context).apply { text = "去广告与空降助手"; textSize = 22f })
        rows.addView(Switch(context).apply {
            text = "YouTube 风格手势"; textSize = 17f; minHeight = padding * 3
            setTextColor(TextView(context).textColors); isChecked = CleanPlayback.enabled()
            setOnCheckedChangeListener { _, enabled -> CleanPlayback.setEnabled(enabled) }
        })
        rows.addView(text("可选开启：双击左侧后退 10 秒，双击右侧快进 10 秒，跳转时轻震一下（跟随系统触感设置）；关闭双击暂停。单击视频显示中间的上一集、播放/暂停、下一集。"))
        rows.addView(Switch(context).apply {
            text = "竖屏流全屏时进入详情页"; textSize = 17f; minHeight = padding * 3
            setTextColor(TextView(context).textColors)
            isChecked = CleanPlayback.storyDetailsFullscreen()
            setOnCheckedChangeListener { _, enabled -> CleanPlayback.setStoryDetailsFullscreen(enabled) }
        })
        rows.addView(text("默认开启，在视频详情页横屏播放。关闭后直接在竖屏流内横屏。下次进入全屏时生效。"))
        rows.addView(text("定时关闭：在视频的定时关闭菜单选择「播放到当前视频结束」，结束后关闭播放页，不再自动连播。"))
        rows.addView(Switch(context).apply {
            text = "自动检查更新"; textSize = 17f; minHeight = padding * 3
            setTextColor(TextView(context).textColors); isChecked = CleanUpdate.automatic()
            setOnCheckedChangeListener { _, enabled -> CleanUpdate.setAutomatic(enabled) }
        })
        rows.addView(text("启动时每天检查 GitHub Release，发现新版后提示下载。当前补丁 ${CleanUpdate.VERSION}"))
        rows.addView(android.widget.Button(context).apply {
            text = "检查更新"; setOnClickListener { CleanUpdate.check(requireActivity(), true) }
        })
        fun toggle(title: String, summary: String, setting: BooleanSetting): Switch {
            val control = Switch(context).apply {
                text = title; textSize = 17f; minHeight = padding * 3
                // Host dark mode updates TextView defaults but not the platform Switch style.
                setTextColor(TextView(context).textColors)
                val states = arrayOf(intArrayOf(-android.R.attr.state_enabled),
                    intArrayOf(android.R.attr.state_checked), intArrayOf())
                thumbTintList = ColorStateList(states, intArrayOf(Color.GRAY, Color.rgb(251, 91, 145), Color.LTGRAY))
                trackTintList = ColorStateList(states, intArrayOf(Color.DKGRAY, Color.rgb(154, 72, 103), Color.GRAY))
                isChecked = setting.get()
                setOnCheckedChangeListener { _, enabled -> setting.save(enabled) }
            }
            rows.addView(control, LinearLayout.LayoutParams(-1, -2))
            rows.addView(text(summary))
            return control
        }
        toggle("过滤界面广告", "过滤已适配的开屏、推荐流、视频页和暂停广告。", Settings.CleanAds)
        toggle("隐藏首页横幅", "默认开启，移除首页推荐顶部的大横幅。修改后刷新首页。", Settings.CleanHomeBanner)
        toggle("屏蔽创作推广", "默认开启，过滤推荐中的创作推广，以及竖屏流中的广告推广视频。修改后重新进入推荐流。", Settings.CleanPromotion)
        toggle("屏蔽小火箭 / 付费推广", "默认开启，过滤首页推荐和竖屏流中带商业推广标记的视频。修改后刷新首页或重新进入竖屏流；其他广告开关仍可过滤同一视频。", Settings.CleanPaidPromotion)
        toggle("屏蔽短剧引流推荐", "默认开启，过滤竖屏里的分集充电引流、短剧入口，以及首页剧场类账号或短剧分区的抢先版推荐。保留主动点开的视频，普通 AI 投稿和合集不受影响。修改后刷新推荐流。", Settings.CleanShortDrama)
        toggle("屏蔽购物袋视频", "默认开启，过滤竖屏推荐中带购物袋入口的视频，包括正常内容附带购物袋的情况。简介或评论中的普通链接不触发此规则；游戏等其他入口保留。关闭后重新进入竖屏流恢复，其他过滤开关仍独立生效。", Settings.CleanShoppingBag)
        toggle("屏蔽竖屏课程", "默认开启，过滤竖屏推荐中的所有课程，包括免费课程和试听片段。关闭后其他过滤开关仍独立生效。修改后重新进入竖屏流。", Settings.CleanStoryCourses)
        toggle("屏蔽未解锁充电专属", "默认开启，只过滤竖屏推荐中尚未解锁的充电专属视频，保留已解锁的视频。修改后重新进入竖屏流。", Settings.CleanLockedUpower)
        toggle("屏蔽指定课程", "默认开启，屏蔽首页和竖屏中的「基层中国的运行逻辑」和「中国经济治理、结构与增长」课程及试听推荐。修改后刷新首页或重新进入竖屏流。", Settings.CleanSelectedCourses)
        toggle("隐藏会员购", "默认开启，将底部会员购替换为设置，并过滤会员购推荐卡片。关闭后重启客户端恢复原入口。", Settings.CleanMall)
        toggle("空降助手", "显示详情页分类标签和彩色进度条。轻点视频呼出控件时显示片段入口，正常观看时隐藏；手动跳过按钮只在对应时段出现。", Settings.CleanAirborne)
        toggle("本地识别广告", "仅在社区无标记且赞助分类允许自动跳过时，后台下载低码率音轨并识别赞助。会增加流量和耗电，不显示额外播放控件。", Settings.CleanLocalSponsor)
        toggle("显示跳过提示", "跳过时显示目标时间。", Settings.CleanNotice)
        rows.addView(AirborneConfigDialog.rows(context))
        rows.addView(text("社区请求失败时不启动本地识别。社区标记可能不准确，可随时关闭自动跳过。"))
        return ScrollView(context).apply { addView(rows) }
    }
}
