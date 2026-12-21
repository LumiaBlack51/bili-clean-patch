import app.revanced.patcher.util.proxy.mutableTypes.MutableMethod;
import app.revanced.patches.bilibili.clean.NotificationArtwork;
import com.android.tools.smali.dexlib2.DexFileFactory;
import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import java.io.File;
import java.util.ArrayList;

/** Run against the pinned 9.22.0 host with the same mutable methods as the release patch. */
public final class NotificationArtworkTest {
    public static void main(String[] args) throws Exception {
        var apk = DexFileFactory.loadDexContainer(new File(args[0]), Opcodes.getDefault());
        int getters = 0, patched = 0, reads = 0;
        for (String name : apk.getDexEntryNames()) {
            for (var c : apk.getEntry(name).getDexFile().getClasses()) {
                if (NotificationArtwork.SESSION.equals(c.getType())) {
                    var session = new ArrayList<MutableMethod>();
                    for (var m : c.getMethods()) session.add(MutableMethod.Companion.toMutable(m));
                    session.add(MutableMethod.Companion.toMutable(NotificationArtwork.getter(session)));
                    getters++;
                    try {
                        NotificationArtwork.getter(session);
                        throw new AssertionError("accepted duplicate getter");
                    } catch (IllegalStateException expected) { /* fail closed */ }
                } else if (NotificationArtwork.BUILDER.equals(c.getType())) {
                    for (var source : c.getMethods()) {
                        var m = MutableMethod.Companion.toMutable(source);
                        if (!NotificationArtwork.target(m)) continue;
                        var body = m.getImplementation();
                        NotificationArtwork.rewrite(m, body);
                        patched++;
                        for (var instruction : body.getInstructions()) {
                            if (!(instruction instanceof ReferenceInstruction r)) continue;
                            String ref = r.getReference().toString();
                            if (ref.contains("->getBiliCleanLocalMetadata()")) reads++;
                            if (ref.contains("MediaControllerCompat;->getMetadata()"))
                                throw new AssertionError("controller fetch remains");
                        }
                        try {
                            NotificationArtwork.rewrite(m, body);
                            throw new AssertionError("accepted changed notification body");
                        } catch (IllegalStateException expected) { /* fail closed */ }
                    }
                }
            }
        }
        if (getters!=1 || patched!=2 || reads!=4) throw new AssertionError("unexpected host");
        System.out.println("NotificationArtwork: 1 getter, 2 methods, 4 reads, double patch rejected");
    }
}
