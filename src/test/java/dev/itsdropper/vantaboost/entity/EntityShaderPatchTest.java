package dev.itsdropper.vantaboost.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class EntityShaderPatchTest {
    private static final String SHADER = """
            #version 330
            in vec3 Position;
            in vec4 Color;
            in vec2 UV0;
            in ivec2 UV1;
            in ivec2 UV2;
            in vec3 Normal;
            void main() {
                gl_Position = vec4(Position, 1.0);
            }
            """;

    @Test
    void movesTheInputsAndKeepsTheBody() {
        String patched = EntityShaderPatch.patch(SHADER);
        assertTrue(patched.startsWith("#version 330"));
        assertTrue(patched.contains("in vec3 VbPosition;\nvec3 Position;"));
        assertTrue(patched.contains("void vbVanillaMain() {\n    gl_Position = vec4(Position, 1.0);"));
        assertEquals(1, patched.split("void main\\(\\)", -1).length - 1);
    }

    @Test
    void refusesAShaderItDoesNotUnderstand() {
        assertNull(EntityShaderPatch.patch(null));
        assertNull(EntityShaderPatch.patch(SHADER.replace("in vec4 Color;", "in vec4 Tint;")));
        assertNull(EntityShaderPatch.patch(SHADER + "\nvoid main() {}"));
    }
}
