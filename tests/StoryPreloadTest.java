import com.android.tools.smali.dexlib2.DexFileFactory;
import com.android.tools.smali.dexlib2.Opcode;
import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.iface.instruction.Instruction;
import com.android.tools.smali.dexlib2.iface.instruction.OffsetInstruction;
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction11n;
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction22c;
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction35c;
import com.android.tools.smali.dexlib2.util.InstructionOffsetMap;
import java.io.File;
import java.util.ArrayList;

/** Check actual branch destinations in the packaged 9.22.0 Story preloader. */
public final class StoryPreloadTest {
    private static final String PROVIDER = "Lcom/bilibili/video/story/player/datasource/PlayableProvider;";
    private static final String WINDOW = "Lapp/revanced/bilibili/clean/CleanPlayback;->storyPreloadWindow()I";
    private final ArrayList<Instruction> code = new ArrayList<>();
    private final InstructionOffsetMap offsets;

    private StoryPreloadTest(Iterable<? extends Instruction> instructions) {
        instructions.forEach(code::add);
        offsets = new InstructionOffsetMap(code);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private Instruction at(int index, Opcode opcode) {
        Instruction instruction = code.get(index);
        check(instruction.getOpcode() == opcode, "expected " + opcode + " at #" + index);
        return instruction;
    }

    private void register(int index, Opcode opcode, int register) {
        check(((OneRegisterInstruction) at(index, opcode)).getRegisterA() == register,
                "expected v" + register + " at #" + index);
    }

    private int target(int index) {
        int delta = ((OffsetInstruction) code.get(index)).getCodeOffset();
        return offsets.getInstructionIndexAtCodeOffset(offsets.getInstructionCodeOffset(index) + delta, true);
    }

    private void verify() {
        register(6, Opcode.IF_EQZ, 1);
        var window = (Instruction35c) at(7, Opcode.INVOKE_STATIC);
        check(window.getRegisterCount() == 0 && WINDOW.equals(window.getReference().toString()),
                "missing Story window callback");
        register(8, Opcode.MOVE_RESULT, 2);
        register(9, Opcode.IF_EQZ, 2);

        // A nonzero window still selects from the original queue, with the original direction flag.
        var direction = (Instruction22c) at(10, Opcode.IGET_BOOLEAN);
        check(direction.getRegisterA() == 3 && direction.getRegisterB() == 0 &&
                (PROVIDER + "->l:Z").equals(direction.getReference().toString()), "wrong direction");
        var select = (Instruction35c) at(11, Opcode.INVOKE_VIRTUAL);
        check("Lf612;->d(IZ)Ljava/util/List;".equals(select.getReference().toString()) &&
                select.getRegisterCount() == 3 && select.getRegisterC() == 1 &&
                select.getRegisterD() == 2 && select.getRegisterE() == 3, "wrong Story selector");
        register(12, Opcode.MOVE_RESULT_OBJECT, 1);
        at(13, Opcode.GOTO);
        check(target(13) == 15, "selected list overwritten");

        // Both a missing queue and a zero window must produce null and reach the host's cleanup.
        check(target(6) == 14 && target(9) == 14, "zero window must follow the missing-queue branch");
        var empty = (Instruction11n) at(14, Opcode.CONST_4);
        check(empty.getRegisterA() == 1 && empty.getNarrowLiteral() == 0, "expected null list in v1");
        var key = (Instruction22c) at(15, Opcode.IGET_OBJECT);
        check(key.getRegisterA() == 2 && key.getRegisterB() == 0 &&
                (PROVIDER + "->f:Ljava/lang/String;").equals(key.getReference().toString()), "wrong queue key");
        register(16, Opcode.IF_NEZ, 2);
        check(target(16) == 18, "wrong queue key branch");
        Opcode load = code.get(17).getOpcode();
        check(load == Opcode.CONST_STRING || load == Opcode.CONST_STRING_JUMBO, "missing fallback key");
        register(17, load, 2);
        check("preload_unidentified".equals(((ReferenceInstruction) code.get(17)).getReference().toString()),
                "wrong fallback key");
        var manager = (Instruction22c) at(18, Opcode.IGET_OBJECT);
        check(manager.getRegisterA() == 3 && manager.getRegisterB() == 0 &&
                (PROVIDER + "->d:Ll612;").equals(manager.getReference().toString()), "wrong queue manager");
        register(19, Opcode.IF_EQZ, 1);
        int cleanup = target(19);
        var clear = (Instruction35c) at(cleanup, Opcode.INVOKE_VIRTUAL);
        check("Ll612;->a(Ljava/lang/String;)V".equals(clear.getReference().toString()) &&
                clear.getRegisterCount() == 2 && clear.getRegisterC() == 3 && clear.getRegisterD() == 2,
                "null list does not clear the original queue");
        at(cleanup + 1, Opcode.RETURN_VOID);
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Usage: StoryPreloadTest <patched.apk>");
        var apk = DexFileFactory.loadDexContainer(new File(args[0]), Opcodes.getDefault());
        int checked = 0;
        for (String name : apk.getDexEntryNames()) {
            for (var cls : apk.getEntry(name).getDexFile().getClasses()) {
                if (!PROVIDER.equals(cls.getType())) continue;
                for (var method : cls.getMethods()) {
                    if (!"x".equals(method.getName()) || !method.getParameterTypes().isEmpty() ||
                            !"V".equals(method.getReturnType())) continue;
                    new StoryPreloadTest(method.getImplementation().getInstructions()).verify();
                    checked++;
                }
            }
        }
        check(checked == 1, "expected one Story preloader, found " + checked);
        System.out.println("StoryPreload: zero window reaches host cleanup, original selector preserved");
    }
}
