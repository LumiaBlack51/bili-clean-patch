"""Check the real Story list filter with stacked Activity instances and synthetic routes."""
from pathlib import Path
import tempfile
import unittest

from kotlin_jvm import run_kotlin

SOURCE = Path(__file__).resolve().parents[1] / "src/app/revanced/bilibili/clean"

STUBS = {
    "Activity": """package android.app
        class Activity(var intent: android.content.Intent?) {
            var isFinishing = false
            var isDestroyed = false
        }
    """,
    "Context": """package android.content
        class Intent(val extras: Map<String, Any> = emptyMap()) {
            fun setClassName(pkg: String, cls: String) = this
        }
        class Context {
            val resources = this
            val packageName = ""
            fun getIdentifier(name: String, type: String, pkg: String) = 0
            fun startActivity(intent: Intent) {}
        }
    """,
    "View": "package android.view\nclass View(val context: android.content.Context, val id: Int)",
    "Uri": """package android.net
        class Uri(val scheme: String, val host: String) {
            companion object { fun parse(text: String) = Uri("", "") }
        }
    """,
    "Keep": "package androidx.annotation\nannotation class Keep",
    "Json": """package org.json
        class JSONObject(text: String) {
            fun optJSONObject(key: String): JSONObject? = null
            fun optLong(key: String) = 0L
            fun optString(key: String) = ""
        }
    """,
    "Utils": """package app.revanced.bilibili.utils
        object Utils { fun getContext() = android.content.Context() }
        const val bvPattern = "BV1[0-9]{9}"
        fun av2bv(aid: Long) = "BV1" + aid.toString().padStart(9, '0')
        fun bv2av(bvid: String) = bvid.drop(3).toLong()
    """,
    "Settings": """package app.revanced.bilibili.settings
        object Settings {
            fun CleanStoryCourses() = true
            fun CleanHomeBanner() = false
            fun CleanShortDrama() = false
            fun CleanMall() = false
            fun CleanSelectedCourses() = false
            fun CleanPaidPromotion() = false
            fun CleanPromotion() = false
            fun CleanLockedUpower() = false
            fun CleanShoppingBag() = false
        }
    """,
    "Rules": """package app.revanced.bilibili.clean
        object CleanCourses { fun matches(item: Any) = false }
        object CleanShortDrama {
            fun home(item: Any, card: String?, target: String?) = false
            fun story(item: Any) = false
        }
    """,
    "Story": """package com.bilibili.video.story
        class StoryDetail(val aid: Long) {
            fun isCheese() = aid != 1003L
        }
    """,
    "EntryTest": """package app.revanced.bilibili.clean
        import android.app.Activity
        import android.content.Intent
        import com.bilibili.video.story.StoryDetail

        fun main() {
            val first = StoryDetail(1001)
            val second = StoryDetail(1002)
            val plain = StoryDetail(1003)
            val items = listOf(first, second, plain)
            fun expect(vararg matches: StoryDetail) {
                val result = CleanContent.filterStory(items)
                check(result == matches.toList() + plain) { "retained " + result?.map { (it as StoryDetail).aid } }
            }
            fun Activity.enter(vararg args: Pair<String, Any>) {
                intent = Intent(mapOf(*args))
                CleanStoryEntry.entered(this)
            }
            val a = Activity(null)
            val b = Activity(null)
            expect()
            a.enter("id" to 1001, "avid" to 1002)
            expect(first)
            b.enter("aid" to 1002)
            expect(second)
            b.enter("id" to 0, "aid" to 1002)
            expect(second)
            b.enter("id" to -1, "avid" to 1002)
            expect(second)
            b.enter("avid" to 0, "aid" to 1002)
            expect(second)
            b.enter("id" to 0)
            expect()
            b.enter("id" to "av1002")
            CleanStoryEntry.resumed(a)
            expect(first)
            CleanStoryEntry.resumed(b)
            expect(second)
            b.isFinishing = true
            expect(first)
            CleanStoryEntry.leaving(b)
            expect(first)
            CleanStoryEntry.leaving(a)
            expect()
        }
    """,
}


class StoryEntryTest(unittest.TestCase):
    def test_filter(self):
        with tempfile.TemporaryDirectory() as tmp:
            sources = [SOURCE / "CleanStoryEntry.kt", SOURCE / "CleanContent.kt"]
            for name, body in STUBS.items():
                path = Path(tmp) / f"{name}.kt"
                path.write_text('@file:Suppress("UNUSED_PARAMETER")\n' + body, encoding="utf8")
                sources.append(path)
            run_kotlin(sources, "app.revanced.bilibili.clean.EntryTestKt")


if __name__ == "__main__":
    unittest.main()
