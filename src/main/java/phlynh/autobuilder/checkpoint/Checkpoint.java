package phlynh.autobuilder.checkpoint;

import com.google.gson.Gson;
import phlynh.autobuilder.config.BuilderConfig;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class Checkpoint {
    public static final class Skipped {
        public int index;
        public int x;
        public int y;
        public int z;
        public String reason;
    }

    public static final class State {
        public String schematic;
        public int ox;
        public int oy;
        public int oz;
        public int total;
        public String resolved;
        public List<Skipped> skipped = new ArrayList<>();
        public long savedAt;
    }

    /** Single background thread for all checkpoint and schematic I/O; never touch the client thread with file work. */
    public static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "phlynh-autobuilder-io");
        t.setDaemon(true);
        return t;
    });

    /** Last save failure, null while saves succeed. */
    public static volatile String lastError;

    private static final Gson GSON = new Gson();

    private Checkpoint() {}

    private static String safe(String name) {
        return name.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    public static Path path(String name) {
        return BuilderConfig.dir().resolve("checkpoints").resolve(safe(name) + ".json");
    }

    public static Optional<State> load(String name) throws IOException {
        Path f = path(name);
        if (!Files.isRegularFile(f)) return Optional.empty();
        return Optional.ofNullable(GSON.fromJson(Files.readString(f), State.class));
    }

    /** The state object must not be mutated after this call; serialisation runs on the I/O thread. */
    public static void save(String name, State s) {
        IO.execute(() -> {
            try {
                Path f = path(name);
                Files.createDirectories(f.getParent());
                Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
                Files.writeString(tmp, GSON.toJson(s));
                try {
                    Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
                }
                lastError = null;
            } catch (IOException | RuntimeException e) {
                lastError = String.valueOf(e);
            }
        });
    }
}
