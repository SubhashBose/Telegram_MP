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
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction31i;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.Method;
import com.android.tools.smali.dexlib2.iface.instruction.Instruction;
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction;
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction;
import kotlin.Unit;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Gives the app a home screen icon of its own: Telegram's paper plane, white, over a gradient of
 * two colors (violet by default), so the patched app is easy to tell from the official one.
 * <p>
 * Everything is drawn with XML (a gradient shape and Telegram's own plane path), so it is sharp
 * at every density and needs no pictures:
 * <ul>
 * <li>Android 8 and up: an adaptive icon (the launcher picks the shape: circle, squircle, ...);</li>
 * <li>Android 13 and up: a themed (monochrome) icon, the plane alone;</li>
 * <li>older launchers: a round badge.</li>
 * </ul>
 * The application and Telegram's default launcher entry point at it. An alternate icon picked in
 * Telegram's settings keeps its own look.
 * <p>
 * Telegram tints its notifications with its own blue, set in code. That tint is left alone unless
 * {@code notificationColor} is set: Android also fills the letter avatars of contacts without a photo
 * with it, and on newer Android the badge on a notification is the launcher icon anyway.
 */
@SuppressWarnings("unused")
public final class LauncherIconPatch {
    private static final Logger LOG = Logger.getLogger(LauncherIconPatch.class.getName());

    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String ICON = "tm_launcher";
    private static final String ICON_REFERENCE = "@mipmap/" + ICON;
    private static final String DEFAULT_ICON = "org.telegram.messenger.DefaultIcon";
    private static final String COLOR = "#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?";

    /**
     * Telegram's blues as notification colors: 0xff11acfa for messages (NotificationsController's
     * setColor, inlined into the builder), 0xff2ca5e0 for calls (VoIPService and friends). Neither
     * is used for anything else in Telegram.
     */
    private static final int[] TELEGRAM_NOTIFICATION_COLORS = {0xff11acfa, 0xff2ca5e0};

    /** Telegram's plane (its themed icon, drawable/icon_plane), in a 90 x 90 box. */
    private static final String PLANE = "M30.3652 44.5699C38.1874 41.1615 43.4013 38.9115 46.0124 37.8254C53.4624 34.7226 55.0096 34.1838 56.0179 34.1671C56.2402 34.1643 56.7374 34.2171 57.0596 34.4782C57.329 34.7004 57.404 34.9976 57.4402 35.206C57.4763 35.4143 57.5207 35.8921 57.4846 36.2643C57.0818 40.5088 55.3346 50.8143 54.4457 55.5699C54.0707 57.581 53.329 58.256 52.6124 58.3227C51.054 58.4643 49.8707 57.2921 48.3624 56.3004C46.0013 54.7532 44.6679 53.7865 42.3763 52.2754C39.7263 50.5282 41.4429 49.5699 42.954 48.0004C43.3485 47.5893 50.2124 41.3393 50.3457 40.7726C50.3624 40.7004 50.3763 40.4365 50.2207 40.2977C50.0624 40.1588 49.8318 40.206 49.6652 40.2449C49.429 40.2977 45.6568 42.7921 38.3485 47.731C37.279 48.4671 36.3068 48.8254 35.4402 48.806C34.4818 48.7865 32.6374 48.2643 31.2679 47.8171C29.5874 47.2726 28.5013 46.9893 28.6179 46.0615C28.679 45.5782 29.2624 45.081 30.3652 44.5699Z";

    public static final Patch launcherIconPatch = PatchKt.patch(
            "Custom launcher icon",
            "Replaces the home screen icon with Telegram's plane over a gradient of your colors (violet by default), "
                    + "with a themed icon on Android 13 and up.",
            false,
            (PatchDefinition patch) -> {
                Option<String> topColor = OptionKt.stringOption(patch, "topColor", "#9B7BFF", null,
                        "Top color", "The gradient's color at the top, #RRGGBB.",
                        true, (option, value) -> value != null && value.matches(COLOR));
                Option<String> bottomColor = OptionKt.stringOption(patch, "bottomColor", "#6A3DE8", null,
                        "Bottom color", "The gradient's color at the bottom, #RRGGBB.",
                        true, (option, value) -> value != null && value.matches(COLOR));
                Option<String> notificationColor = OptionKt.stringOption(patch, "notificationColor", null, null,
                        "Notification color", "The tint of notifications (also the letter avatars of contacts without a photo), #RRGGBB. Default: Telegram's blue.",
                        false, (option, value) -> value == null || value.isEmpty() || value.matches(COLOR));
                patch.execute(() -> {
                    apply(topColor.getValue(), bottomColor.getValue());
                    String tint = notificationColor.getValue();
                    if (tint != null && !tint.isEmpty()) recolorNotifications(tint);
                    return Unit.INSTANCE;
                });
                return Unit.INSTANCE;
            });

    private static void apply(String top, String bottom) {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("drawable/" + ICON + "_background.xml", background(top, bottom));
        files.put("drawable/" + ICON + "_plane.xml", plane(90, 0));
        files.put("drawable/" + ICON + "_badge_plane.xml", plane(60, -15));
        files.put("mipmap/" + ICON + ".xml", badge(top, bottom));
        files.put("mipmap-anydpi-v26/" + ICON + ".xml", adaptive());

        // Patcher 2 decodes only the files a patch asks for, so ask before checking they are new.
        for (String path : files.keySet()) PatchFunctionsKt.decode(new String[]{"res/" + path}, null);
        File res = PatchFunctionsKt.resourceFile("res", false);
        if (!res.isDirectory()) throw new IllegalStateException("Custom launcher icon: Telegram's resources weren't decoded.");
        for (String path : files.keySet()) {
            if (new File(res, path).exists()) throw new IllegalStateException("Custom launcher icon: res/" + path + " already exists.");
        }

        try (Document manifest = PatchFunctionsKt.document("AndroidManifest.xml")) {
            Element application = (Element) manifest.getElementsByTagName("application").item(0);
            if (application == null || !application.hasAttribute("android:icon")) {
                throw new IllegalStateException("Custom launcher icon: the manifest's application has no icon to replace.");
            }
            Element defaultIcon = null;
            NodeList aliases = manifest.getElementsByTagName("activity-alias");
            for (int i = 0; i < aliases.getLength(); i++) {
                Element alias = (Element) aliases.item(i);
                if (DEFAULT_ICON.equals(alias.getAttribute("android:name"))) defaultIcon = alias;
            }
            if (defaultIcon == null) throw new IllegalStateException("Custom launcher icon: Telegram's default launcher entry " + DEFAULT_ICON + " is missing.");

            for (Map.Entry<String, String> file : files.entrySet()) {
                File out = new File(res, file.getKey());
                out.getParentFile().mkdirs();
                Files.write(out.toPath(), file.getValue().getBytes(StandardCharsets.UTF_8));
            }
            for (String attribute : new String[]{"android:icon", "android:roundIcon"}) {
                application.setAttribute(attribute, ICON_REFERENCE);
                if (defaultIcon.hasAttribute(attribute)) defaultIcon.setAttribute(attribute, ICON_REFERENCE);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Custom launcher icon: could not write the icon: " + e.getMessage());
        }
        LOG.info("Custom launcher icon: plane over " + top + " -> " + bottom);
    }

    /** Replaces Telegram's notification blues, wherever the code loads them, with [color]. */
    private static void recolorNotifications(String color) {
        String hex = color.substring(1);
        int argb = (int) Long.parseLong(hex.length() == 6 ? "FF" + hex : hex, 16);

        List<String> types = new ArrayList<>();
        PatchFunctionsKt.classDefForEach((ClassDef classDef) -> {
            for (Method method : classDef.getMethods()) {
                if (method.getImplementation() == null) continue;
                for (Instruction instruction : method.getImplementation().getInstructions()) {
                    if (isTelegramBlue(instruction)) {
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
                    if (!isTelegramBlue(instructions.get(i))) continue;
                    int register = ((OneRegisterInstruction) instructions.get(i)).getRegisterA();
                    InstructionExtensions.INSTANCE.replaceInstruction(method, i,
                            new BuilderInstruction31i(Opcode.CONST, register, argb));
                    count++;
                }
            }
        }
        if (count == 0) LOG.warning("Custom launcher icon: Telegram's notification blue wasn't found; notifications keep it.");
        else LOG.info("Custom launcher icon: notification color " + color + " (" + count + " places in " + types.size() + " classes)");
    }

    private static boolean isTelegramBlue(Instruction instruction) {
        Opcode opcode = instruction.getOpcode();
        if (opcode != Opcode.CONST && opcode != Opcode.CONST_HIGH16) return false;
        int value = ((NarrowLiteralInstruction) instruction).getNarrowLiteral();
        for (int blue : TELEGRAM_NOTIFICATION_COLORS) if (value == blue) return true;
        return false;
    }

    /** The adaptive icon's background: the gradient, top to bottom, over the whole square. */
    private static String background(String top, String bottom) {
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<shape xmlns:android=\"" + ANDROID + "\" android:shape=\"rectangle\">\n"
                + "    <gradient android:angle=\"270\" android:startColor=\"" + top + "\" android:endColor=\"" + bottom + "\" />\n"
                + "</shape>\n";
    }

    /**
     * The white plane. In a 90-unit box it sits where Telegram's own icon has it, inside the part of
     * an adaptive icon every launcher shape shows; a 60-unit box moved by -15 crops to that part.
     */
    private static String plane(int box, int shift) {
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<vector xmlns:android=\"" + ANDROID + "\" android:width=\"108dp\" android:height=\"108dp\""
                + " android:viewportWidth=\"" + box + "\" android:viewportHeight=\"" + box + "\">\n"
                + "    <group android:translateX=\"" + shift + "\" android:translateY=\"" + shift + "\">\n"
                + "        <path android:fillColor=\"#FFFFFFFF\" android:fillType=\"evenOdd\" android:pathData=\"" + PLANE + "\" />\n"
                + "    </group>\n"
                + "</vector>\n";
    }

    /** For launchers older than Android 8: a round badge, the gradient with the plane on it. */
    private static String badge(String top, String bottom) {
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<layer-list xmlns:android=\"" + ANDROID + "\">\n"
                + "    <item>\n"
                + "        <shape android:shape=\"oval\">\n"
                + "            <gradient android:angle=\"270\" android:startColor=\"" + top + "\" android:endColor=\"" + bottom + "\" />\n"
                + "        </shape>\n"
                + "    </item>\n"
                + "    <item android:drawable=\"@drawable/" + ICON + "_badge_plane\" />\n"
                + "</layer-list>\n";
    }

    private static String adaptive() {
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<adaptive-icon xmlns:android=\"" + ANDROID + "\">\n"
                + "    <background android:drawable=\"@drawable/" + ICON + "_background\" />\n"
                + "    <foreground android:drawable=\"@drawable/" + ICON + "_plane\" />\n"
                + "    <monochrome android:drawable=\"@drawable/" + ICON + "_plane\" />\n"
                + "</adaptive-icon>\n";
    }

    private LauncherIconPatch() {}
}
