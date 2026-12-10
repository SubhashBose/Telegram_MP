package app.telegrammorphe.patches;

import app.morphe.patcher.extensions.InstructionExtensions;
import app.morphe.patcher.patch.Option;
import app.morphe.patcher.patch.OptionKt;
import app.morphe.patcher.patch.Patch;
import app.morphe.patcher.patch.PatchDefinition;
import app.morphe.patcher.patch.PatchFunctionsKt;
import app.morphe.patcher.patch.PatchKt;
import app.morphe.patcher.util.proxy.mutableTypes.MutableClass;
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod;
import com.android.tools.smali.dexlib2.Opcode;
import com.android.tools.smali.dexlib2.iface.MethodImplementation;
import com.android.tools.smali.dexlib2.iface.instruction.Instruction;
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import com.android.tools.smali.dexlib2.iface.reference.FieldReference;
import com.android.tools.smali.dexlib2.iface.reference.MethodReference;
import kotlin.Unit;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

/**
 * Makes Telegram report its original signing certificate when it signs in, so Telegram's server
 * accepts the built-in API ID and sign-in doesn't fail with {@code API_ID_PUBLISHED_FLOOD}.
 * <p>
 * When Telegram connects, its per-account {@code ConnectionsManager} constructor
 * ({@code <init>(I)V}) reads the app's own signing certificate ({@code PackageInfo.signatures}),
 * takes its SHA-256, hex-encodes it, and passes that fingerprint to {@code ConnectionsManager.init},
 * which sends it to the server with the API ID. After Morphe re-signs the app the fingerprint is
 * ours, so the server refuses the official API ID. This patch overwrites that computed fingerprint,
 * in that constructor, with the stock app's certificate SHA-256 (uppercase hex, no separators), the
 * value Telegram would send unpatched. It touches nothing else, so the certificate the rest of the
 * app sees is unchanged.
 * <p>
 * The constructor is pinned the way Telegram writes it rather than by obfuscated names: the one
 * {@code <init>} that takes a single {@code int}, reads {@code PackageInfo.signatures}, and ends by
 * calling its own {@code init(int, int, int, ...)}. Exactly one must match; the build fails
 * otherwise, so a Telegram change that moves this is caught instead of silently doing nothing.
 */
@SuppressWarnings("unused")
public final class SignInCertificatePatch {
    private static final Logger LOG = Logger.getLogger(SignInCertificatePatch.class.getName());

    private static final String CONNECTIONS_MANAGER = "Lorg/telegram/tgnet/ConnectionsManager;";
    private static final String PACKAGE_INFO = "Landroid/content/pm/PackageInfo;";
    // SHA-256 of Telegram's official signing certificate (CN=Nikolay Kudashov, VK), both the
    // telegram.org and Google Play builds, as Telegram sends it: uppercase hex, no colons.
    private static final String OFFICIAL_SHA256 = "49C1522548EBACD46CE322B6FD47F6092BB745D0F88082145CAF35E14DCC38E1";

    public static final Patch signInCertificatePatch = PatchKt.patch(
            "Spoof sign-in certificate",
            "Reports the stock app's signing certificate when signing in, so Telegram accepts the built-in API ID (no API_ID_PUBLISHED_FLOOD).",
            false,
            (PatchDefinition patch) -> {
                Option<String> sha256 = OptionKt.stringOption(patch, "certificateSha256", OFFICIAL_SHA256, null,
                        "Certificate SHA-256", "The stock certificate's SHA-256, uppercase hex without separators.",
                        true, (option, value) -> value != null && normalize(value) != null);

                patch.execute(() -> {
                    apply(normalize(sha256.getValue()));
                    return Unit.INSTANCE;
                });
                return Unit.INSTANCE;
            });

    /** The 64-char uppercase hex of a SHA-256, from a value with any case and optional ':'/space, or null. */
    private static String normalize(String value) {
        String hex = value.replaceAll("[\\s:]", "").toUpperCase();
        return hex.matches("[0-9A-F]{64}") ? hex : null;
    }

