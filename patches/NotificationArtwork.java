package app.revanced.patches.bilibili.clean;

import com.android.tools.smali.dexlib2.AccessFlags;
import com.android.tools.smali.dexlib2.Opcode;
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation;
import com.android.tools.smali.dexlib2.builder.instruction.*;
import com.android.tools.smali.dexlib2.iface.Method;
import com.android.tools.smali.dexlib2.iface.instruction.*;
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod;
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableFieldReference;
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference;
import java.util.List;
import java.util.Set;

/** Only the notification builder for the local 9.22 player. No separate metadata cache. */
public final class NotificationArtwork {
    public static final String SESSION = "Landroid/support/v4/media/session/MediaSessionCompat;";
    public static final String BUILDER = "Ltv/danmaku/bili/ui/player/notification/a;";
    private static final String IMPL = "Landroid/support/v4/media/session/MediaSessionCompat$c;";
    private static final String CONTROLLER = "Landroid/support/v4/media/session/MediaControllerCompat;";
    private static final String META = "Landroid/support/v4/media/MediaMetadataCompat;";
    private static final String GET = "getBiliCleanLocalMetadata";
    private static final String BUILD = BUILDER+"->b(Landroid/graphics/Bitmap;)Landroid/app/Notification;";
    private static final String ICON = BUILDER+"->e()Landroid/graphics/Bitmap;";

    private static String ref(Instruction i) {
        return i instanceof ReferenceInstruction r ? r.getReference().toString() : "";
    }

    public static Method getter(Iterable<? extends Method> methods) {
        var impl = new ImmutableFieldReference(SESSION, "a", IMPL);
        var local = new ImmutableFieldReference(IMPL, "i", META);
        boolean verified = false;
        for (Method m : methods) {
            if (GET.equals(m.getName())) throw new IllegalStateException("Duplicate local metadata getter");
            if (!m.toString().equals(SESSION+"->setMetadata("+META+")V")) continue;
            var code = m.getImplementation().getInstructions().iterator();
            var read = code.next();
            var write = code.next();
            int session = m.getImplementation().getRegisterCount() - 2;
            verified = read.getOpcode() == Opcode.IGET_OBJECT && ref(read).equals(impl.toString())
                && write.getOpcode() == Opcode.IPUT_OBJECT && ref(write).equals(local.toString())
                && ((TwoRegisterInstruction)read).getRegisterB() == session
                && ((TwoRegisterInstruction)write).getRegisterA() == session + 1
                && ((TwoRegisterInstruction)read).getRegisterA() == ((TwoRegisterInstruction)write).getRegisterB();
        }
        if (!verified) throw new IllegalStateException("Unrecognized MediaSessionCompat metadata owner");
        var body = new MutableMethodImplementation(2);
        body.addInstruction(new BuilderInstruction22c(Opcode.IGET_OBJECT, 0, 1, impl));
        body.addInstruction(new BuilderInstruction22c(Opcode.IGET_OBJECT, 0, 0, local));
        body.addInstruction(new BuilderInstruction11x(Opcode.RETURN_OBJECT, 0));
        return new ImmutableMethod(SESSION, GET, List.of(), META, AccessFlags.PUBLIC.getValue(),
                Set.of(), Set.of(), body);
    }

    public static boolean target(Method m) {
        return BUILD.equals(m.toString()) || ICON.equals(m.toString());
    }

    // Replace only session.getController().getMetadata(), preserving the host's null branches.
    public static void rewrite(Method m, MutableMethodImplementation body) {
        if (!target(m)) throw new IllegalArgumentException(m.toString());
        var code = body.getInstructions();
        var getter = new ImmutableMethodReference(SESSION, GET, List.of(), META);
        boolean icon = ICON.equals(m.toString());
        int edits = 0;
        for (int i = code.size()-2; i >= 3; i--) {
            var call = code.get(i);
            if (!ref(call).equals(CONTROLLER+"->getMetadata()"+META)) continue;
            int j = i - (icon ? 4 : 3);
            if (j < 0 || code.get(j).getOpcode()!=Opcode.INVOKE_VIRTUAL ||
                !ref(code.get(j)).equals(SESSION+"->getController()"+CONTROLLER) ||
                code.get(j+1).getOpcode()!=Opcode.MOVE_RESULT_OBJECT ||
                code.get(i-1).getOpcode()!=Opcode.IF_EQZ ||
                code.get(i+1).getOpcode()!=Opcode.MOVE_RESULT_OBJECT ||
                (icon && code.get(j+2).getOpcode()!=Opcode.CONST_4))
                throw new IllegalStateException("Unexpected notification flow");
            int v = ((OneRegisterInstruction)code.get(j+1)).getRegisterA();
            int receiver = call instanceof RegisterRangeInstruction r ? r.getStartRegister()
                    : ((FiveRegisterInstruction)call).getRegisterC();
            if (v!=receiver || v!=((OneRegisterInstruction)code.get(i-1)).getRegisterA() ||
                v!=((OneRegisterInstruction)code.get(i+1)).getRegisterA() ||
                (icon && v==((OneRegisterInstruction)code.get(j+2)).getRegisterA()))
                throw new IllegalStateException("Unexpected notification registers");
            int owner = ((FiveRegisterInstruction)code.get(j)).getRegisterC();
            body.replaceInstruction(j, new BuilderInstruction35c(Opcode.INVOKE_VIRTUAL,1,owner,0,0,0,0,getter));
            body.replaceInstruction(i+1, new BuilderInstruction10x(Opcode.NOP));
            body.replaceInstruction(i, new BuilderInstruction10x(Opcode.NOP));
            edits++;
        }
        if (edits != (icon ? 1 : 3)) throw new IllegalStateException("Notification site count: "+edits);
    }
}
