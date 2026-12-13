package com.stackmc.trowel;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInput;
import java.io.DataInputStream;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Minecraft's NBT as plain Java values: Byte, Short, Integer, Long, Float, Double, byte[],
 * String, List, Map (compound), int[], long[].
 *
 * <p>Reading counts what it allocates: a damaged or hostile file is refused instead of filling
 * the memory.</p>
 */
public final class Nbt {

    private static final int MAX_DEPTH = 512;

    private Nbt() {
    }

    /** A gzipped file whose root is a compound. */
    public static Map<String, Object> readGzip(byte[] bytes, long budget) throws IOException {
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(new ByteArrayInputStream(bytes)))) {
            return read(in, budget);
        }
    }

    public static Map<String, Object> read(InputStream stream, long budget) throws IOException {
        DataInput in = stream instanceof DataInput data ? data : new DataInputStream(stream);
        int type = in.readUnsignedByte();
        if (type != 10) {
            throw new IOException("not NBT");
        }
        in.readUTF();
        long[] left = {budget};
        return compound(in, left, 0);
    }

    public static byte[] writeGzip(Map<String, Object> root) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(bytes))) {
            writeNamed(out, "", root);
        }
        return bytes.toByteArray();
    }

    /** A named tag: its type, its name, its value. */
    public static void writeNamed(DataOutput out, String name, Object value) throws IOException {
        out.writeByte(type(value));
        out.writeUTF(name);
        payload(out, value);
    }

    private static void spend(long[] left, long bytes) throws IOException {
        left[0] -= bytes;
        if (left[0] < 0 || bytes < 0) {
            throw new IOException("too large");
        }
    }

    private static Map<String, Object> compound(DataInput in, long[] left, int depth) throws IOException {
        // What an empty map really takes: a list of millions of empty compounds stays within the budget.
        spend(left, 128);
        Map<String, Object> map = new LinkedHashMap<>();
        while (true) {
            int type = in.readUnsignedByte();
            if (type == 0) {
                return map;
            }
            String name = in.readUTF();
            spend(left, 16 + 2L * name.length());
            map.put(name, value(in, type, left, depth + 1));
        }
    }

    private static Object value(DataInput in, int type, long[] left, int depth) throws IOException {
        if (depth > MAX_DEPTH) {
            throw new IOException("too deep");
        }
        switch (type) {
            case 1:
                return in.readByte();
            case 2:
                return in.readShort();
            case 3:
                return in.readInt();
            case 4:
                return in.readLong();
            case 5:
                return in.readFloat();
            case 6:
                return in.readDouble();
            case 7: {
                int n = in.readInt();
                spend(left, n);
                byte[] bytes = new byte[n];
                in.readFully(bytes);
                return bytes;
            }
            case 8: {
                String text = in.readUTF();
                spend(left, 2L * text.length());
                return text;
            }
            case 9: {
                int element = in.readUnsignedByte();
                int n = in.readInt();
                spend(left, 16L * n);
                List<Object> list = new ArrayList<>(Math.max(0, n));
                for (int i = 0; i < n; i++) {
                    list.add(value(in, element, left, depth + 1));
                }
                return list;
            }
            case 10:
                return compound(in, left, depth);
            case 11: {
                int n = in.readInt();
                spend(left, 4L * n);
                int[] ints = new int[n];
                for (int i = 0; i < n; i++) {
                    ints[i] = in.readInt();
                }
                return ints;
            }
            case 12: {
                int n = in.readInt();
                spend(left, 8L * n);
                long[] longs = new long[n];
                for (int i = 0; i < n; i++) {
                    longs[i] = in.readLong();
                }
                return longs;
            }
            default:
                throw new IOException("unknown tag " + type);
        }
    }

    private static int type(Object value) {
        return switch (value) {
            case Byte b -> 1;
            case Short s -> 2;
            case Integer i -> 3;
            case Long l -> 4;
            case Float f -> 5;
            case Double d -> 6;
            case byte[] b -> 7;
            case String s -> 8;
            case List<?> l -> 9;
            case Map<?, ?> m -> 10;
            case int[] i -> 11;
            case long[] l -> 12;
            default -> throw new IllegalArgumentException("not an NBT value: " + value.getClass());
        };
    }

    @SuppressWarnings("unchecked")
    private static void payload(DataOutput out, Object value) throws IOException {
        switch (value) {
            case Byte b -> out.writeByte(b);
            case Short s -> out.writeShort(s);
            case Integer i -> out.writeInt(i);
            case Long l -> out.writeLong(l);
            case Float f -> out.writeFloat(f);
            case Double d -> out.writeDouble(d);
            case byte[] bytes -> {
                out.writeInt(bytes.length);
                out.write(bytes);
            }
            case String s -> out.writeUTF(s);
            case List<?> list -> {
                out.writeByte(list.isEmpty() ? 0 : type(list.getFirst()));
                out.writeInt(list.size());
                for (Object element : list) {
                    payload(out, element);
                }
            }
            case Map<?, ?> map -> {
                for (Map.Entry<String, Object> entry : ((Map<String, Object>) map).entrySet()) {
                    writeNamed(out, entry.getKey(), entry.getValue());
                }
                out.writeByte(0);
            }
            case int[] ints -> {
                out.writeInt(ints.length);
                for (int i : ints) {
                    out.writeInt(i);
                }
            }
            case long[] longs -> {
                out.writeInt(longs.length);
                for (long l : longs) {
                    out.writeLong(l);
                }
            }
            default -> throw new IllegalArgumentException("not an NBT value: " + value.getClass());
        }
    }

    // ----------------------------------------------------------------- reading helpers

    @SuppressWarnings("unchecked")
    public static Map<String, Object> compound(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    @SuppressWarnings("unchecked")
    public static List<Object> list(Object value) {
        return value instanceof List<?> list ? (List<Object>) list : List.of();
    }

    public static int integer(Object value, int otherwise) {
        return value instanceof Number n ? n.intValue() : otherwise;
    }

    public static String string(Object value, String otherwise) {
        return value instanceof String s ? s : otherwise;
    }
}
