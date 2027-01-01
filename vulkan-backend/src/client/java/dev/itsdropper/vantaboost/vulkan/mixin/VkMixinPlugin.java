package dev.itsdropper.vantaboost.vulkan.mixin;

import java.util.List;
import java.util.Set;

import net.fabricmc.loader.api.FabricLoader;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** Attempts Vulkan on every client launch and redirects GL window/state calls when preflight succeeds. */
public final class VkMixinPlugin implements IMixinConfigPlugin {
    private static final Logger LOGGER = LoggerFactory.getLogger("vantaboost-vulkan");
    private static final String SODIUM_SYNC_MIXIN =
            "dev.itsdropper.vantaboost.vulkan.mixin.sodium.SodiumPostRenderMixin";
    private static final String SODIUM_RENDER_SYSTEM_MIXIN =
            "dev.itsdropper.vantaboost.vulkan.mixin.sodium.SodiumRenderSystemMixin";
    private static final String VK_BOOT_OWNER = "dev/itsdropper/vantaboost/vulkan/VkBoot";
    private static final String SYNC_COMPAT_OWNER =
            "dev/itsdropper/vantaboost/vulkan/compat/SodiumSyncCompat";
    private static final String RENDER_DEVICE_MIXIN =
            "dev.itsdropper.vantaboost.vulkan.mixin.sodium.RedirectRenderDeviceMixin";
    private static final String GL_BUFFER_MIXIN =
            "dev.itsdropper.vantaboost.vulkan.mixin.sodium.RedirectGlBufferMixin";
    private static final String TEXEL_BUFFER_MIXIN =
            "dev.itsdropper.vantaboost.vulkan.mixin.sodium.RedirectTexelBufferMixin";
    private static final String UNIFORM_BUFFER_MIXIN =
            "dev.itsdropper.vantaboost.vulkan.mixin.sodium.RedirectUniformBufferMixin";
    private static final String GL_BUFFER_ACCESSOR_OWNER = "net/caffeinemc/mods/sodium/mixin/core/GlBufferAccessor";
    private static final String GL_STATE_OWNER = "com/mojang/blaze3d/opengl/GlStateManager";
    private static final String GL46C_OWNER = "org/lwjgl/opengl/GL46C";
    private static final String CONFIG_MIXIN =
            "dev.itsdropper.vantaboost.vulkan.mixin.sodium.RedirectSodiumConfigMixin";
    private static final String GL20C_OWNER = "org/lwjgl/opengl/GL20C";
    private static final String VK_SODIUM_OWNER = "dev/itsdropper/vantaboost/vulkan/VkSodium";
    private static final String GL_RENDER_DEVICE_OWNER =
            "net/caffeinemc/mods/sodium/client/gl/device/GLRenderDevice";
    private static final String SODIUM_RENDER_DEVICE_DESC =
            "()Lnet/caffeinemc/mods/sodium/client/gl/device/RenderDevice;";
    private boolean enabled;

    @Override public void onLoad(String mixinPackage) {
        FabricLoader loader = FabricLoader.getInstance();
        boolean irisLoaded = loader.isModLoaded("iris");
        String sodiumVersion = loader.getModContainer("sodium")
                .map(container -> container.getMetadata().getVersion().getFriendlyString())
                .orElse(null);
        enabled = VulkanCompatibility.isBackendAllowed(irisLoaded, sodiumVersion);
        if (irisLoaded) {
            LOGGER.info("Iris detected: keeping Minecraft on OpenGL so Iris shader packs remain available; Vulkan backend redirects are disabled.");
        } else if (sodiumVersion != null && !enabled) {
            LOGGER.warn("Sodium {} is installed: the Vulkan terrain adapter supports only Sodium 0.9.2 and 0.9.4 on this Minecraft version. Keeping Minecraft on OpenGL.", sodiumVersion);
        }
        if (enabled && System.getProperty("org.lwjgl.system.stackSize") == null) {
            System.setProperty("org.lwjgl.system.stackSize", "512");
        }
    }

