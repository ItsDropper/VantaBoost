package dev.itsdropper.vantaboost.vulkan;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.opengl.GlStateManager;
import net.caffeinemc.mods.sodium.mixin.core.GlBufferAccessor;
import net.caffeinemc.mods.sodium.client.gl.device.GLRenderDevice;
import net.caffeinemc.mods.sodium.client.gl.device.RenderDevice;
import dev.itsdropper.vantaboost.vulkan.mc.SodiumDevice;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.opengl.GLCapabilities;

/** Where Sodium's rewritten OpenGL calls land (see the mixin plugin). On an OpenGL start they do what they did before. */
public final class VkSodium {

	private static final AtomicInteger BUFFERS = new AtomicInteger();
	private static GLCapabilities none;
	/*
	 * Sodium wraps its section time buffer in an OpenGL buffer texture. Under Vulkan the two names it passes around
	 * are only keys, so the terrain renderer can find the buffer behind the "texture". Render thread only.
	 */
	private static final Map<Integer, Object> BUFFER_NAMES = new HashMap<>();
	private static final Map<Integer, Object> TEXEL_SOURCES = new HashMap<>();
	private static int lastTexture;

	private VkSodium() {
	}

	public static RenderDevice createRenderDevice() {
		return VkBoot.device() != null ? new SodiumDevice(VkBoot.device()) : new GLRenderDevice();
	}

	public static int genBuffer() {
		return VkBoot.device() != null ? BUFFERS.incrementAndGet() : GL20C.glGenBuffers();
	}

	/** With Vulkan: a capability set with nothing in it, so every "does OpenGL have X" answers no. */
	public static GLCapabilities capabilities() {
		if (VkBoot.device() == null) {
			return GL.getCapabilities();
		}
		if (none == null) {
			try {
				Field field = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
				field.setAccessible(true);
				Object unsafe = field.get(null);
				none = (GLCapabilities) unsafe.getClass().getMethod("allocateInstance", Class.class).invoke(unsafe, GLCapabilities.class);
			} catch (ReflectiveOperationException e) {
				throw new IllegalStateException(e);
			}
		}
		return none;
	}

	/** The OpenGL name of a game buffer, or a key standing for it. */
	public static int bufferName(GpuBuffer buffer) {
		if (VkBoot.device() == null) {
			return ((GlBufferAccessor) buffer).sodium$getHandle();
		}
		int name = BUFFERS.incrementAndGet();
		BUFFER_NAMES.put(name, buffer);
		return name;
	}

	public static int genTexture() {
		if (VkBoot.device() == null) {
			return GlStateManager._genTexture();
		}
		lastTexture = BUFFERS.incrementAndGet();
		return lastTexture;
	}

	public static void bindTexture(int target, int texture) {
		if (VkBoot.device() == null) {
			GL46C.glBindTexture(target, texture);
		}
	}

	public static void texBuffer(int target, int format, int buffer) {
		if (VkBoot.device() == null) {
			GL46C.glTexBuffer(target, format, buffer);
		} else {
			TEXEL_SOURCES.put(lastTexture, BUFFER_NAMES.remove(buffer));
		}
	}

	public static void deleteTexture(int texture) {
		if (VkBoot.device() == null) {
			GlStateManager._deleteTexture(texture);
		} else {
			TEXEL_SOURCES.remove(texture);
		}
	}

	/** The buffer a Sodium buffer texture reads. */
	public static Object texelSource(int texture) {
		Object buffer = TEXEL_SOURCES.get(texture);
		if (buffer == null) {
			throw new IllegalStateException("Sodium's section time buffer texture " + texture + " is unknown");
		}
		return buffer;
	}
}
