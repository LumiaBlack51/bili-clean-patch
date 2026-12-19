package app.revanced.patches.bilibili.clean

import app.revanced.patcher.data.BytecodeContext
import app.revanced.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.revanced.patcher.extensions.InstructionExtensions.getInstruction
import app.revanced.patcher.patch.BytecodePatch
import app.revanced.patcher.patch.PatchException
import app.revanced.patcher.patch.annotation.CompatiblePackage
import app.revanced.patcher.patch.annotation.Patch
import app.revanced.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.AccessFlags

@Patch(name = "Clean pause ads", compatiblePackages = [CompatiblePackage("tv.danmaku.bili", ["9.22.0"])])
object CleanPauseAdsPatch : BytecodePatch() {
    private const val result = "Lkntr/app/ad/biz/videodetail/pausedpage/b\$b;"
    private const val contract = "Lkntr/app/ad/base/protocol/biz/vd/pausedpage/IAdPausedPageRequestResult;"
    private const val resultType = "Lkntr/app/ad/base/protocol/biz/vd/pausedpage/IAdPausedPageRequestResult\$ResultType;"

    override fun execute(context: BytecodeContext) {
        val owner = context.findClass("Lcom/bilibili/ad/adview/videodetail/pausedpage/VDPausedPage;")?.mutableClass
            ?: throw PatchException("Unsupported paused-page service")
        // PausedPageService.R reads getData() and getResultType() even when there is no ad.
        val parameters = "Lkntr/app/ad/biz/videodetail/pausedpage/AdPausedPageData;" +
            resultType + "Ljava/lang/String;".repeat(4)
        val implementation = context.findClass(result)?.mutableClass
        if (implementation == null || contract !in implementation.interfaces ||
            !AccessFlags.PUBLIC.isSet(implementation.accessFlags) ||
            implementation.methods.none { it.name == "<init>" && AccessFlags.PUBLIC.isSet(it.accessFlags) &&
                it.parameterTypes.joinToString("") == parameters })
            throw PatchException("Unsupported paused-page request result")
        if (context.findClass(resultType)?.mutableClass?.staticFields?.none {
                it.name == "NO_AD" && it.type == resultType && AccessFlags.PUBLIC.isSet(it.accessFlags)
            } != false) throw PatchException("Missing paused-page NO_AD result type")

        val signatures = mapOf(
            "requestPausedPage" to ("JJLcom/bapis/bilibili/app/viewunite/v1/KTabType;Ljava/lang/String;IJJIILjava/util/List;ILjava/lang/String;Ljava/lang/String;Lkotlin/jvm/functions/Function2;Lkotlin/coroutines/Continuation;" to "Ljava/lang/Object;"),
            "decodeViewEndPagePausedPage" to ("[B" to "Lkntr/app/ad/base/protocol/biz/vd/pausedpage/IAdPausedPageData;")
        )
        for ((name, signature) in signatures) {
            val method = owner.methods.singleOrNull { it.name == name &&
                it.parameterTypes.joinToString("") == signature.first && it.returnType == signature.second }
                ?: throw PatchException("Unsupported paused-page signature: $name")
            val parameterRegisters = 1 + method.parameterTypes.size + method.parameterTypes.count { it.toString() in setOf("J", "D") }
            val request = name == "requestPausedPage"
            val locals = (method.implementation?.registerCount ?: 0) - parameterRegisters
            if (locals < (if (request) 7 else 1))
                throw PatchException("Insufficient local registers in paused-page method: $name")
            // Only the preloaded-data decoder returns nullable data directly.
            val blockedResult = if (request) """
                new-instance v0, $result
                const/4 v1, 0x0
                sget-object v2, $resultType->NO_AD:$resultType
                const/4 v3, 0x0
                const/4 v4, 0x0
                const/4 v5, 0x0
                const/4 v6, 0x0
                invoke-direct/range {v0 .. v6}, $result-><init>($parameters)V
            """.trimIndent() else "const/4 v0, 0x0"
            method.addInstructionsWithLabels(0, """
                invoke-static {}, Lapp/revanced/bilibili/clean/CleanPauseAds;->block()Z
                move-result v0
                if-eqz v0, :original
                $blockedResult
                return-object v0
            """.trimIndent(), ExternalLabel("original", method.getInstruction(0)))
        }
    }
}
