package dev.itsdropper.vantaboost.entity;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the game's entity vertex shader into an instanced one. The vanilla body is kept, so
 * lighting, fog and resource pack edits still apply; only where its inputs come from changes.
 */
public final class EntityShaderPatch {
    /** uvec4 entries in one uniform block: 16 KiB, the size every OpenGL 3.3 driver supports. */
    public static final int BLOCK_VECTORS = 1024;

    private static final String[][] INPUTS = {
            {"vec3", "Position", "in vec3 VbPosition;\nvec3 Position;"},
            {"vec4", "Color", "vec4 Color;"},
            {"ivec2", "UV1", "ivec2 UV1;"},
            {"ivec2", "UV2", "ivec2 UV2;"},
            {"vec3", "Normal", "in vec3 VbNormal;\nvec3 Normal;"},
    };
    private static final Pattern MAIN = Pattern.compile("\\bvoid\\s+main\\s*\\(\\s*(void)?\\s*\\)");

    private static final String INSTANCED_MAIN = """

            in ivec2 VbPart;
            layout(std140) uniform VbInstances {
                uvec4 vbData[%d];
            };

            void main() {
                int base = 1 + gl_InstanceID * int(vbData[0].x);
                uvec4 head = vbData[base];
                int row = base + 1 + VbPart.x * 3;
                vec4 r0 = uintBitsToFloat(vbData[row]);
                vec4 r1 = uintBitsToFloat(vbData[row + 1]);
                vec4 r2 = uintBitsToFloat(vbData[row + 2]);
                vec4 local = vec4(VbPosition, 1.0);
                Position = vec3(dot(r0, local), dot(r1, local), dot(r2, local));
                vec3 turned = vec3(dot(r0.xyz, VbNormal), dot(r1.xyz, VbNormal), dot(r2.xyz, VbNormal));
                Normal = dot(turned, turned) > 0.0 ? normalize(turned) : turned;
                uint tint = head.z;
                Color = vec4(float((tint >> 16u) & 255u), float((tint >> 8u) & 255u),
                        float(tint & 255u), float(tint >> 24u)) / 255.0;
                UV1 = ivec2(int(head.y & 65535u), int(head.y >> 16u));
                UV2 = ivec2(int(head.x & 65535u), int(head.x >> 16u));
                vbVanillaMain();
            }
            """.formatted(BLOCK_VECTORS);

    private EntityShaderPatch() {
    }

    /** Returns null when the shader is not shaped as expected, for example after a resource pack rewrite. */
    public static String patch(String source) {
        if (source == null) {
            return null;
        }
        String result = source;
        for (String[] input : INPUTS) {
            Pattern declaration = Pattern.compile("\\bin\\s+" + input[0] + "\\s+" + input[1] + "\\s*;");
            result = replaceOnce(result, declaration, input[2]);
            if (result == null) {
                return null;
            }
        }
        result = replaceOnce(result, MAIN, "void vbVanillaMain()");
        return result == null ? null : result + INSTANCED_MAIN;
    }

    private static String replaceOnce(String source, Pattern pattern, String replacement) {
        Matcher matcher = pattern.matcher(source);
        if (!matcher.find()) {
            return null;
        }
        String result = source.substring(0, matcher.start()) + replacement + source.substring(matcher.end());
        return matcher.find() ? null : result;
    }
}
