package app.telegrammorphe.patches;

import app.morphe.patcher.extensions.InstructionExtensions;
import app.morphe.patcher.patch.Option;
import app.morphe.patcher.patch.OptionKt;
import app.morphe.patcher.patch.Patch;
import app.morphe.patcher.patch.PatchDefinition;
import app.morphe.patcher.patch.PatchFunctionsKt;
import app.morphe.patcher.patch.PatchKt;
import app.morphe.patcher.util.Document;
import app.morphe.patcher.util.proxy.mutableTypes.MutableClass;
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod;
import com.android.tools.smali.dexlib2.Opcode;
import com.android.tools.smali.dexlib2.builder.BuilderInstruction;
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction21c;
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction31c;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.Method;
import com.android.tools.smali.dexlib2.iface.instruction.Instruction;
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import com.android.tools.smali.dexlib2.iface.reference.StringReference;
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableStringReference;
import kotlin.Unit;
import org.w3c.dom.Attr;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.NodeList;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.logging.Logger;

/**
 * Changes the package name (application ID) the app installs as, and the names derived from it,
 * the way a build with that application ID would have them.
 * <p>
 * For package {@code org.telegram.messenger.web} renamed to {@code org.telegram.messenger}:
 * <ul>
 * <li>the manifest's {@code package};</li>
 * <li>every manifest name that starts with the old package and a dot (provider authorities,
 *     permissions, actions, ...), e.g. {@code org.telegram.messenger.web.provider} becomes
 *     {@code org.telegram.messenger.provider};</li>
 * <li>the code: string constants that are the old package or start with it and a dot.
 *     Telegram has its provider names built in ({@code "org.telegram.messenger.web" + ".provider"}),
 *     so they must change along with the manifest. Code added by other patches is included: e.g.
 *     the signature spoof of "Fix Firebase after re-signing" only acts on the package it was
 *     given, which must be the package the app is installed as. So the code is renamed when
 *     every other patch has run.</li>
 * </ul>
 */
@SuppressWarnings("unused")
public final class ChangePackageNamePatch {
    private static final Logger LOG = Logger.getLogger(ChangePackageNamePatch.class.getName());

    // Universal (any app), so it must be off by default: enable it with -e "Change package name".
    public static final Patch changePackageNamePatch = PatchKt.patch(
            "Change package name",
            "Changes the package name the app installs as, and the provider, permission and other names derived from it.",
            false,
            (PatchDefinition patch) -> {
                Option<String> packageName = OptionKt.stringOption(patch, "packageName", null, null,
                        "Package name", "The new package name, e.g. org.telegram.messenger.",
                        true, (option, value) -> value != null
                                && value.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+"));

                String[] oldPackage = new String[1];
                patch.execute(() -> {
                    oldPackage[0] = renameManifest(packageName.getValue());
                    return Unit.INSTANCE;
                });
                // finalize runs after every patch has executed, so code added by patches is renamed too
                patch.finalize(() -> {
                    String name = packageName.getValue();
                    if (oldPackage[0] != null && !oldPackage[0].equals(name)) renameCode(oldPackage[0], name);
                    return Unit.INSTANCE;
                });
                return Unit.INSTANCE;
            });

    /** Renames the package and the derived names in the manifest, returns the old package. */
    private static String renameManifest(String name) {
        try (Document manifest = PatchFunctionsKt.document("AndroidManifest.xml")) {
            Element root = (Element) manifest.getElementsByTagName("manifest").item(0);
            String old = root.getAttribute("package");
            root.setAttribute("package", name);
            TreeSet<String> renamed = new TreeSet<>();
            NodeList elements = manifest.getElementsByTagName("*");
            for (int i = 0; i < elements.getLength(); i++) {
                NamedNodeMap attributes = elements.item(i).getAttributes();
                for (int j = 0; j < attributes.getLength(); j++) {
                    Attr attribute = (Attr) attributes.item(j);
                    // authorities may list several names, separated by ';'
                    String[] parts = attribute.getValue().split(";", -1);
                    boolean changed = false;
                    for (int k = 0; k < parts.length; k++) {
                        if (parts[k].startsWith(old + ".")) {
                            String to = name + parts[k].substring(old.length());
                            renamed.add(parts[k] + " -> " + to);
                            parts[k] = to;
                            changed = true;
                        }
                    }
                    if (changed) attribute.setValue(String.join(";", parts));
                }
            }
            LOG.info("Change package name: " + old + " -> " + name + " (manifest: " + renamed.size() + " names)");
            for (String r : renamed) LOG.info("  " + r);
            return old;
        }
    }

    /** Renames string constants that are the old package, or start with it and a dot. */
    private static void renameCode(String old, String name) {
        List<String> types = new ArrayList<>();
        PatchFunctionsKt.classDefForEach((ClassDef classDef) -> {
            for (Method method : classDef.getMethods()) {
                if (method.getImplementation() == null) continue;
                for (Instruction instruction : method.getImplementation().getInstructions()) {
                    if (renamed(instruction, old, name) != null) {
                        types.add(classDef.getType());
                        return Unit.INSTANCE;
                    }
                }
            }
            return Unit.INSTANCE;
        });

        int count = 0;
        for (String type : types) {
            MutableClass mutableClass = PatchFunctionsKt.mutableClassDefByOrNull(type);
            if (mutableClass == null) continue;
            for (MutableMethod method : mutableClass.getMethods()) {
                if (method.getImplementation() == null) continue;
                List<Instruction> instructions = new ArrayList<>();
                method.getImplementation().getInstructions().forEach(instructions::add);
                for (int i = 0; i < instructions.size(); i++) {
                    String to = renamed(instructions.get(i), old, name);
                    if (to == null) continue;
                    int register = ((OneRegisterInstruction) instructions.get(i)).getRegisterA();
                    ImmutableStringReference reference = new ImmutableStringReference(to);
                    BuilderInstruction replacement = instructions.get(i).getOpcode() == Opcode.CONST_STRING
                            ? new BuilderInstruction21c(Opcode.CONST_STRING, register, reference)
                            : new BuilderInstruction31c(Opcode.CONST_STRING_JUMBO, register, reference);
                    InstructionExtensions.INSTANCE.replaceInstruction(method, i, replacement);
                    count++;
                }
            }
        }
        LOG.info("Change package name: " + count + " string constants in " + types.size() + " classes");
    }

    /** The renamed string if the instruction loads the old package or a name under it, else null. */
    private static String renamed(Instruction instruction, String old, String name) {
        Opcode opcode = instruction.getOpcode();
        if (opcode != Opcode.CONST_STRING && opcode != Opcode.CONST_STRING_JUMBO) return null;
        String value = ((StringReference) ((ReferenceInstruction) instruction).getReference()).getString();
        if (value.equals(old)) return name;
        if (value.startsWith(old + ".")) return name + value.substring(old.length());
        return null;
    }

    private ChangePackageNamePatch() {}
}
