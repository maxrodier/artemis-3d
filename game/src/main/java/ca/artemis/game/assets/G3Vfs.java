package ca.artemis.game.assets;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Read-only layered view over the original Gothic 3 archive volumes.
 *
 * Patch archives are layered over their base .pak in patch-number order:
 * Name.pak, Name.p00, Name.p01, ...; later entries replace earlier entries of
 * the same normalized path. This mirrors the data layout used by patch 1.75
 * and keeps every payload in its original archive bytes until read.
 */
public final class G3Vfs implements Closeable {

    private final List<G3Pak> archives;
    private final Map<String, Asset> assets;
    private final int overriddenEntries;

    public static final class Asset {
        private final G3Pak archive;
        private final G3Pak.Entry entry;

        private Asset(G3Pak archive, G3Pak.Entry entry) {
            this.archive = archive;
            this.entry = entry;
        }

        public G3Pak archive() { return archive; }
        public G3Pak.Entry entry() { return entry; }
        public String name() { return entry.name(); }
        public long size() { return entry.size(); }
    }

    private static final class ArchiveLayer implements Comparable<ArchiveLayer> {
        final String stem;
        final int patch;
        final Path path;

        ArchiveLayer(String stem, int patch, Path path) {
            this.stem = stem;
            this.patch = patch;
            this.path = path;
        }

        @Override public int compareTo(ArchiveLayer other) {
            int byStem = stem.compareTo(other.stem);
            return byStem != 0 ? byStem : Integer.compare(patch, other.patch);
        }
    }

    private G3Vfs(List<G3Pak> archives, Map<String, Asset> assets, int overriddenEntries) {
        this.archives = Collections.unmodifiableList(archives);
        this.assets = Collections.unmodifiableMap(assets);
        this.overriddenEntries = overriddenEntries;
    }

    /** Opens every .pak/.pNN archive in the original game's Data directory. */
    public static G3Vfs openGame(Path gameDirectory) throws IOException {
        return openData(gameDirectory.resolve("Data"));
    }

    /** Opens every .pak/.pNN archive in a Gothic 3 Data directory. */
    public static G3Vfs openData(Path dataDirectory) throws IOException {
        return open(dataDirectory, null);
    }

    /**
     * Opens selected archive stems (for example "_compiledMesh") plus their
     * patch volumes. Stems are compared case-insensitively.
     */
    public static G3Vfs open(Path dataDirectory, List<String> wantedStems) throws IOException {
        if (!Files.isDirectory(dataDirectory)) throw new IOException("missing Gothic 3 Data directory: " + dataDirectory);
        Map<String, ArchiveLayer> layers = new TreeMap<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dataDirectory)) {
            for (Path file : stream) {
                String filename = file.getFileName().toString();
                ArchiveLayer layer = parseLayer(file, filename);
                if (layer == null) continue;
                if (wantedStems != null && !containsIgnoreCase(wantedStems, layer.stem)) continue;
                layers.put(layer.stem.toLowerCase(Locale.ROOT) + "/" + layer.patch, layer);
            }
        }

        List<ArchiveLayer> ordered = new ArrayList<>(layers.values());
        Collections.sort(ordered);
        List<G3Pak> archives = new ArrayList<>();
        Map<String, Asset> assets = new LinkedHashMap<>();
        int overrides = 0;
        boolean success = false;
        try {
            for (ArchiveLayer layer : ordered) {
                G3Pak pak = G3Pak.open(layer.path);
                archives.add(pak);
                for (G3Pak.Entry entry : pak.entries()) {
                    String key = G3Pak.normalize(entry.name());
                    if (assets.put(key, new Asset(pak, entry)) != null) overrides++;
                }
            }
            G3Vfs vfs = new G3Vfs(archives, assets, overrides);
            success = true;
            return vfs;
        } finally {
            if (!success) for (G3Pak pak : archives) pak.close();
        }
    }

    private static boolean containsIgnoreCase(List<String> values, String wanted) {
        for (String value : values) if (value.equalsIgnoreCase(wanted)) return true;
        return false;
    }

    private static ArchiveLayer parseLayer(Path file, String filename) {
        int dot = filename.lastIndexOf('.');
        if (dot <= 0) return null;
        String stem = filename.substring(0, dot);
        String extension = filename.substring(dot + 1).toLowerCase(Locale.ROOT);
        int patch;
        if (extension.equals("pak")) patch = -1;
        else if (extension.length() == 3 && extension.charAt(0) == 'p' && Character.isDigit(extension.charAt(1)) && Character.isDigit(extension.charAt(2))) {
            patch = Integer.parseInt(extension.substring(1));
        } else return null;
        return new ArchiveLayer(stem, patch, file);
    }

    public Asset asset(String name) {
        return assets.get(G3Pak.normalize(name));
    }

    public byte[] read(String name) throws IOException {
        Asset asset = asset(name);
        if (asset == null) throw new IOException("asset not found in Gothic 3 VFS: " + name);
        return asset.archive().read(asset.entry());
    }

    public boolean contains(String name) {
        return asset(name) != null;
    }

    public Map<String, Asset> assets() {
        return assets;
    }

    public List<G3Pak> archives() {
        return archives;
    }

    public int size() {
        return assets.size();
    }

    public int overriddenEntries() {
        return overriddenEntries;
    }

    @Override public void close() throws IOException {
        IOException failure = null;
        for (G3Pak archive : archives) {
            try {
                archive.close();
            } catch (IOException e) {
                if (failure == null) failure = e;
                else failure.addSuppressed(e);
            }
        }
        if (failure != null) throw failure;
    }
}
