package app.revanced.patches.bilibili.clean

import app.revanced.patcher.data.BytecodeContext
import app.revanced.patcher.extensions.InstructionExtensions.addInstructions
import app.revanced.patcher.patch.BytecodePatch
import app.revanced.patcher.patch.PatchException
import app.revanced.patcher.patch.annotation.CompatiblePackage
import app.revanced.patcher.patch.annotation.Patch
import app.revanced.patches.bilibili.utils.cloneMutable
import com.android.tools.smali.dexlib2.AccessFlags

@Patch(name = "Clean feed", compatiblePackages = [CompatiblePackage("tv.danmaku.bili", ["9.22.0"])])
object CleanFeedPatch : BytecodePatch() {
    override fun execute(context: BytecodeContext) {
        fun hookFeedResult(owner: String, name: String, parameter: String, result: String, hook: String) {
            val target = context.findClass(owner)?.mutableClass ?: throw PatchException("Missing feed parser: $owner")
            val original = target.methods.singleOrNull { it.name == name &&
                it.parameterTypes.singleOrNull()?.toString() == parameter && it.returnType == result &&
                it.implementation != null && !AccessFlags.STATIC.isSet(it.accessFlags) }
                ?: throw PatchException("Unsupported feed parser: $owner->$name($parameter)$result")
            val wrapper = original.cloneMutable(registerCount = 2, clearImplementation = true)
            original.name += "_BiliCleanOriginal"
            wrapper.addInstructions("""
                invoke-virtual {p0, p1}, $original
                move-result-object p1
                invoke-static {p1}, Lapp/revanced/bilibili/clean/CleanFeed;->$hook(Ljava/lang/Object;)V
                return-object p1
            """.trimIndent())
            target.methods.add(wrapper)
        }
        val body = "Lokhttp3/ResponseBody;"
        val response = "Lcom/bilibili/okretro/GeneralResponse;"
        // Both Fastjson and Gson converters return the response envelope.
        hookFeedResult("Lk6q2;", "b", body, response, "filter")
        hookFeedResult("Lcom/bilibili/pegasus/request/b;", "a", body, response, "filter")
        // Direct calls to the Gson TypeAdapter return the feed model itself.
        hookFeedResult("Lcom/bilibili/pegasus/request/PegasusGsonParser;", "e", "Lxuz0;",
            "Ljava/lang/Object;", "filterModern")
        // Hook the model getter so both JSON parsers and cached Story responses are covered.
        val story = context.findClass("Lcom/bilibili/video/story/api/StoryFeedResponse\$Data;")?.mutableClass
            ?: throw PatchException("Unsupported Story model")
        val storyItems = story.methods.singleOrNull { it.name == "getItems" && it.parameterTypes.isEmpty() && it.returnType == "Ljava/util/List;" }
            ?: throw PatchException("Unsupported Story items getter")
        fun hookList(method: app.revanced.patcher.util.proxy.mutableTypes.MutableMethod, hook: String) {
            val static = AccessFlags.STATIC.isSet(method.accessFlags)
            val count = method.parameterTypes.size + if (static) 0 else 1
            val wrapper = method.cloneMutable(registerCount = count + 1, clearImplementation = true)
            method.name += "_BiliCleanOriginal"
            val invoke = if (static) "invoke-static" else if (AccessFlags.PRIVATE.isSet(method.accessFlags)) "invoke-direct" else "invoke-virtual"
            val registers = if (count == 0) "" else (0 until count).joinToString(", ") { "p$it" }
            wrapper.addInstructions("""
                $invoke {$registers}, $method
                move-result-object v0
                invoke-static {v0}, Lapp/revanced/bilibili/clean/CleanContent;->$hook(Ljava/util/List;)Ljava/util/List;
                move-result-object v0
                return-object v0
            """.trimIndent())
            context.findClass(method.definingClass)!!.mutableClass.methods.add(wrapper)
        }
        hookList(storyItems, "filterStory")
        // Scope the clicked video exemption to its native Story screen, and install it
        // before onCreate can consume cached/network items. No permanent ID whitelist.
        val activity = context.findClass("Lcom/bilibili/video/story/StoryVideoActivity;")?.mutableClass
            ?: throw PatchException("Unsupported Story activity")
        val create = activity.methods.singleOrNull { it.name == "onCreate" &&
            it.parameterTypes == listOf("Landroid/os/Bundle;") && it.returnType == "V" }
            ?: throw PatchException("Unsupported Story creation")
        val destroy = activity.methods.singleOrNull { it.name == "onDestroy" &&
            it.parameterTypes.isEmpty() && it.returnType == "V" }
            ?: throw PatchException("Unsupported Story destruction")
        create.addInstructions(0, "invoke-static/range {p0 .. p0}, Lapp/revanced/bilibili/clean/CleanStoryEntry;->entered(Landroid/app/Activity;)V")
        destroy.addInstructions(0, "invoke-static/range {p0 .. p0}, Lapp/revanced/bilibili/clean/CleanStoryEntry;->leaving(Landroid/app/Activity;)V")
        // Filter the native navigation builder as well as JSON: local/default tabs use this path.
        val manager = context.findClass("Ltv/danmaku/bili/ui/main2/resource/MainResourceManager;")?.mutableClass
            ?: throw PatchException("Unsupported navigation manager")
        val lists = manager.methods.filter { it.returnType == "Ljava/util/List;" && it.implementation != null }
        if (lists.size != 5) throw PatchException("Unsupported navigation list methods")
        lists.forEach { hookList(it, "filterTabs") }
        val defaults = context.findClass("Ltv/danmaku/bili/ui/main2/resource/a;")?.mutableClass
            ?: throw PatchException("Unsupported default navigation")
        hookList(defaults.methods.single { it.name == "c" && it.parameterTypes.isEmpty() && it.returnType == "Ljava/util/List;" }, "filterTabs")
        val clickClass = context.findClass("Lcom/bilibili/lib/homepage/widget/TabHost\$a;")?.mutableClass
            ?: throw PatchException("Unsupported bottom tab click listener")
        val click = clickClass.methods.single { it.name == "onClick" && it.parameterTypes == listOf("Landroid/view/View;") }
        val clickWrapper = click.cloneMutable(registerCount = 3, clearImplementation = true)
        click.name += "_BiliCleanOriginal"
        clickWrapper.addInstructions("""
            invoke-static {p1}, Lapp/revanced/bilibili/clean/CleanContent;->openSettings(Landroid/view/View;)Z
            move-result v0
            if-eqz v0, :original
            return-void
            :original
            invoke-virtual {p0, p1}, $click
            return-void
        """.trimIndent())
        clickClass.methods.add(clickWrapper)
    }
}
