package dev.itsdropper.vantaboost.entity;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import dev.itsdropper.vantaboost.mixin.ModelPartAccessor;
import net.minecraft.client.model.geom.ModelPart;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3fc;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/** A model's cubes uploaded once, in part space, plus what is needed to pose each part per entity. */
final class ModelMesh implements AutoCloseable {
    static final VertexFormat FORMAT = VertexFormat.builder()
            .add("VbPosition", VertexFormatElement.POSITION)
            .add("UV0", VertexFormatElement.UV0)
            .add("VbPart", VertexFormatElement.UV1)
            .add("VbNormal", VertexFormatElement.NORMAL)
            .padding(1)
            .build();
    private static final int MAX_PARTS = 100;

    private static final class Node {
        final ModelPart part;
        final int parent;
        final Matrix4f matrix = new Matrix4f();
        int slot = -1;
        boolean shown;

        Node(ModelPart part, int parent) {
            this.part = part;
            this.parent = parent;
        }
    }

    private final Node[] nodes;
    private final GpuBuffer vertices;
    final int parts;
    final int indexCount;
    private final Quaternionf rotation = new Quaternionf();

    private ModelMesh(Node[] nodes, GpuBuffer vertices, int parts, int indexCount) {
        this.nodes = nodes;
        this.vertices = vertices;
        this.parts = parts;
        this.indexCount = indexCount;
    }

    GpuBuffer vertices() {
        return vertices;
    }

    /** Returns null for models this path cannot draw exactly. */
    static ModelMesh build(ModelPart root) {
        List<Node> nodes = new ArrayList<>();
        collect(root, -1, nodes);
        int parts = 0;
        int quads = 0;
        for (Node node : nodes) {
            List<ModelPart.Cube> cubes = ((ModelPartAccessor) (Object) node.part).vantaboost$cubes();
            if (cubes.isEmpty()) {
                continue;
            }
            node.slot = parts++;
            for (ModelPart.Cube cube : cubes) {
                if (cube.getClass() != ModelPart.Cube.class) {
                    return null;
                }
                for (ModelPart.Polygon polygon : cube.polygons) {
                    if (polygon.vertices().length != 4) {
                        return null;
                    }
                    quads++;
                }
            }
        }
        if (parts == 0 || parts > MAX_PARTS) {
            return null;
        }
        ByteBuffer data = MemoryUtil.memCalloc(quads * 4 * FORMAT.getVertexSize());
        try {
            for (Node node : nodes) {
                if (node.slot < 0) {
                    continue;
                }
                for (ModelPart.Cube cube : ((ModelPartAccessor) (Object) node.part).vantaboost$cubes()) {
                    for (ModelPart.Polygon polygon : cube.polygons) {
                        Vector3fc normal = polygon.normal();
                        for (ModelPart.Vertex vertex : polygon.vertices()) {
                            data.putFloat(vertex.worldX()).putFloat(vertex.worldY()).putFloat(vertex.worldZ());
                            data.putFloat(vertex.u()).putFloat(vertex.v());
                            data.putShort((short) node.slot).putShort((short) 0);
                            data.put(packNormal(normal.x())).put(packNormal(normal.y()))
                                    .put(packNormal(normal.z())).put((byte) 0);
                        }
                    }
                }
            }
            data.flip();
            GpuBuffer buffer = RenderSystem.getDevice()
                    .createBuffer(() -> "VantaBoost model mesh", GpuBuffer.USAGE_VERTEX, data);
            return new ModelMesh(nodes.toArray(Node[]::new), buffer, parts, quads * 6);
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    private static byte packNormal(float value) {
        return (byte) ((int) (Math.max(-1.0F, Math.min(1.0F, value)) * 127.0F) & 0xFF);
    }

    private static void collect(ModelPart part, int parent, List<Node> into) {
        int index = into.size();
        into.add(new Node(part, parent));
        for (ModelPart child : ((ModelPartAccessor) (Object) part).vantaboost$children().values()) {
            collect(child, index, into);
        }
    }

    /**
     * Writes three matrix rows per drawn part, mirroring ModelPart.render. Returns false when a part is
     * scaled unevenly, because the shader could not light it the way the game does.
     */
    boolean writePose(Matrix4f entity, int[] out, int offset) {
        for (Node node : nodes) {
            ModelPart part = node.part;
            Node parent = node.parent < 0 ? null : nodes[node.parent];
            node.shown = part.visible && (parent == null || parent.shown);
            if (node.shown) {
                Matrix4f matrix = node.matrix.set(parent == null ? entity : parent.matrix);
                matrix.translate(part.x / 16.0F, part.y / 16.0F, part.z / 16.0F);
                if (part.xRot != 0.0F || part.yRot != 0.0F || part.zRot != 0.0F) {
                    matrix.rotate(rotation.rotationZYX(part.zRot, part.yRot, part.xRot));
                }
                if (part.xScale != 1.0F || part.yScale != 1.0F || part.zScale != 1.0F) {
                    matrix.scale(part.xScale, part.yScale, part.zScale);
                }
            }
            if (node.slot < 0) {
                continue;
            }
            int row = offset + node.slot * 12;
            if (!node.shown || part.skipDraw) {
                // All corners land on one point, so nothing is rasterised.
                java.util.Arrays.fill(out, row, row + 12, 0);
                continue;
            }
            Matrix4f m = node.matrix;
            if (!evenlyScaled(m)) {
                return false;
            }
            put(out, row, m.m00(), m.m10(), m.m20(), m.m30());
            put(out, row + 4, m.m01(), m.m11(), m.m21(), m.m31());
            put(out, row + 8, m.m02(), m.m12(), m.m22(), m.m32());
        }
        return true;
    }

    private static boolean evenlyScaled(Matrix4f m) {
        float x = m.m00() * m.m00() + m.m01() * m.m01() + m.m02() * m.m02();
        float y = m.m10() * m.m10() + m.m11() * m.m11() + m.m12() * m.m12();
        float z = m.m20() * m.m20() + m.m21() * m.m21() + m.m22() * m.m22();
        float max = Math.max(x, Math.max(y, z));
        float min = Math.min(x, Math.min(y, z));
        return min > 0.0F && max <= min * 1.02F;
    }

    private static void put(int[] out, int at, float a, float b, float c, float d) {
        out[at] = Float.floatToRawIntBits(a);
        out[at + 1] = Float.floatToRawIntBits(b);
        out[at + 2] = Float.floatToRawIntBits(c);
        out[at + 3] = Float.floatToRawIntBits(d);
    }

    @Override
    public void close() {
        vertices.close();
    }
}
