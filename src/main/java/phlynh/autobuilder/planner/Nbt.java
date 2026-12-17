package phlynh.autobuilder.planner;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

public final class Nbt {
    private static final int MAX_DEPTH = 64;
    private static final int MAX_ARRAY = 1 << 26;

    private Nbt() {}

    public static Map<String, Object> readGzip(Path file) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(
                new GZIPInputStream(Files.newInputStream(file), 1 << 16), 1 << 16))) {
            if (in.readByte() != 10) throw new IOException("NBT root is not a compound");
            in.readUTF();
            return readCompound(in, 0);
        }
    }

    private static int len(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > MAX_ARRAY) throw new IOException("NBT array length out of range: " + n);
        return n;
    }

    private static Map<String, Object> readCompound(DataInputStream in, int depth) throws IOException {
        if (depth > MAX_DEPTH) throw new IOException("NBT nesting too deep");
        Map<String, Object> m = new LinkedHashMap<>();
        while (true) {
            byte t = in.readByte();
            if (t == 0) return m;
            String name = in.readUTF();
            m.put(name, readPayload(in, t, depth + 1));
        }
    }

    private static Object readPayload(DataInputStream in, byte t, int depth) throws IOException {
        switch (t) {
            case 1: return in.readByte();
            case 2: return in.readShort();
            case 3: return in.readInt();
            case 4: return in.readLong();
            case 5: return in.readFloat();
            case 6: return in.readDouble();
            case 7: {
                byte[] a = new byte[len(in)];
                in.readFully(a);
                return a;
            }
            case 8: return in.readUTF();
            case 9: {
                byte et = in.readByte();
                int n = len(in);
                if (et == 0 && n > 0) throw new IOException("NBT list of End with length " + n);
                List<Object> l = new ArrayList<>(Math.min(n, 4096));
                for (int i = 0; i < n; i++) l.add(readPayload(in, et, depth + 1));
                return l;
            }
            case 10: return readCompound(in, depth);
            case 11: {
                int[] a = new int[len(in)];
                for (int i = 0; i < a.length; i++) a[i] = in.readInt();
                return a;
            }
            case 12: {
                long[] a = new long[len(in)];
                for (int i = 0; i < a.length; i++) a[i] = in.readLong();
                return a;
            }
            default: throw new IOException("unknown NBT tag type " + t);
        }
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> compound(Map<String, Object> m, String key) throws IOException {
        Object o = m.get(key);
        if (o instanceof Map<?, ?> mm) return (Map<String, Object>) mm;
        throw new IOException("missing compound '" + key + "'");
    }

    @SuppressWarnings("unchecked")
    public static List<Object> list(Map<String, Object> m, String key) throws IOException {
        Object o = m.get(key);
        if (o instanceof List<?> l) return (List<Object>) l;
        throw new IOException("missing list '" + key + "'");
    }

    public static int intOf(Map<String, Object> m, String key) throws IOException {
        Object o = m.get(key);
        if (o instanceof Number n) return n.intValue();
        throw new IOException("missing number '" + key + "'");
    }

    public static long[] longs(Map<String, Object> m, String key) throws IOException {
        Object o = m.get(key);
        if (o instanceof long[] a) return a;
        throw new IOException("missing long array '" + key + "'");
    }
}