    private static void apply(String fingerprint) {
        MutableClass connectionsManager = PatchFunctionsKt.mutableClassDefByOrNull(CONNECTIONS_MANAGER);
        if (connectionsManager == null)
            throw new IllegalStateException(CONNECTIONS_MANAGER + " not found: patch a Telegram APK");

        MutableMethod constructor = null;
        int register = -1;
        for (MutableMethod method : connectionsManager.getMethods()) {
            // the per-account constructor: <init>(int)
            if (!method.getName().equals("<init>") || method.getImplementation() == null
                    || method.getParameterTypes().size() != 1
                    || !method.getParameterTypes().get(0).toString().equals("I")) continue;

            int found = fingerprintRegister(method.getImplementation());
            if (found < 0) continue;
            if (constructor != null)
                throw new IllegalStateException("more than one ConnectionsManager.<init>(int) carries the sign-in certificate; Telegram may have changed");
            constructor = method;
            register = found;
        }

        if (constructor == null)
            throw new IllegalStateException("could not find the sign-in certificate in "
                    + CONNECTIONS_MANAGER + ".<init>(int); Telegram may have changed");

        // overwrite the computed fingerprint, where it is produced, before it reaches init
        InstructionExtensions.INSTANCE.addInstructions(constructor, register >> 16,
                "const-string v" + (register & 0xFFFF) + ", \"" + fingerprint + "\"\n");
        LOG.info("Spoof sign-in certificate: set to " + fingerprint);
    }

    /**
     * The fingerprint in this constructor: encoded as {@code insertAt << 16 | register}, where
     * {@code register} holds the hex fingerprint and the override goes in at index {@code insertAt}.
     * Returns -1 when the constructor isn't the one that reads the certificate and calls init.
     * <p>
     * It must, in order, read {@code PackageInfo.signatures}, then produce a {@code String} from a
     * static call (the hex encoding), then call its own {@code init(int, int, int, ...)}: that call
     * is what sends the fingerprint, so its presence after the String confirms the String is it.
     */
    private static int fingerprintRegister(MethodImplementation implementation) {
        List<Instruction> instructions = new ArrayList<>();
        implementation.getInstructions().forEach(instructions::add);

        int signatures = indexOfSignaturesRead(instructions);
        if (signatures < 0) return -1;

        for (int i = signatures + 1; i < instructions.size() - 1; i++) {
            if (!isStringStaticCall(instructions.get(i))
                    || instructions.get(i + 1).getOpcode() != Opcode.MOVE_RESULT_OBJECT) continue;
            // the fingerprint String; confirm init is called after it in this constructor
            if (indexOfInitCall(instructions, i + 2) < 0) return -1;
            int result = i + 1;
            int register = ((OneRegisterInstruction) instructions.get(result)).getRegisterA();
            return (result + 1) << 16 | register; // insert right after the move-result-object
        }
        return -1;
    }

    /** Index of the {@code iget-object ... PackageInfo.signatures} instruction, or -1. */
    private static int indexOfSignaturesRead(List<Instruction> instructions) {
        for (int i = 0; i < instructions.size(); i++) {
            Instruction instruction = instructions.get(i);
            if (instruction.getOpcode() == Opcode.IGET_OBJECT
                    && instruction instanceof ReferenceInstruction reference
                    && reference.getReference() instanceof FieldReference field
                    && field.getDefiningClass().equals(PACKAGE_INFO)
                    && field.getName().equals("signatures"))
                return i;
        }
        return -1;
    }

    /** Whether the instruction is an {@code invoke-static} that returns a {@code String}. */
    private static boolean isStringStaticCall(Instruction instruction) {
        Opcode opcode = instruction.getOpcode();
        return (opcode == Opcode.INVOKE_STATIC || opcode == Opcode.INVOKE_STATIC_RANGE)
                && instruction instanceof ReferenceInstruction reference
                && reference.getReference() instanceof MethodReference method
                && method.getReturnType().equals("Ljava/lang/String;");
    }

    /**
     * From {@code after}, the index of a call to {@code ConnectionsManager.init(int, int, int, ...)}
     * returning {@code void} — the native connection setup that sends the fingerprint — or -1.
     */
    private static int indexOfInitCall(List<Instruction> instructions, int after) {
        for (int i = after; i < instructions.size(); i++) {
            Instruction instruction = instructions.get(i);
            Opcode opcode = instruction.getOpcode();
            if ((opcode != Opcode.INVOKE_VIRTUAL && opcode != Opcode.INVOKE_VIRTUAL_RANGE)
                    || !(instruction instanceof ReferenceInstruction reference)
                    || !(reference.getReference() instanceof MethodReference method)) continue;
            List<? extends CharSequence> parameters = method.getParameterTypes();
            if (method.getName().equals("init")
                    && method.getDefiningClass().equals(CONNECTIONS_MANAGER)
                    && method.getReturnType().equals("V")
                    && parameters.size() >= 3
                    && parameters.get(0).toString().equals("I")
                    && parameters.get(1).toString().equals("I")
                    && parameters.get(2).toString().equals("I"))
                return i;
        }
        return -1;
    }

    private SignInCertificatePatch() {}
}