    @Override public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return enabled && (!mixinClassName.contains(".mixin.sodium.") || FabricLoader.getInstance().isModLoaded("sodium"));
    }

    /**
     * Sodium injects preRender/postRender handlers into Minecraft. Its generated
     * handler names cannot be targeted reliably during another mixin's prepare
     * phase. This priority-2000 marker runs after Sodium's default-priority
     * MinecraftMixin, so postApply can rewrite the GL sync calls in those handlers.
     */
    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        if (RENDER_DEVICE_MIXIN.equals(mixinClassName)) {
            redirectSodiumRenderDevice(targetClass);
            return;
        }
        if (GL_BUFFER_MIXIN.equals(mixinClassName)) {
            redirectSodiumBufferAllocation(targetClass);
            return;
        }
        if (TEXEL_BUFFER_MIXIN.equals(mixinClassName)) {
            redirectSodiumTexelBuffer(targetClass);
            return;
        }
        if (UNIFORM_BUFFER_MIXIN.equals(mixinClassName)) {
            redirectSodiumBufferNames(targetClass);
            return;
        }
        if (CONFIG_MIXIN.equals(mixinClassName)) {
            redirectSodiumCapabilities(targetClass);
            return;
        }
        if (SODIUM_RENDER_SYSTEM_MIXIN.equals(mixinClassName)) {
            redirectSodiumWglContextReads(targetClass);
            return;
        }
        if (!SODIUM_SYNC_MIXIN.equals(mixinClassName)) {
            return;
        }

        int fenceCalls = 0;
        int clientWaitCalls = 0;
        int deleteCalls = 0;
        for (MethodNode method : targetClass.methods) {
            boolean preRender = method.name.contains("$sodium$preRender");
            boolean postRender = method.name.contains("$sodium$postRender");
            if (!preRender && !postRender) {
                continue;
            }

            for (AbstractInsnNode instruction = method.instructions.getFirst();
                    instruction != null;) {
                AbstractInsnNode next = instruction.getNext();
                if (instruction instanceof MethodInsnNode call
                        && call.getOpcode() == Opcodes.INVOKESTATIC
                        && "org/lwjgl/opengl/GL32C".equals(call.owner)) {
                    if (postRender && "glFenceSync".equals(call.name) && "(II)J".equals(call.desc)) {
                        method.instructions.set(call, compatibilityCall("glFenceSync", call.desc));
                        fenceCalls++;
                    } else if (preRender && "glClientWaitSync".equals(call.name)
                            && "(JIJ)I".equals(call.desc)) {
                        method.instructions.set(call, compatibilityCall("glClientWaitSync", call.desc));
                        clientWaitCalls++;
                    } else if (preRender && "glDeleteSync".equals(call.name) && "(J)V".equals(call.desc)) {
                        method.instructions.set(call, compatibilityCall("glDeleteSync", call.desc));
                        deleteCalls++;
                    }
                }
                instruction = next;
            }
        }

        if (fenceCalls != 1 || clientWaitCalls != 1 || deleteCalls != 1) {
            throw new IllegalStateException("Expected to bridge Sodium's three GL sync calls, "
                    + "but found glFenceSync=" + fenceCalls + ", glClientWaitSync=" + clientWaitCalls
                    + ", glDeleteSync=" + deleteCalls
                    + ". Refusing to start with unbridged Sodium synchronization.");
        }

        LOGGER.info("Bridged Sodium's GL fence calls: OpenGL launches retain native GL sync; "
                + "Vulkan launches use no-op fence tokens backed by VkStream's timeline semaphore.");
    }

    /**
     * Sodium eagerly constructs GLRenderDevice from RenderDevice.<clinit>.
     * That constructor queries GL capabilities, which do not exist with our
     * GLFW_NO_API Vulkan window. Route the singleton through the backend
     * factory, preserving GLRenderDevice when Vulkan did not initialize.
     */
    private static void redirectSodiumRenderDevice(ClassNode targetClass) {
        int replacements = 0;
        for (MethodNode method : targetClass.methods) {
            if (!"<clinit>".equals(method.name)) {
                continue;
            }

            for (AbstractInsnNode instruction = method.instructions.getFirst();
                    instruction != null;) {
                AbstractInsnNode next = instruction.getNext();
                if (instruction instanceof TypeInsnNode allocation
                        && allocation.getOpcode() == Opcodes.NEW
                        && GL_RENDER_DEVICE_OWNER.equals(allocation.desc)) {
                    AbstractInsnNode duplicate = allocation.getNext();
                    AbstractInsnNode constructor = duplicate == null ? null : duplicate.getNext();
                    if (!(duplicate instanceof InsnNode dup) || dup.getOpcode() != Opcodes.DUP
                            || !(constructor instanceof MethodInsnNode init)
                            || init.getOpcode() != Opcodes.INVOKESPECIAL
                            || !GL_RENDER_DEVICE_OWNER.equals(init.owner)
                            || !"<init>".equals(init.name) || !"()V".equals(init.desc)) {
                        throw new IllegalStateException("Sodium GLRenderDevice constructor bytecode changed in "
                                + targetClass.name);
                    }

                    method.instructions.remove(allocation);
                    method.instructions.remove(duplicate);
                    method.instructions.set(init, new MethodInsnNode(Opcodes.INVOKESTATIC,
                            "dev/itsdropper/vantaboost/vulkan/VkSodium",
                            "createRenderDevice", SODIUM_RENDER_DEVICE_DESC, false));
                    replacements++;
                }
                instruction = next;
            }
        }

        if (replacements != 1) {
            throw new IllegalStateException("Expected exactly one eager GLRenderDevice allocation in "
                    + targetClass.name + " but redirected " + replacements
                    + ". Refusing to initialize Sodium against a Vulkan-only window.");
        }
        LOGGER.info("Redirected Sodium RenderDevice initialization through VantaBoost's Vulkan-aware device factory.");
    }

    /**
     * GlBuffer allocates its integer identity in its constructor with
     * GL20C.glGenBuffers(). SodiumCommands stores Vulkan allocations separately,
     * so this value is only an identity key there. Keep native GL allocation on
     * OpenGL launches, but generate a harmless unique key on Vulkan launches.
     */
    private static void redirectSodiumBufferAllocation(ClassNode targetClass) {
        int replacements = 0;
        for (MethodNode method : targetClass.methods) {
            if (!"<init>".equals(method.name)) {
                continue;
            }

            for (AbstractInsnNode instruction = method.instructions.getFirst();
                    instruction != null;) {
                AbstractInsnNode next = instruction.getNext();
                if (instruction instanceof MethodInsnNode call
                        && call.getOpcode() == Opcodes.INVOKESTATIC
                        && GL20C_OWNER.equals(call.owner)
                        && "glGenBuffers".equals(call.name)
                        && "()I".equals(call.desc)) {
                    method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC,
                            VK_SODIUM_OWNER, "genBuffer", "()I", false));
                    replacements++;
                }
                instruction = next;
            }
        }

        if (replacements != 1) {
            throw new IllegalStateException("Expected exactly one GL20C.glGenBuffers call in "
                    + targetClass.name + " constructor but redirected " + replacements
                    + ". Refusing to construct Sodium buffers without a Vulkan-safe identity.");
        }
        LOGGER.info("Redirected Sodium GlBuffer identity allocation through VantaBoost's Vulkan-aware buffer factory.");
    }

    /**
     * Sodium's video settings evaluate OpenGL capability flags while creating
     * the No Error Context option. A Vulkan-only window has no current GL
     * context, so GL.getCapabilities() throws when the page is opened.
     * VkSodium returns an empty capability set for Vulkan and delegates to
     * LWJGL unchanged on an OpenGL launch.
     */
    private static void redirectSodiumCapabilities(ClassNode targetClass) {
        final String descriptor = "()Lorg/lwjgl/opengl/GLCapabilities;";
        int replacements = 0;
        for (MethodNode method : targetClass.methods) {
            for (AbstractInsnNode instruction = method.instructions.getFirst();
                    instruction != null;) {
                AbstractInsnNode next = instruction.getNext();
                if (instruction instanceof MethodInsnNode call
                        && call.getOpcode() == Opcodes.INVOKESTATIC
                        && "org/lwjgl/opengl/GL".equals(call.owner)
                        && "getCapabilities".equals(call.name)
                        && descriptor.equals(call.desc)) {
                    method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC,
                            VK_SODIUM_OWNER, "capabilities", descriptor, false));
                    replacements++;
                }
                instruction = next;
            }
        }

        if (replacements != 1) {
            throw new IllegalStateException("Expected exactly one GL.getCapabilities call in "
                    + targetClass.name + " but redirected " + replacements
                    + ". Refusing to expose Sodium video settings to a Vulkan-only window.");
        }
        LOGGER.info("Redirected Sodium video-settings capability checks to VantaBoost's Vulkan-safe provider.");
    }

    /**
     * Sodium checks for a replaced WGL context from its preSwapBuffers
     * callback. On Vulkan, WGL always reports NULL, so Sodium mistakes every
     * frame for the first frame and repeats its post-launch checks and native
     * module scan. Route both reads through VkBoot, which returns a stable
     * non-null sentinel while the Vulkan device is active and delegates to WGL
     * unchanged for OpenGL launches.
     */
    static void redirectSodiumWglContextReads(ClassNode targetClass) {
        final String wglOwner = "org/lwjgl/opengl/WGL";
        final String descriptor = "(Ljava/nio/IntBuffer;)J";
        int replacements = 0;
        for (MethodNode method : targetClass.methods) {
            if (!method.name.contains("preSwapBuffers")) {
                continue;
            }

            for (AbstractInsnNode instruction = method.instructions.getFirst();
                    instruction != null;) {
                AbstractInsnNode next = instruction.getNext();
                if (instruction instanceof MethodInsnNode call
                        && call.getOpcode() == Opcodes.INVOKESTATIC
                        && wglOwner.equals(call.owner)
                        && "wglGetCurrentContext".equals(call.name)
                        && descriptor.equals(call.desc)) {
                    call.owner = VK_BOOT_OWNER;
                    call.name = "wglGetCurrentContext";
                    replacements++;
                }
                instruction = next;
            }
        }

        if (replacements != 2) {
            throw new IllegalStateException("Expected exactly two WGL context reads in Sodium's "
                    + "preSwapBuffers callback but redirected " + replacements
                    + ". Refusing to repeat OpenGL post-launch checks on Vulkan.");
        }
        LOGGER.info("Made Sodium's WGL context check Vulkan-aware; OpenGL context tracking remains unchanged.");
    }

    /** Sodium's buffer texture: its four OpenGL calls go to VkSodium, which forwards them on OpenGL. */
    static void redirectSodiumTexelBuffer(ClassNode targetClass) {
        int replacements = 0;
        for (MethodNode method : targetClass.methods) {
            for (AbstractInsnNode instruction : method.instructions.toArray()) {
                if (!(instruction instanceof MethodInsnNode call) || call.getOpcode() != Opcodes.INVOKESTATIC) {
                    continue;
                }
                String replacement = null;
                if (GL_STATE_OWNER.equals(call.owner)) {
                    replacement = "_genTexture".equals(call.name) ? "genTexture"
                            : "_deleteTexture".equals(call.name) ? "deleteTexture" : null;
                } else if (GL46C_OWNER.equals(call.owner)) {
                    replacement = "glBindTexture".equals(call.name) ? "bindTexture"
                            : "glTexBuffer".equals(call.name) ? "texBuffer" : null;
                }
                if (replacement != null) {
                    method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, VK_SODIUM_OWNER,
                            replacement, call.desc, false));
                    replacements++;
                }
            }
        }
        requireReplacements(targetClass, "buffer texture calls", 4, replacements);
    }

    /** Sodium casts game buffers to OpenGL ones to read their names, which a Vulkan buffer isn't. */
    static void redirectSodiumBufferNames(ClassNode targetClass) {
        int replacements = 0;
        for (MethodNode method : targetClass.methods) {
            for (AbstractInsnNode instruction : method.instructions.toArray()) {
                if (instruction instanceof MethodInsnNode call && GL_BUFFER_ACCESSOR_OWNER.equals(call.owner)
                        && "sodium$getHandle".equals(call.name)) {
                    AbstractInsnNode cast = call.getPrevious();
                    if (!(cast instanceof TypeInsnNode type) || type.getOpcode() != Opcodes.CHECKCAST
                            || !GL_BUFFER_ACCESSOR_OWNER.equals(type.desc)) {
                        throw new IllegalStateException("Sodium's buffer name lookup changed in " + targetClass.name);
                    }
                    method.instructions.remove(cast);
                    method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, VK_SODIUM_OWNER,
                            "bufferName", "(Lcom/mojang/blaze3d/buffers/GpuBuffer;)I", false));
                    replacements++;
                }
            }
        }
        requireReplacements(targetClass, "buffer name lookups", 2, replacements);
    }

    private static void requireReplacements(ClassNode targetClass, String what, int expected, int found) {
        if (found != expected) {
            throw new IllegalStateException("Expected " + expected + " " + what + " in " + targetClass.name
                    + " but found " + found + ". Refusing to start with unbridged OpenGL calls.");
        }
        LOGGER.info("Redirected {} {} in {}.", found, what, targetClass.name);
    }

    private static MethodInsnNode compatibilityCall(String name, String descriptor) {
        return new MethodInsnNode(Opcodes.INVOKESTATIC, SYNC_COMPAT_OWNER, name, descriptor, false);
    }

    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
