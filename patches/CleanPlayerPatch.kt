package app.revanced.patches.bilibili.clean

import app.revanced.patcher.data.BytecodeContext
import app.revanced.patcher.extensions.InstructionExtensions.addInstructions
import app.revanced.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.revanced.patcher.extensions.InstructionExtensions.removeInstruction
import app.revanced.patcher.patch.BytecodePatch
import app.revanced.patcher.patch.PatchException
import app.revanced.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import app.revanced.patcher.patch.annotation.CompatiblePackage
import app.revanced.patcher.patch.annotation.Patch
import app.revanced.patcher.util.smali.ExternalLabel
import app.revanced.patches.bilibili.video.player.fingerprints.PlayerOnPreparedFingerprint
import app.revanced.patches.bilibili.utils.cloneMutable
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction11n

@Patch(name = "Clean player", compatiblePackages = [CompatiblePackage("tv.danmaku.bili", ["9.22.0"])])
object CleanPlayerPatch : BytecodePatch(setOf(PlayerOnPreparedFingerprint)) {
    override fun execute(context: BytecodeContext) {
        val method = PlayerOnPreparedFingerprint.result?.mutableMethod
            ?: throw PatchException("Unsupported player prepared callback")
        if (method.parameterTypes.firstOrNull()?.toString() != "Ltv/danmaku/ijk/media/player/IMediaPlayer;")
            throw PatchException("Unsupported prepared signature")
        method.addInstructions(0, "invoke-static/range {p1 .. p1}, Lapp/revanced/bilibili/clean/CleanRuntime;->onPrepared(Ltv/danmaku/ijk/media/player/IMediaPlayer;)V")
        method.addInstructions(0, "invoke-static/range {p0 .. p1}, Lapp/revanced/bilibili/clean/CleanPlayback;->prepared(Ljava/lang/Object;Ltv/danmaku/ijk/media/player/IMediaPlayer;)V")
        val runtime = "Lapp/revanced/bilibili/clean/CleanPlayback;"
        fun host(type: String, name: String) = context.findClass(type)?.mutableClass?.methods
            ?.singleOrNull { it.name == name } ?: throw PatchException("Missing pinned player API: $type $name")
        // Reuse the player session's own artwork. Reading it through the system controller
        // repeatedly duplicates shared bitmap descriptors until the next collection.
        val session = context.findClass(NotificationArtwork.SESSION)?.mutableClass
            ?: throw PatchException("Missing local media session")
        val notification = context.findClass(NotificationArtwork.BUILDER)?.mutableClass
            ?: throw PatchException("Missing player notification")
        val reads = notification.methods.filter { NotificationArtwork.target(it) }
        if (reads.size != 2) throw PatchException("Unexpected player notification methods")
        session.methods.add(NotificationArtwork.getter(session.methods).toMutable())
        reads.forEach { NotificationArtwork.rewrite(it, it.implementation!!) }

        // Both Story fullscreen buttons and the host's rotation handler request landscape here.
        // Keep the original orientation path when the active video has no details action.
        val orientation = host("Lcom/bilibili/video/story/StoryVideoActivity;", "setRequestedOrientation")
        if (orientation.parameterTypes.joinToString("") != "I" || orientation.returnType != "V" ||
            (orientation.implementation?.registerCount ?: 0) < 3)
            throw PatchException("Unexpected Story orientation API")
        orientation.addInstructions(0, """
            invoke-static/range {p0 .. p1}, Lapp/revanced/bilibili/clean/CleanStoryLandscape;->requested(Landroid/app/Activity;I)Z
            move-result v0
            if-eqz v0, :original_orientation
            return-void
            :original_orientation
            nop
        """.trimIndent())

        // Bound speculative Story preloads while scrolling. Keep the host in charge of
        // selecting neighbours and releasing them. Never close the active player.
        val preload = host("Lcom/bilibili/video/story/player/datasource/PlayableProvider;", "x")
        val queue = preload.implementation ?: throw PatchException("Missing Story preload body")
        val window = queue.instructions.getOrNull(7) as? Instruction11n
        val select = queue.instructions.getOrNull(9) as? FiveRegisterInstruction
        val empty = queue.instructions.getOrNull(12) as? Instruction11n
        if (preload.parameterTypes.isNotEmpty() || preload.returnType != "V" ||
            window?.opcode != Opcode.CONST_4 || window.registerA != 2 || window.narrowLiteral != 5 ||
            empty?.opcode != Opcode.CONST_4 || empty.registerA != 1 || empty.narrowLiteral != 0 ||
            select?.opcode != Opcode.INVOKE_VIRTUAL || select.registerCount != 3 || select.registerD != 2 ||
            (select as? ReferenceInstruction)?.reference?.toString() != "Lf612;->d(IZ)Ljava/util/List;")
            throw PatchException("Unexpected 9.22 Story preload selector")
        // A zero argument to d() still allows nested multi-part selection. Instead
        // follow the host's no-queue path so it releases its own preload group.
        val noQueue = ExternalLabel("no_queue", queue.instructions[12])
        preload.removeInstruction(7)
        preload.addInstructionsWithLabels(7, """
            invoke-static {}, Lapp/revanced/bilibili/clean/CleanPlayback;->storyPreloadWindow()I
            move-result v2
            if-eqz v2, :no_queue
        """.trimIndent(), noQueue)

        // Skip only the speculative mini-app warmup. The real mini-app launch path stays intact.
        // This delayed job starts an extra JS engine and renderer even on a paused Story page.
        val warmup = host("Lcom/bilibili/gripper/container/flash/miniruntime/PreheatMiniRuntimeXKt;",
            "preheatMiniRuntimeX")
        if (warmup.returnType != "V" || warmup.parameterTypes.joinToString("") !=
            "Landroid/app/Application;Lcom/bilibili/lib/dd/GDeviceDecision;")
            throw PatchException("Unexpected mini-app warmup signature")
        warmup.addInstructions(0, "return-void")
        // At ~180s the deferred startup jobs can create spare WebViews even during a
        // long pause. Keep the jobs' Unit result, the pool APIs and on-demand creation.
        for ((producer, init) in listOf(
            "Lslw0;" to "Lrlw0;->initHiloWebViewPool()V",
            "Lovw0;" to "Lnvw0;->initKntrWebViewPool()V"
        )) {
            val job = host(producer, "invokeProducer")
            val body = job.implementation?.instructions
            if (job.parameterTypes.singleOrNull()?.toString() != "Lkotlin/coroutines/Continuation;" ||
                job.returnType != "Ljava/lang/Object;" || body == null ||
                body.map { it.opcode } != listOf(Opcode.INVOKE_STATIC, Opcode.SGET_OBJECT, Opcode.RETURN_OBJECT) ||
                (body[0] as? ReferenceInstruction)?.reference?.toString() != init ||
                (body[1] as? ReferenceInstruction)?.reference?.toString() != "Lkotlin/Unit;->INSTANCE:Lkotlin/Unit;")
                throw PatchException("Unexpected deferred WebView warmup: $producer")
            job.removeInstruction(0)
        }
        host("Lgl12;", "onPlayerClockChanged").addInstructions(0,
            "invoke-static/range {p0 .. p1}, $runtime->clock(Ljava/lang/Object;Ltv/danmaku/ijk/media/player/IMediaPlayer;)V")
        host("Lcom/bilibili/playerbizcommon/gesture/GestureService;", "bindPlayerContainer").addInstructions(0,
            "invoke-static/range {p1 .. p1}, $runtime->bind(Ljava/lang/Object;)V")
        host("Lcom/bilibili/playerbizcommon/gesture/GestureService\$j;", "onDoubleTap").addInstructions(0, """
            invoke-static/range {p1 .. p1}, $runtime->doubleTap(Landroid/view/MotionEvent;)Z
            move-result v0
            if-eqz v0, :native_gesture
            return v0
            :native_gesture
            nop
        """.trimIndent())
        // The native timelines use the player core. Our skip goes directly to IMediaPlayer.
        val seek = host("Lhl12;", "seekTo")
        if (seek.parameterTypes.joinToString("") != "IZ") throw PatchException("Unsupported seekTo signature")
        seek.addInstructions(0,
            "invoke-static/range {p0 .. p1}, $runtime->hostSeek(Ljava/lang/Object;I)V")
        host("Lhl12;", "t").addInstructions(0, """
            invoke-static/range {p0 .. p1}, $runtime->stateChanged(Ljava/lang/Object;I)Z
            move-result v0
            if-eqz v0, :native_state
            return-void
            :native_state
            nop
        """.trimIndent())
        host("Lj6x2\$c;", "<init>").addInstructions(0, """
            invoke-static/range {p2 .. p2}, $runtime->timerItems(Ljava/lang/Object;)Ljava/lang/Object;
            move-result-object p2
            check-cast p2, [Lj6x2${'$'}d;
        """.trimIndent())
        val clickClass = context.findClass("Lxr41;")!!.mutableClass
        val click = host("Lxr41;", "onClick")
        val wrapper = click.cloneMutable(registerCount = 3, clearImplementation = true)
        click.name += "_BiliCleanOriginal"
        wrapper.addInstructions("""
            iget-object v0, p0, Lxr41;->b:Ljava/lang/Object;
            instance-of v0, v0, Lj6x2${'$'}c;
            if-eqz v0, :native_timer
            iget-object v0, p0, Lxr41;->c:Ljava/lang/Object;
            instance-of v0, v0, Lj6x2${'$'}d;
            if-eqz v0, :native_timer
            invoke-static {p0}, $runtime->timerClick(Ljava/lang/Object;)Z
            move-result v0
            if-eqz v0, :native_timer
            return-void
            :native_timer
            invoke-virtual {p0, p1}, $click
            return-void
        """.trimIndent())
        clickClass.methods.add(wrapper)
        host("Lj6x2;", "onStart").addInstructions(0,
            "invoke-static/range {p0 .. p0}, $runtime->timerOpened(Ljava/lang/Object;)V")
        host("Ltv/danmaku/biliplayerv2/service/business/ShutOffTimingService;", "startShutOffTiming").addInstructions(0,
            "invoke-static {}, $runtime->cancelEndTimer()V")
        val panel = host("Le922;", "createContentView")
        val panelClass = context.findClass("Le922;")!!.mutableClass
        val panelWrapper = panel.cloneMutable(registerCount = 3, clearImplementation = true)
        panel.name += "_BiliCleanOriginal"
        panelWrapper.addInstructions("""
            invoke-virtual {p0, p1}, $panel
            move-result-object v0
            invoke-static {p0, v0}, $runtime->timerPanel(Ljava/lang/Object;Landroid/view/View;)Landroid/view/View;
            move-result-object v0
            return-object v0
        """.trimIndent())
        panelClass.methods.add(panelWrapper)
        host("Lcom/bilibili/app/comm/timing/ui/TimingReminderSelectDialog\$a;", "h0").addInstructions(0, """
            invoke-static {p0, p1}, $runtime->globalTimerItems(Ljava/lang/Object;Ljava/util/List;)Ljava/util/List;
            move-result-object p1
        """.trimIndent())
        host("Lh0k;", "l").addInstructions(0, "invoke-static {}, $runtime->cancelEndTimer()V")
        val globalClick = host("Ljki;", "invoke")
        val globalWrapper = globalClick.cloneMutable(registerCount = 3, clearImplementation = true)
        globalClick.name += "_BiliCleanOriginal"
        globalWrapper.addInstructions("""
            instance-of v0, p1, Lcom/bilibili/app/comm/timing/ui/TimingReminderSelectDialog${'$'}b;
            if-eqz v0, :native_global_timer
            iget-object v0, p0, Ljki;->b:Ljava/lang/Object;
            instance-of v0, v0, Lcom/bilibili/app/comm/timing/ui/TimingReminderSelectDialog;
            if-eqz v0, :native_global_timer
            invoke-static {p0, p1}, $runtime->globalTimerClick(Ljava/lang/Object;Ljava/lang/Object;)Z
            move-result v0
            if-eqz v0, :native_global_timer
            sget-object v0, Lkotlin/Unit;->INSTANCE:Lkotlin/Unit;
            return-object v0
            :native_global_timer
            invoke-virtual {p0, p1}, $globalClick
            move-result-object v0
            return-object v0
        """.trimIndent())
        context.findClass("Ljki;")!!.mutableClass.methods.add(globalWrapper)
    }
}
