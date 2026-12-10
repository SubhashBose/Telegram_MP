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
import com.android.tools.smali.dexlib2.AccessFlags;
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.Method;
import com.android.tools.smali.dexlib2.iface.instruction.Instruction;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import com.android.tools.smali.dexlib2.iface.reference.MethodReference;
import com.android.tools.smali.dexlib2.iface.reference.StringReference;
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod;
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodParameter;
import kotlin.Unit;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Changes the defaults of HushTelegram's on/off settings (Settings › HushTelegram), so a fresh
 * install starts with them on or off as listed. A switch someone has already changed keeps its
 * value.
 * <p>
 * The option is a list of {@code key=true|false}, separated by commas, with the keys Hush stores
 * the settings under, e.g. {@code hushtelegram_hide_stories=false}. Every Hush setting goes through
 * the main constructor of {@code app.hushtelegram.extension.shared.settings.Setting}; the patch adds
 * a static method to that class that returns the new default for a listed key, and calls it at the
 * start of that constructor. It runs when every other patch has run, as Hush's code is only in the
 * app by then, and fails if a key is not a HushTelegram setting, so a key Hush renames is noticed.
 */
@SuppressWarnings("unused")
public final class HushSettingDefaultsPatch {
    private static final Logger LOG = Logger.getLogger(HushSettingDefaultsPatch.class.getName());

    private static final String SETTING = "Lapp/hushtelegram/extension/shared/settings/Setting;";
    private static final String HELPER = "telegramMorpheDefault";
    private static final String KEY = "[a-z0-9_]+";

    public static final Patch hushSettingDefaultsPatch = PatchKt.patch(
            "HushTelegram setting defaults",
            "Changes which HushTelegram settings start on and which start off.",
            false,
            (PatchDefinition patch) -> {
                Option<String> defaults = OptionKt.stringOption(patch, "defaults", null, null,
                        "Defaults", "key=true|false, separated by commas, e.g. hushtelegram_hide_stories=false.",
                        true, (option, value) -> value != null && !value.isBlank() && parse(value) != null);

                patch.finalize(() -> {
                    apply(parse(defaults.getValue()));
                    return Unit.INSTANCE;
                });
                return Unit.INSTANCE;
            });

    /** key → default, in the order given; null if the text isn't a valid list. */
    private static Map<String, Boolean> parse(String text) {
        Map<String, Boolean> map = new LinkedHashMap<>();
        for (String entry : text.split(",")) {
            entry = entry.trim();
            if (entry.isEmpty()) continue;
            String[] kv = entry.split("=", -1);
            if (kv.length != 2) return null;
            String key = kv[0].trim(), value = kv[1].trim();
            if (!key.matches(KEY) || !(value.equals("true") || value.equals("false"))) return null;
            map.put(key, Boolean.valueOf(value));
        }
        return map.isEmpty() ? null : map;
    }

    private static void apply(Map<String, Boolean> defaults) {
        MutableClass setting = PatchFunctionsKt.mutableClassDefByOrNull(SETTING);
        if (setting == null) throw new IllegalStateException("HushTelegram's settings are not in the app: patch with the HushTelegram bundle");

        // every key must be a setting key in Hush's code (a const-string in its settings classes)
        Set<String> known = new HashSet<>();
        PatchFunctionsKt.classDefForEach((ClassDef classDef) -> {
            if (!classDef.getType().startsWith("Lapp/hushtelegram/")) return Unit.INSTANCE;
            for (Method method : classDef.getMethods()) {
                if (method.getImplementation() == null) continue;
                for (Instruction instruction : method.getImplementation().getInstructions())
                    if (instruction instanceof ReferenceInstruction r && r.getReference() instanceof StringReference s
                            && defaults.containsKey(s.getString()))
                        known.add(s.getString());
            }
            return Unit.INSTANCE;
        });
        Set<String> unknown = new HashSet<>(defaults.keySet());
        unknown.removeAll(known);
        if (!unknown.isEmpty()) throw new IllegalStateException("not HushTelegram settings: " + unknown);

        // the main constructor: the one that calls Object.<init>, the others call it
        MutableMethod constructor = null;
        int superCall = -1;
        for (MutableMethod method : setting.getMethods()) {
            if (!method.getName().equals("<init>") || method.getImplementation() == null) continue;
            int i = 0;
            for (Instruction instruction : method.getImplementation().getInstructions()) {
                if (instruction instanceof ReferenceInstruction r && r.getReference() instanceof MethodReference m
                        && m.getName().equals("<init>") && m.getDefiningClass().equals("Ljava/lang/Object;")) {
                    constructor = method;
                    superCall = i;
                    break;
                }
                i++;
            }
        }
        if (constructor == null || constructor.getParameterTypes().size() < 2
                || !constructor.getParameterTypes().get(0).toString().equals("Ljava/lang/String;")
                || !constructor.getParameterTypes().get(1).toString().equals("Ljava/lang/Object;"))
            throw new IllegalStateException("HushTelegram's Setting constructor is not (String key, Object defaultValue, ...)");

        // static Object telegramMorpheDefault(String key, Object defaultValue)
        StringBuilder smali = new StringBuilder();
        int n = 0;
        for (Map.Entry<String, Boolean> entry : defaults.entrySet()) {
            smali.append("const-string v0, \"").append(entry.getKey()).append("\"\n")
                    .append("invoke-virtual {v0, p0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z\n")
                    .append("move-result v0\n")
                    .append("if-eqz v0, :next").append(n).append('\n')
                    .append("sget-object p1, Ljava/lang/Boolean;->").append(entry.getValue() ? "TRUE" : "FALSE")
                    .append(":Ljava/lang/Boolean;\n")
                    .append("return-object p1\n")
                    .append(":next").append(n++).append('\n');
        }
        smali.append("return-object p1\n");
        MutableMethod helper = MutableMethod.Companion.toMutable(new ImmutableMethod(
                SETTING, HELPER,
                List.of(new ImmutableMethodParameter("Ljava/lang/String;", null, null),
                        new ImmutableMethodParameter("Ljava/lang/Object;", null, null)),
                "Ljava/lang/Object;",
                AccessFlags.PUBLIC.getValue() | AccessFlags.STATIC.getValue(),
                null, null,
                new MutableMethodImplementation(3)));
        InstructionExtensions.INSTANCE.addInstructions(helper, 0, smali.toString());
        setting.getMethods().add(helper);

        // after the Object.<init> call: defaultValue = telegramMorpheDefault(key, defaultValue)
        InstructionExtensions.INSTANCE.addInstructions(constructor, superCall + 1,
                "invoke-static {p1, p2}, " + SETTING + "->" + HELPER + "(Ljava/lang/String;Ljava/lang/Object;)Ljava/lang/Object;\n"
                        + "move-result-object p2\n");

        for (Map.Entry<String, Boolean> entry : defaults.entrySet())
            LOG.info("HushTelegram setting defaults: " + entry.getKey() + " = " + (entry.getValue() ? "on" : "off"));
    }

    private HushSettingDefaultsPatch() {}
}
