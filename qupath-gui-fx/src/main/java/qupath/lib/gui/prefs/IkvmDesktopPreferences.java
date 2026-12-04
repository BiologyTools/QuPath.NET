package qupath.lib.gui.prefs;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Properties;
import java.util.function.Consumer;
import java.util.prefs.AbstractPreferences;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;
import java.util.prefs.PreferencesFactory;

/** Supplies file-backed preferences when the IKVM host cannot use the Windows JNI provider. */
public final class IkvmDesktopPreferences implements PreferencesFactory {
    public static void install() {
        String property = "java.util.prefs.PreferencesFactory";
        if (System.getProperty("ikvm.home") == null || System.getProperty(property) != null)
            return;

        var thread = Thread.currentThread();
        var loader = thread.getContextClassLoader();
        try {
            thread.setContextClassLoader(IkvmDesktopPreferences.class.getClassLoader());
            System.setProperty(property, IkvmDesktopPreferences.class.getName());
            Preferences.userRoot();
        } finally {
            thread.setContextClassLoader(loader);
        }
    }

    private final Preferences user = new Node(new Store(directory().resolve("user.properties")), null, "");
    private final Preferences system = new Node(new Store(directory().resolve("system.properties")), null, "");

    private static Path directory() {
        String configured = System.getenv("QUPATH_IKVM_PREFS_DIR");
        if (configured != null && !configured.isBlank())
            return Path.of(configured).toAbsolutePath();
        String localData = System.getenv("LOCALAPPDATA");
        if (localData != null && !localData.isBlank())
            return Path.of(localData, "QuPath", "IKVM");
        return Path.of(System.getProperty("user.home"), ".qupath", "ikvm");
    }

    @Override public Preferences userRoot() { return user; }
    @Override public Preferences systemRoot() { return system; }

    private static final class Node extends AbstractPreferences {
        private final Store store;
        private final String prefix;

        private Node(Store store, Node parent, String name) {
            super(parent, name);
            this.store = store;
            prefix = parent == null ? "/" : absolutePath() + "/";
            if (parent != null)
                newNode = store.createNode(prefix);
        }

        private String entry(String key) {
            return prefix + "@" + Base64.getUrlEncoder().withoutPadding().encodeToString(key.getBytes(StandardCharsets.UTF_8));
        }

        @Override protected void putSpi(String key, String value) { store.change(p -> p.setProperty(entry(key), value)); }
        @Override protected String getSpi(String key) { return store.get(entry(key)); }
        @Override protected void removeSpi(String key) { store.change(p -> p.remove(entry(key))); }

        @Override protected String[] keysSpi() {
            return store.names().stream().filter(key -> key.startsWith(prefix + "@"))
                    .map(key -> key.substring(prefix.length() + 1)).filter(key -> !key.contains("/"))
                    .map(key -> new String(Base64.getUrlDecoder().decode(key), StandardCharsets.UTF_8)).toArray(String[]::new);
        }

        @Override protected String[] childrenNamesSpi() {
            return store.names().stream().filter(key -> key.startsWith(prefix) && key.endsWith("/") && key.length() > prefix.length())
                    .map(key -> key.substring(prefix.length(), key.length() - 1)).filter(name -> !name.contains("/"))
                    .toArray(String[]::new);
        }

        @Override protected AbstractPreferences childSpi(String name) {
            return new Node(store, this, name);
        }

        @Override protected void removeNodeSpi() {
            store.change(p -> p.keySet().removeIf(key -> ((String)key).startsWith(prefix)));
        }

        @Override protected void syncSpi() throws BackingStoreException { store.flush(true); }
        @Override protected void flushSpi() throws BackingStoreException { store.flush(false); }
    }

    private static final class Store {
        private final Path file;
        private final List<Consumer<Properties>> changes = new ArrayList<>();
        private Properties values;

        private Store(Path file) {
            this.file = file;
            try {
                values = read();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        private synchronized boolean createNode(String prefix) {
            if (values.containsKey(prefix))
                return false;
            change(p -> p.setProperty(prefix, ""));
            return true;
        }

        private synchronized String get(String key) { return values.getProperty(key); }
        private synchronized java.util.Set<String> names() { return values.stringPropertyNames(); }

        private synchronized void change(Consumer<Properties> change) {
            change.accept(values);
            changes.add(change);
        }

        private Properties read() throws IOException {
            var result = new Properties();
            try (var input = Files.newInputStream(file)) {
                result.load(input);
            } catch (NoSuchFileException e) {
                // The first launch starts with empty preferences.
            }
            return result;
        }

        private synchronized void flush(boolean reload) throws BackingStoreException {
            if (changes.isEmpty() && !reload)
                return;
            var folder = file.getParent();
            try {
                Files.createDirectories(folder);
                var lock = folder.resolve(file.getFileName() + ".lock");
                try (var channel = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                     var ignored = channel.lock()) {
                    var latest = read();
                    if (!changes.isEmpty()) {
                        for (var change : changes)
                            change.accept(latest);
                        var temp = Files.createTempFile(folder, "preferences", ".tmp");
                        try {
                            try (var output = Files.newOutputStream(temp)) {
                                latest.store(output, "QuPath IKVM preferences");
                            }
                            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                        } finally {
                            Files.deleteIfExists(temp);
                        }
                    }
                    values = latest;
                    changes.clear();
                }
            } catch (IOException e) {
                throw new BackingStoreException(e);
            }
        }
    }
}
