import phlynh.autobuilder.placement.Aim;
import phlynh.autobuilder.planner.Nbt;
import phlynh.autobuilder.planner.PackedArray;
import phlynh.autobuilder.planner.SortKey;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.zip.GZIPOutputStream;

/** Checks the pure-Java parts without Minecraft: javac/java, see tools/selftest/run.sh. */
public final class SelfTest {
    static int checks, failures;

    static void check(boolean ok, String what) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL: " + what);
        }
    }

    static double angDiff(double a, double b) {
        double d = ((a - b) % 360 + 540) % 360 - 180;
        return Math.abs(d);
    }

    public static void main(String[] args) throws Exception {
        Random rnd = new Random(42);

        check(PackedArray.bitsFor(1) == 2 && PackedArray.bitsFor(4) == 2 && PackedArray.bitsFor(5) == 3
                && PackedArray.bitsFor(16) == 4 && PackedArray.bitsFor(17) == 5 && PackedArray.bitsFor(4096) == 12, "bitsFor");

        for (int bits = 2; bits <= 12; bits++) {
            int n = 5000;
            long[] data = new long[(int) PackedArray.wordsNeeded(n, bits)];
            int[] shadow = new int[n];
            int max = 1 << bits;
            for (int i = 0; i < n; i++) {
                shadow[i] = rnd.nextInt(max);
                PackedArray.set(data, bits, i, shadow[i]);
            }
            for (int k = 0; k < 3000; k++) {
                int i = rnd.nextInt(n);
                shadow[i] = rnd.nextInt(max);
                PackedArray.set(data, bits, i, shadow[i]);
            }
            boolean ok = true;
            for (int i = 0; i < n; i++) ok &= PackedArray.get(data, bits, i) == shadow[i];
            check(ok, "pack/unpack roundtrip bits=" + bits);
        }

        int ax = 3, ay = 4, az = 5;
        boolean idxOk = true;
        for (int y = 0; y < ay; y++) {
            for (int z = 0; z < az; z++) {
                for (int x = 0; x < ax; x++) {
                    long i = ((long) y * az + z) * ax + x;
                    idxOk &= PackedArray.x(i, ax) == x && PackedArray.z(i, ax, az) == z && PackedArray.y(i, ax, az) == y;
                }
            }
        }
        check(idxOk, "region index decomposition");

        long a = SortKey.pack(0, 100, 7), b = SortKey.pack(1, 100, 3);
        check(a < b, "lower layer sorts first");
        check(SortKey.pack(2, 900, 1) < SortKey.pack(2, 100, 2), "farther from entrance sorts first");
        check(SortKey.index(SortKey.pack(4095, 33554431L, (1 << 26) - 1)) == (1 << 26) - 1, "index roundtrip at max");
        check(SortKey.pack(5000, -4, 1) == SortKey.pack(4095, 0, 1), "clamping");
        check(SortKey.pack(3, 5, 9) > 0, "key stays positive");

        float[] east = Aim.yawPitch(1, 0, 0), south = Aim.yawPitch(0, 0, 1), north = Aim.yawPitch(0, 0, -1),
                west = Aim.yawPitch(-1, 0, 0), down = Aim.yawPitch(0, -1, 0), up = Aim.yawPitch(0, 1, 0);
        check(angDiff(east[0], -90) < 1e-3 && angDiff(south[0], 0) < 1e-3 && angDiff(north[0], 180) < 1e-3
                && angDiff(west[0], 90) < 1e-3, "aim yaw");
        check(Math.abs(down[1] - 90) < 1e-3 && Math.abs(up[1] + 90) < 1e-3 && Math.abs(east[1]) < 1e-3, "aim pitch");

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (DataOutputStream o = new DataOutputStream(new GZIPOutputStream(bos))) {
            o.writeByte(10); o.writeUTF("");
            o.writeByte(10); o.writeUTF("Regions");
            o.writeByte(10); o.writeUTF("r");
            o.writeByte(10); o.writeUTF("Size");
            o.writeByte(3); o.writeUTF("x"); o.writeInt(-3);
            o.writeByte(0);
            o.writeByte(12); o.writeUTF("BlockStates"); o.writeInt(2); o.writeLong(0x1122334455667788L); o.writeLong(-1L);
            o.writeByte(9); o.writeUTF("Pos"); o.writeByte(6); o.writeInt(2); o.writeDouble(1.5); o.writeDouble(-2.25);
            o.writeByte(8); o.writeUTF("Name"); o.writeUTF("minecraft:stone_brick_stairs \u00e9");
            o.writeByte(0);
            o.writeByte(0);
            o.writeByte(0);
        }
        Path tmp = Files.createTempFile("nbt", ".gz");
        Files.write(tmp, bos.toByteArray());
        Map<String, Object> root = Nbt.readGzip(tmp);
        Map<String, Object> r = Nbt.compound(Nbt.compound(root, "Regions"), "r");
        check(Nbt.intOf(Nbt.compound(r, "Size"), "x") == -3, "nbt int");
        long[] ls = Nbt.longs(r, "BlockStates");
        check(ls.length == 2 && ls[0] == 0x1122334455667788L && ls[1] == -1L, "nbt long array");
        List<Object> pos = Nbt.list(r, "Pos");
        check(pos.size() == 2 && (Double) pos.get(0) == 1.5 && (Double) pos.get(1) == -2.25, "nbt list of doubles");
        check("minecraft:stone_brick_stairs \u00e9".equals(r.get("Name")), "nbt string");
        Files.delete(tmp);

        System.out.println(checks + " checks, " + failures + " failures");
        if (failures > 0) System.exit(1);
    }
}
