package ca.artemis.game.world;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.lwjgl.vulkan.VK11;

import static ca.artemis.game.world.GpuUploader.toByteBuffer;

import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.context.VulkanMemoryAllocator;
import ca.artemis.vulkan.api.memory.MemoryIntent;
import ca.artemis.vulkan.api.memory.VulkanBuffer;
import ca.artemis.vulkan.api.memory.VulkanSampler;
import ca.artemis.game.assets.G3Node;
import ca.artemis.game.assets.G3Vegetation;
import ca.artemis.game.assets.G3Vfs;
import ca.artemis.game.assets.Xcmsh;
import ca.artemis.game.assets.Ximg;
import ca.artemis.game.assets.Xlmsh;
import ca.artemis.game.assets.Xshmat;
import ca.artemis.game.world.speedtree.SptRuntimeTree;
import ca.artemis.game.world.speedtree.TreeMode;
import ca.artemis.engine.render.scene.InstanceLayout;

/**
 * Loads world/prop geometry directly from the original Gothic 3 archives.
 * No intermediate mesh or image bake is involved: .node files provide placements,
 * .xcmsh files provide geometry, .xshmat selects .ximg diffuse data, and the
 * original compressed mip payload is uploaded as the matching Vulkan BC format.
 */
public class OriginalWorldLoader {

    public static final Path GAME_DIRECTORY = resolveGameDirectory();
    public static final Path DEFAULT_DATA_DIR = resolveDataDirectory(GAME_DIRECTORY);

    private static Path resolveGameDirectory() {
        String configured = System.getProperty("artemis.gothic3.install",
            System.getenv().getOrDefault("ARTEMIS_GOTHIC3_INSTALL", ""));
        if (!configured.isBlank()) return Path.of(configured);
        String home = System.getProperty("user.home");
        Path steamApps = Path.of(home, ".steam", "steam", "steamapps", "common", "Gothic 3");
        if (java.nio.file.Files.isDirectory(steamApps)) return steamApps;
        return Path.of(home, ".local", "share", "Steam", "steamapps", "common", "Gothic 3");
    }

    private static Path resolveDataDirectory(Path gameDirectory) {
        Path data = gameDirectory.resolve("Data");
        return java.nio.file.Files.isDirectory(data) ? data : gameDirectory;
    }

    private static final float CENTER_X_CM = Float.parseFloat(System.getProperty("artemis.originalCenterX", "91000"));
    private static final float CENTER_Y_CM = Float.parseFloat(System.getProperty("artemis.originalCenterY", "5300"));
    private static final float CENTER_Z_CM = Float.parseFloat(System.getProperty("artemis.originalCenterZ", "-11500"));
    private static final int RADIUS_SECTORS = configuredRadiusSectors();
    private static final boolean LOAD_VEGETATION = Boolean.parseBoolean(System.getProperty("artemis.originalVegetation", "true"));
    private static final boolean LOAD_SPEEDTREES = Boolean.parseBoolean(System.getProperty("artemis.originalSpeedTrees", "true"));
    private static final boolean LOAD_BACKDROP = Boolean.parseBoolean(System.getProperty("artemis.originalBackdrop", "true"));
    private static final boolean LOAD_BACKDROP_TERRAIN = Boolean.parseBoolean(System.getProperty("artemis.originalBackdropTerrain", "true"));
    private static final boolean LOAD_BACKDROP_WATER = Boolean.parseBoolean(System.getProperty("artemis.originalBackdropWater", "true"));
    private static final boolean LOAD_BACKDROP_OBJECTS = Boolean.parseBoolean(System.getProperty("artemis.originalBackdropObjects", "true"));
    private static final boolean LOAD_BACKDROP_BORDER = Boolean.parseBoolean(System.getProperty("artemis.originalBackdropBorder", "true"));
    private static final boolean LOAD_BACKDROP_OCEAN = Boolean.parseBoolean(System.getProperty("artemis.originalBackdropOcean", "true"));
    private static final boolean SUPPRESS_COVERED_BACKDROP_OBJECTS = Boolean.parseBoolean(System.getProperty("artemis.backdropSuppressCoveredObjects", "false"));
    private static final boolean USE_WORLD_INDEX = Boolean.parseBoolean(System.getProperty("artemis.worldIndex", "true"));
    private static final boolean REBUILD_WORLD_INDEX = Boolean.parseBoolean(System.getProperty("artemis.rebuildWorldIndex", "false"));
    private static final boolean USE_INSTANCE_CELLS = Boolean.parseBoolean(System.getProperty("artemis.instanceCells", "true"));
    private static final boolean BACKDROP_CLIP = Boolean.parseBoolean(System.getProperty("artemis.backdropClip", "true"));
    private static final int BACKDROP_COVERAGE_SIZE = 128;
    private static final int BACKDROP_COVERAGE_HALF_CELLS = BACKDROP_COVERAGE_SIZE / 2;

    private static final String[] BACKDROP_NODES = {
        "g3_world_01/world/_level/g3_world_lowpoly_01_levelmesh_01/g3_world_lowpoly_landscape_01_spg.node",
        "g3_world_01/world/_level/g3_world_lowpoly_01_levelmesh_01/g3_world_lowpoly_01_levelmesh_01_spat.node",
        "g3_world_01/world/_level/g3_world_oceanmeshes_01/g3_world_border_01_spg.node",
        "g3_world_01/world/_level/g3_world_oceanmeshes_01/g3_world_oceanmeshes_01_shyb.node"
    };

    private final VulkanMemoryAllocator allocator;
    private final GpuUploader uploader;
    private final WorldTextures textures;
    private final WorldMaterials mats;
    private final List<MeshSet> meshSets;
    private final VulkanDevice device;
    private float[] localLightData = new float[0];
    private Material backdropCoverage;

    public float centerX, centerY, centerZ;
    public float worldSize = 1000f;
    public int totalInstances;
    public VulkanSampler sampler;

    private static int configuredRadiusSectors() {
        String configured = System.getProperty("artemis.originalRadiusSectors");
        if(configured != null) return Integer.parseInt(configured);
        return Boolean.parseBoolean(System.getProperty("artemis.fullWorld", "true")) ? 40 : 1;
    }

    public OriginalWorldLoader(VulkanDevice device, VulkanMemoryAllocator allocator, GpuUploader uploader,
            WorldTextures textures, WorldMaterials mats, List<MeshSet> meshSets) {
        this.device = device;
        this.allocator = allocator;
        this.uploader = uploader;
        this.textures = textures;
        this.mats = mats;
        this.meshSets = meshSets;
    }

    /** Flattened authored point lights: 8 floats per light (position xyz, radius m, rgb, intensity). */
    public float[] localLightData() {
        return localLightData.clone();
    }

    public Material backdropCoverageTexture() {
        return backdropCoverage;
    }

    public void load() {
        long t0 = System.nanoTime();
        System.out.println("[original] scanning Gothic archives in " + DEFAULT_DATA_DIR);
        try (G3Vfs vfs = G3Vfs.open(DEFAULT_DATA_DIR, List.of(
                "Projects_compiled", "_compiledMesh", "_compiledMaterial", "_compiledImage", "Speedtrees"))) {
            if (vfs.archives().isEmpty()) {
                throw new IOException("no Gothic 3 archives found in " + DEFAULT_DATA_DIR);
            }
            AssetLocator meshLocator = new AssetLocator(vfs, ".xcmsh");
            AssetLocator lodMeshLocator = new AssetLocator(vfs, ".xlmsh");
            AssetLocator materialLocator = new AssetLocator(vfs, ".xshmat");
            AssetLocator imageLocator = new AssetLocator(vfs, ".ximg");
            AssetLocator speedTreeLocator = new AssetLocator(vfs, ".spt");

            WorldIndex worldIndex = openWorldIndex(vfs);
            Scan scan = scanPlacements(vfs, lodMeshLocator, meshLocator, worldIndex);
            BackdropScan backdropScan = LOAD_BACKDROP ? scanBackdrop(vfs, worldIndex) : new BackdropScan();
            localLightData = flattenLights(scan.lights);
            System.out.println("[original] scan: nodes=" + scan.parsedNodes + "/" + scan.candidateNodes
                + " xcmsh placements=" + scan.totalXcmshPlacements
                + " uniqueMeshes=" + scan.instancesByMesh.size()
                + " speedTreePlacements=" + scan.speedTreePlacements
                + " globalOceanPlacements=" + scan.globalOceanPlacements
                + " skippedOther=" + scan.otherResourcePlacements
                + " vegetationPlacements=" + scan.vegetationPlacements
                + " uniqueVegMeshes=" + scan.instancesByVegMesh.size()
                + " vegParseFailures=" + scan.vegetationParseFailures
                + " lights=" + scan.lights.size());
            int landscapeMeshes = 0, landscapeInstances = 0;
            for (Map.Entry<String, List<float[]>> entry : scan.instancesByMesh.entrySet()) {
                if (entry.getKey().contains("landscape")) {
                    landscapeMeshes++;
                    landscapeInstances += entry.getValue().size();
                }
            }
            System.out.println("[original] landscape scan: meshes=" + landscapeMeshes + " placements=" + landscapeInstances);

            String treeDump = System.getProperty("artemis.dumpTreePlacements");
            if (treeDump != null && !treeDump.isEmpty()) {
                try {
                    java.nio.file.Files.write(Path.of(treeDump), scan.treePlacementDump);
                    System.out.println("[original] tree placement dump: " + scan.treePlacementDump.size() + " rows -> " + treeDump);
                } catch (IOException e) {
                    System.out.println("[original] tree placement dump failed: " + e.getMessage());
                }
            }

            createBaseMaterials();
            loadGeometryAndMaterials(vfs, scan, backdropScan, meshLocator, materialLocator, imageLocator, speedTreeLocator);

            centerAt(CENTER_X_CM, CENTER_Y_CM, CENTER_Z_CM);
            worldSize = (RADIUS_SECTORS * 2 + 1) * 100f;
            uploader.flushUploads();
            System.out.println("[original] load done in " + (System.nanoTime() - t0) / 1_000_000_000.0
                + "s: meshSets=" + meshSets.size() + " instances=" + totalInstances
                + " materials=" + mats.materials.size());
        } catch (Exception e) {
            throw new RuntimeException("original Gothic asset load failed", e);
        }
    }

    private void centerAt(float x, float y, float z) {
        float[] identityG3 = new float[] {1,0,0, 0,1,0, 0,0,1, x,y,z};
        float[] render = G3Transforms.instanceMatrix(identityG3);
        centerX = render[12];
        centerY = render[13];
        centerZ = render[14];
    }

    private static final class VegMeshData {
        final String diffuseTexture;
        final String meshResource;
        final int expectedVertexCount;
        final int expectedIndexCount;
        final float[] positions;
        final float[] normals;
        final float[] uvs;
        final int[] indices;

        VegMeshData(String diffuseTexture, String meshResource, int expectedVertexCount, int expectedIndexCount) {
            this(diffuseTexture, meshResource, expectedVertexCount, expectedIndexCount, null, null, null, null);
        }

        VegMeshData(String diffuseTexture, String meshResource, Xcmsh.MeshElement element) {
            this(diffuseTexture, meshResource, element.vertexCount(), element.indices().length,
                element.positions(), element.normals(), element.texCoords(), element.indices());
        }

        private VegMeshData(String diffuseTexture, String meshResource, int expectedVertexCount, int expectedIndexCount,
                float[] positions, float[] normals, float[] uvs, int[] indices) {
            this.diffuseTexture = diffuseTexture;
            this.meshResource = meshResource;
            this.expectedVertexCount = expectedVertexCount;
            this.expectedIndexCount = expectedIndexCount;
            this.positions = positions;
            this.normals = normals;
            this.uvs = uvs;
            this.indices = indices;
        }
    }

    private static final class MeshLodInfo {
        final List<String> resources;
        final float lodScale;
        final float[] boundingBox;

        MeshLodInfo(List<String> resources, float lodScale, float[] boundingBox) {
            this.resources = List.copyOf(resources);
            this.lodScale = lodScale;
            this.boundingBox = boundingBox == null ? null : boundingBox.clone();
        }

        static MeshLodInfo single(String resource) {
            return new MeshLodInfo(List.of(resource), 1f, null);
        }
    }

    private static final class Scan {
        final Map<String, List<float[]>> instancesByMesh = new LinkedHashMap<>();
        final Map<String, List<Long>> instanceCellsByMesh = new LinkedHashMap<>();
        final Map<String, MeshLodInfo> lodInfoByMeshKey = new HashMap<>();
        final Map<String, List<float[]>> instancesByVegMesh = new LinkedHashMap<>();
        final Map<String, List<Long>> instanceCellsByVegMesh = new LinkedHashMap<>();
        final Map<String, VegMeshData> vegMeshByKey = new LinkedHashMap<>();
        final java.util.Set<Long> landscapeCells = new java.util.HashSet<>();
        final Map<String, List<float[]>> instancesByTree = new LinkedHashMap<>();
        final Map<String, List<Long>> instanceCellsByTree = new LinkedHashMap<>();
        final Map<String, String> resourceByTreeKey = new HashMap<>();
        final List<String> treePlacementDump = new ArrayList<>();
        final List<float[]> lights = new ArrayList<>();
        int candidateNodes, parsedNodes, totalXcmshPlacements, speedTreePlacements, otherResourcePlacements;
        int vegetationPlacements, vegetationParseFailures, globalOceanPlacements;
    }


    private WorldIndex openWorldIndex(G3Vfs vfs) {
        if (!USE_WORLD_INDEX) return null;
        try {
            WorldIndex index = WorldIndex.openOrBuild(vfs, DEFAULT_DATA_DIR, REBUILD_WORLD_INDEX);
            System.out.println("[original] world index " + (index.warm() ? "warm" : "built") + ": " + index.cacheFile()
                + " render=" + index.renderCount() + " vegetation=" + index.vegetationCount() + " lights=" + index.lightCount());
            return index;
        } catch (Exception e) {
            System.out.println("[original] world index unavailable, falling back to direct node scan: " + e.getMessage());
            return null;
        }
    }

    private static final class BackdropScan {
        static final int TERRAIN = 0;
        static final int WATER = 1;
        static final int OBJECT = 2;
        static final int BORDER = 3;
        static final int OCEAN = 4;

        final Map<String, List<float[]>> instancesByMesh = new LinkedHashMap<>();
        final Map<String, String> resourceByMeshKey = new HashMap<>();
        final Map<String, Integer> typeByMeshKey = new HashMap<>();
        int parsedNodes, placements, skippedObjects, suppressedCoveredObjects;
    }

    private BackdropScan scanBackdrop(G3Vfs vfs, WorldIndex worldIndex) throws IOException {
        if (worldIndex != null) return scanBackdropFromIndex(worldIndex);
        BackdropScan scan = new BackdropScan();
        for (String nodePath : BACKDROP_NODES) {
            if (!vfs.contains(nodePath)) {
                System.out.println("[original] backdrop node missing: " + nodePath);
                continue;
            }
            G3Node node;
            try {
                node = G3Node.parse(vfs.read(nodePath));
                scan.parsedNodes++;
            } catch (Exception e) {
                System.out.println("[original] backdrop node parse failed " + nodePath + ": " + e.getMessage());
                continue;
            }
            for (G3Node.Entity entity : node.entities()) {
                if (!entity.enabled() || !entity.renderingEnabled()) continue;
                String resource = entity.renderResource();
                if (resource == null || resource.isEmpty()) continue;
                String lowerResource = resource.toLowerCase(Locale.ROOT).replace('\\', '/');
                if (!lowerResource.endsWith(".xcmsh")) continue;
                int type = backdropType(nodePath, lowerResource);
                boolean enabled = switch (type) {
                    case BackdropScan.TERRAIN -> LOAD_BACKDROP_TERRAIN;
                    case BackdropScan.WATER -> LOAD_BACKDROP_WATER;
                    case BackdropScan.OBJECT -> LOAD_BACKDROP_OBJECTS;
                    case BackdropScan.BORDER -> LOAD_BACKDROP_BORDER;
                    case BackdropScan.OCEAN -> LOAD_BACKDROP_OCEAN;
                    default -> true;
                };
                if (!enabled) {
                    scan.skippedObjects++;
                    continue;
                }
                if (type == BackdropScan.OBJECT && SUPPRESS_COVERED_BACKDROP_OBJECTS && insideDetailCoverage(entity.worldX(), entity.worldZ())) {
                    scan.suppressedCoveredObjects++;
                    continue;
                }
                float[] renderMatrix = G3Transforms.worldBakedMatrix(matrix12(entity.worldMatrix()));
                if (type == BackdropScan.WATER) {
                    // Detailed sector ocean meshes are coplanar with the coarse outer water
                    // surface. Keep the coarse filler a few centimetres below them; the offset
                    // is visually negligible but prevents coplanar flicker where both exist.
                    renderMatrix[14] -= 0.05f;
                }
                String key = type + ":" + meshKey(resource);
                scan.instancesByMesh.computeIfAbsent(key, k -> new ArrayList<>())
                    .add(renderMatrix);
                scan.resourceByMeshKey.putIfAbsent(key, resource);
                scan.typeByMeshKey.putIfAbsent(key, type);
                scan.placements++;
            }
        }
        System.out.println("[original] backdrop scan: nodes=" + scan.parsedNodes + "/" + BACKDROP_NODES.length
            + " placements=" + scan.placements + " uniqueMeshes=" + scan.instancesByMesh.size()
            + " skippedObjects=" + scan.skippedObjects + " suppressedCoveredObjects=" + scan.suppressedCoveredObjects);
        return scan;
    }

    private static boolean insideDetailCoverage(float xCm, float zCm) {
        float halfExtent = RADIUS_SECTORS * 10_000f + 5_000f;
        return Math.abs(xCm - sectorCenter(CENTER_X_CM)) <= halfExtent
            && Math.abs(zCm - sectorCenter(CENTER_Z_CM)) <= halfExtent;
    }

    private static int backdropType(String nodePath, String resource) {
        if (nodePath.endsWith("_spat.node")) return BackdropScan.OBJECT;
        if (resource.contains("world_border")) return BackdropScan.BORDER;
        if (resource.contains("oceanmesh")) return BackdropScan.OCEAN;
        if (resource.contains("landscape_water_lowpoly")) return BackdropScan.WATER;
        return BackdropScan.TERRAIN;
    }

    private Scan scanPlacements(G3Vfs vfs, AssetLocator lodMeshLocator, AssetLocator meshLocator, WorldIndex worldIndex) throws IOException {
        if (worldIndex != null) return scanPlacementsFromIndex(vfs, lodMeshLocator, worldIndex);
        Scan scan = new Scan();
        int baseX = sectorCenter(CENTER_X_CM);
        int baseZ = sectorCenter(CENTER_Z_CM);
        int sectorSpan = RADIUS_SECTORS * 10_000;
        float dynamicRange = (RADIUS_SECTORS + 0.75f) * 10_000f;
        Map<String, MeshLodInfo> xlmshCache = new HashMap<>();

        for (Map.Entry<String, G3Vfs.Asset> assetEntry : vfs.assets().entrySet()) {
            String key = assetEntry.getKey();
            if (!key.endsWith(".node")) continue;
            String filename = basename(key);
            boolean sector = filename.endsWith("_cstat.node");
            boolean dynamic = filename.endsWith("_shyb.node");
            // The world-level oceanmesh SHyb is indexed/scanned as backdrop content;
            // do not also treat it as an ordinary dynamic sector layer.
            if (LOAD_BACKDROP && key.endsWith("g3_world_oceanmeshes_01/g3_world_oceanmeshes_01_shyb.node")) continue;
            if (!sector && !dynamic) continue;
            scan.candidateNodes++;
            boolean detailSector = !sector || sectorInRange(filename, baseX, baseZ, sectorSpan);
            // Landscape cells are large, sparse and stored in only some sector files.
            // Parse a wider sector ring for them without importing all of that ring's
            // vegetation, trees and small clutter.
            boolean landscapeSector = sector && sectorInRange(filename, baseX, baseZ, sectorSpan + 20_000);
            // Trees get a widened sector ring too: a static sector whose centre sits
            // outside the scan window can still overlap it with its edge content.
            // Per-entity range filtering below decides actual inclusion, so parsing
            // the wider ring is safe.
            boolean treeSector = sector && sectorInRange(filename, baseX, baseZ, sectorSpan + 10_000);
            // Ocean/sea coverage is part of the world silhouette rather than local detail:
            // the original authors shaped water meshes per coastal world sector. Scan
            // the outdoor sysdyn sector grid globally, but keep only those meshes from
            // sectors outside the ordinary detail/landscape/tree windows.
            boolean oceanSector = LOAD_BACKDROP && sector && key.contains("/sysdyn_");
            if (!detailSector && !landscapeSector && !treeSector && !oceanSector) continue;

            G3Node node;
            try {
                node = G3Node.parse(vfs.read(assetEntry.getValue().name()));
            } catch (Exception e) {
                System.out.println("[original] node parse failed " + key + ": " + e.getMessage());
                continue;
            }
            scan.parsedNodes++;
            int sourceX = sectorCoordinate(filename, true);
            int sourceZ = sectorCoordinate(filename, false);

            for (G3Node.Entity entity : node.entities()) {
                if (entity.enabled()) scanLight(scan, entity);
                if (!entity.enabled() || !entity.renderingEnabled()) continue;
                if (detailSector && LOAD_VEGETATION) scanVegetation(scan, node, entity, meshLocator, sourceX, sourceZ);
                String resource = entity.renderResource();
                if (resource == null || resource.isEmpty()) continue;
                String lowerResource = resource.toLowerCase(Locale.ROOT).replace('\\', '/');
                if (lowerResource.endsWith(".spt")) {
                    if ((!detailSector && !treeSector) || !LOAD_SPEEDTREES) continue;
                    scan.speedTreePlacements++;
                    // Per-entity window filter for every tree, static or dynamic:
                    // widened-ring sectors contribute only their overlapping content.
                    {
                        float dx = entity.worldX() - CENTER_X_CM;
                        float dz = entity.worldZ() - CENTER_Z_CM;
                        if (Math.max(Math.abs(dx), Math.abs(dz)) > dynamicRange) continue;
                    }
                    float[] renderMatrix = G3Transforms.instanceMatrix(matrix12(entity.worldMatrix()));
                    String treeKey = meshKey(resource);
                    scan.instancesByTree.computeIfAbsent(treeKey, k -> new ArrayList<>()).add(renderMatrix);
                    addInstanceCell(scan.instanceCellsByTree, treeKey,
                        instanceCellKey(sector, sourceX, sourceZ, entity.worldX(), entity.worldZ()));
                    scan.resourceByTreeKey.putIfAbsent(treeKey, resource);
                    scan.treePlacementDump.add(basename(resource).toLowerCase(Locale.ROOT)
                        + "\t" + entity.worldX() + "\t" + entity.worldY() + "\t" + entity.worldZ());
                    continue;
                }
                String placedResource = resource;
                MeshLodInfo lodInfo = null;
                boolean lodDescriptor = lowerResource.endsWith(".xlmsh");
                if (lodDescriptor) {
                    // xlmsh is an eCResourceMeshLoD_PS descriptor. Keep its ordered
                    // mesh list, aggregate bounds and LoDScale for runtime LOD selection.
                    if (!xlmshCache.containsKey(lowerResource)) {
                        MeshLodInfo parsed = null;
                        String lodPath = lodMeshLocator.find(resource);
                        try {
                            if (lodPath != null) {
                                Xlmsh lodMesh = Xlmsh.parse(vfs.read(lodPath));
                                if (!lodMesh.lodResources().isEmpty()) {
                                    parsed = new MeshLodInfo(lodMesh.lodResources(), lodMesh.lodScale(), lodMesh.boundingBox());
                                }
                            }
                        } catch (Exception e) {
                            System.out.println("[original] xlmsh parse failed " + resource + ": " + e.getMessage());
                        }
                        xlmshCache.put(lowerResource, parsed);
                    }
                    lodInfo = xlmshCache.get(lowerResource);
                    if (lodInfo == null) continue;
                    resource = lodInfo.resources.get(0);
                    lowerResource = resource.toLowerCase(Locale.ROOT).replace('\\', '/');
                }
                if (!lowerResource.endsWith(".xcmsh")) {
                    scan.otherResourcePlacements++;
                    continue;
                }
                boolean landscape = lowerResource.contains("_landscape_cell_");
                boolean globalOcean = oceanSector && (lowerResource.contains("world_oceanmesh") || lowerResource.contains("world_seamesh"));
                if (!detailSector) {
                    boolean includeLandscape = landscape && landscapeSector;
                    if (!includeLandscape && !globalOcean) continue;
                }
                if (globalOcean && !detailSector) scan.globalOceanPlacements++;
                if (dynamic) {
                    float dx = entity.worldX() - CENTER_X_CM;
                    float dz = entity.worldZ() - CENTER_Z_CM;
                    if (Math.max(Math.abs(dx), Math.abs(dz)) > dynamicRange) continue;
                }

                float[] matrix12 = matrix12(entity.worldMatrix());
                float[] renderMatrix = G3Transforms.worldBakedMatrix(matrix12);
                if (lodInfo == null) lodInfo = MeshLodInfo.single(resource);
                String meshKey = (lodDescriptor ? "xlmsh:" + meshKey(placedResource) : "xcmsh:" + meshKey(resource));
                scan.instancesByMesh.computeIfAbsent(meshKey, k -> new ArrayList<>()).add(renderMatrix);
                long cellKey = instanceCellKey(sector, sourceX, sourceZ, entity.worldX(), entity.worldZ());
                addInstanceCell(scan.instanceCellsByMesh, meshKey, cellKey);
                scan.lodInfoByMeshKey.putIfAbsent(meshKey, lodInfo);
                scan.totalXcmshPlacements++;
            }
        }
        return scan;
    }

    private Scan scanPlacementsFromIndex(G3Vfs vfs, AssetLocator lodMeshLocator, WorldIndex index) {
        Scan scan = new Scan();
        scan.candidateNodes = index.candidateNodes();
        scan.parsedNodes = index.parsedNodes();
        int baseX = sectorCenter(CENTER_X_CM);
        int baseZ = sectorCenter(CENTER_Z_CM);
        int sectorSpan = RADIUS_SECTORS * 10_000;
        float dynamicRange = (RADIUS_SECTORS + 0.75f) * 10_000f;
        Map<String, MeshLodInfo> xlmshCache = new HashMap<>();

        WorldIndex.LightCursor lights = index.lightRecords();
        while (lights.next()) {
            float[] v = lights.values;
            float radius = Math.max(1f, v[6] / 100f);
            float intensity = Math.max(3f, Math.min(60f, radius * radius / 4f));
            scan.lights.add(new float[] {
                (v[0] + v[3]) / 100f,
                (v[2] + v[5]) / 100f,
                (v[1] + v[4]) / 100f,
                radius,
                clamp01(v[7]), clamp01(v[8]), clamp01(v[9]),
                intensity
            });
        }

        if (LOAD_VEGETATION) {
            WorldIndex.VegetationCursor vegetation = index.vegetationRecords();
            while (vegetation.next()) {
                boolean detailSector = sectorCoordinatesInRange(vegetation.sourceX, vegetation.sourceZ, baseX, baseZ, sectorSpan);
                if (!detailSector) continue;
                String diffuse = index.string(vegetation.diffuseId);
                String meshResource = index.string(vegetation.meshResourceId);
                String key = vegetationArchetypeKey(diffuse, meshResource);
                scan.vegMeshByKey.putIfAbsent(key, new VegMeshData(
                    diffuse, meshResource, vegetation.vertexCount, vegetation.indexCount));
                float[] v = vegetation.values;
                scan.instancesByVegMesh.computeIfAbsent(key, k -> new ArrayList<>())
                    .add(vegetationRenderMatrix(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8], vegetation.color));
                addInstanceCell(scan.instanceCellsByVegMesh, key, sourceCellKey(vegetation.sourceX, vegetation.sourceZ));
                scan.vegetationPlacements++;
            }
        }

        WorldIndex.RenderCursor records = index.renderRecords();
        while (records.next()) {
            if (records.kind != WorldIndex.KIND_STATIC && records.kind != WorldIndex.KIND_DYNAMIC) continue;
            boolean sector = records.kind == WorldIndex.KIND_STATIC;
            boolean dynamic = records.kind == WorldIndex.KIND_DYNAMIC;
            boolean detailSector = dynamic || sectorCoordinatesInRange(records.sourceX, records.sourceZ, baseX, baseZ, sectorSpan);
            boolean landscapeSector = sector && sectorCoordinatesInRange(records.sourceX, records.sourceZ, baseX, baseZ, sectorSpan + 20_000);
            boolean treeSector = sector && sectorCoordinatesInRange(records.sourceX, records.sourceZ, baseX, baseZ, sectorSpan + 10_000);
            boolean oceanSector = LOAD_BACKDROP && sector && (records.flags & WorldIndex.FLAG_OUTDOOR_SYSDYN) != 0;
            if (!detailSector && !landscapeSector && !treeSector && !oceanSector) continue;

            String resource = index.string(records.resourceId);
            if (resource == null || resource.isEmpty()) continue;
            String lowerResource = resource.toLowerCase(Locale.ROOT).replace('\\', '/');
            if (lowerResource.endsWith(".spt")) {
                if ((!detailSector && !treeSector) || !LOAD_SPEEDTREES) continue;
                scan.speedTreePlacements++;
                float dx = records.worldX() - CENTER_X_CM;
                float dz = records.worldZ() - CENTER_Z_CM;
                if (Math.max(Math.abs(dx), Math.abs(dz)) > dynamicRange) continue;
                float[] renderMatrix = G3Transforms.instanceMatrix(records.matrix12());
                String treeKey = meshKey(resource);
                scan.instancesByTree.computeIfAbsent(treeKey, k -> new ArrayList<>()).add(renderMatrix);
                addInstanceCell(scan.instanceCellsByTree, treeKey,
                    instanceCellKey(sector, records.sourceX, records.sourceZ, records.worldX(), records.worldZ()));
                scan.resourceByTreeKey.putIfAbsent(treeKey, resource);
                scan.treePlacementDump.add(basename(resource).toLowerCase(Locale.ROOT)
                    + "\t" + records.worldX() + "\t" + records.worldY() + "\t" + records.worldZ());
                continue;
            }
            String placedResource = resource;
            MeshLodInfo lodInfo = null;
            boolean lodDescriptor = lowerResource.endsWith(".xlmsh");
            if (lodDescriptor) {
                if (!xlmshCache.containsKey(lowerResource)) {
                    MeshLodInfo parsed = null;
                    String lodPath = lodMeshLocator.find(resource);
                    try {
                        if (lodPath != null) {
                            Xlmsh lodMesh = Xlmsh.parse(vfs.read(lodPath));
                            if (!lodMesh.lodResources().isEmpty()) {
                                parsed = new MeshLodInfo(lodMesh.lodResources(), lodMesh.lodScale(), lodMesh.boundingBox());
                            }
                        }
                    } catch (Exception e) {
                        System.out.println("[original] xlmsh parse failed " + resource + ": " + e.getMessage());
                    }
                    xlmshCache.put(lowerResource, parsed);
                }
                lodInfo = xlmshCache.get(lowerResource);
                if (lodInfo == null) continue;
                resource = lodInfo.resources.get(0);
                lowerResource = resource.toLowerCase(Locale.ROOT).replace('\\', '/');
            }
            if (!lowerResource.endsWith(".xcmsh")) {
                scan.otherResourcePlacements++;
                continue;
            }
            boolean landscape = lowerResource.contains("_landscape_cell_");
            boolean globalOcean = oceanSector && (lowerResource.contains("world_oceanmesh") || lowerResource.contains("world_seamesh"));
            if (!detailSector) {
                boolean includeLandscape = landscape && landscapeSector;
                if (!includeLandscape && !globalOcean) continue;
            }
            if (globalOcean && !detailSector) scan.globalOceanPlacements++;
            if (dynamic) {
                float dx = records.worldX() - CENTER_X_CM;
                float dz = records.worldZ() - CENTER_Z_CM;
                if (Math.max(Math.abs(dx), Math.abs(dz)) > dynamicRange) continue;
            }

            float[] renderMatrix = G3Transforms.worldBakedMatrix(records.matrix12());
            if (lodInfo == null) lodInfo = MeshLodInfo.single(resource);
            String meshKey = (lodDescriptor ? "xlmsh:" + meshKey(placedResource) : "xcmsh:" + meshKey(resource));
            scan.instancesByMesh.computeIfAbsent(meshKey, k -> new ArrayList<>()).add(renderMatrix);
            long cellKey = instanceCellKey(sector, records.sourceX, records.sourceZ, records.worldX(), records.worldZ());
            addInstanceCell(scan.instanceCellsByMesh, meshKey, cellKey);
            scan.lodInfoByMeshKey.putIfAbsent(meshKey, lodInfo);
            scan.totalXcmshPlacements++;
        }
        return scan;
    }

    private BackdropScan scanBackdropFromIndex(WorldIndex index) {
        BackdropScan scan = new BackdropScan();
        java.util.Set<Integer> nodes = new java.util.HashSet<>();
        WorldIndex.RenderCursor records = index.renderRecords();
        while (records.next()) {
            int type = switch (records.kind) {
                case WorldIndex.KIND_BACKDROP_TERRAIN -> BackdropScan.TERRAIN;
                case WorldIndex.KIND_BACKDROP_WATER -> BackdropScan.WATER;
                case WorldIndex.KIND_BACKDROP_OBJECT -> BackdropScan.OBJECT;
                case WorldIndex.KIND_BACKDROP_BORDER -> BackdropScan.BORDER;
                case WorldIndex.KIND_BACKDROP_OCEAN -> BackdropScan.OCEAN;
                default -> -1;
            };
            if (type < 0) continue;
            nodes.add(records.nodeId);
            boolean enabled = switch (type) {
                case BackdropScan.TERRAIN -> LOAD_BACKDROP_TERRAIN;
                case BackdropScan.WATER -> LOAD_BACKDROP_WATER;
                case BackdropScan.OBJECT -> LOAD_BACKDROP_OBJECTS;
                case BackdropScan.BORDER -> LOAD_BACKDROP_BORDER;
                case BackdropScan.OCEAN -> LOAD_BACKDROP_OCEAN;
                default -> true;
            };
            if (!enabled) {
                scan.skippedObjects++;
                continue;
            }
            if (type == BackdropScan.OBJECT && SUPPRESS_COVERED_BACKDROP_OBJECTS && insideDetailCoverage(records.worldX(), records.worldZ())) {
                scan.suppressedCoveredObjects++;
                continue;
            }
            float[] renderMatrix = G3Transforms.worldBakedMatrix(records.matrix12());
            if (type == BackdropScan.WATER) renderMatrix[14] -= 0.05f;
            String resource = index.string(records.resourceId);
            String key = type + ":" + meshKey(resource);
            scan.instancesByMesh.computeIfAbsent(key, k -> new ArrayList<>()).add(renderMatrix);
            scan.resourceByMeshKey.putIfAbsent(key, resource);
            scan.typeByMeshKey.putIfAbsent(key, type);
            scan.placements++;
        }
        scan.parsedNodes = nodes.size();
        System.out.println("[original] backdrop scan: nodes=" + scan.parsedNodes + "/" + BACKDROP_NODES.length
            + " placements=" + scan.placements + " uniqueMeshes=" + scan.instancesByMesh.size()
            + " skippedObjects=" + scan.skippedObjects + " suppressedCoveredObjects=" + scan.suppressedCoveredObjects
            + " index=true");
        return scan;
    }

    private static boolean sectorCoordinatesInRange(int x, int z, int baseX, int baseZ, int span) {
        if (x == Integer.MIN_VALUE || z == Integer.MIN_VALUE) return false;
        return Math.max(Math.abs(x - baseX), Math.abs(z - baseZ)) <= span;
    }

    private static void scanLight(Scan scan, G3Node.Entity entity) {
        G3Node.PropertySet light = entity.propertySet("eCStaticPointLight_PS");
        if (light == null) return;
        float[] color = light.colorProperty("Color", new float[] {1f, 0.8f, 0.5f});
        float rangeCentimeters = light.floatProperty("Range", 800f);
        float[] offset = light.vectorProperty("Offset", new float[] {0f, 0f, 0f});
        float radius = Math.max(1f, rangeCentimeters / 100f);
        float intensity = Math.max(3f, Math.min(60f, radius * radius / 4f));
        scan.lights.add(new float[] {
            (entity.worldX() + offset[0]) / 100f,
            (entity.worldZ() + offset[2]) / 100f,
            (entity.worldY() + offset[1]) / 100f,
            radius,
            clamp01(color[0]), clamp01(color[1]), clamp01(color[2]),
            intensity
        });
    }

    private static float clamp01(float value) {
        return Math.max(0f, Math.min(1f, value));
    }

    private static float[] flattenLights(List<float[]> lights) {
        float[] flattened = new float[lights.size() * 8];
        for (int i = 0; i < lights.size(); i++) System.arraycopy(lights.get(i), 0, flattened, i * 8, 8);
        return flattened;
    }

    static String vegetationArchetypeKey(String diffuseTexture, String meshResource) {
        return diffuseTexture.toLowerCase(Locale.ROOT) + "|" + meshResource.toLowerCase(Locale.ROOT);
    }

    private void scanVegetation(Scan scan, G3Node node, G3Node.Entity entity, AssetLocator meshLocator, int sourceX, int sourceZ) {
        for (G3Node.PropertySet propertySet : entity.propertySets()) {
            if (!"eCVegetation_PS".equals(propertySet.className()) || propertySet.classPayload() == null) continue;
            try {
                G3Vegetation vegetation = G3Vegetation.parse(propertySet.classPayload(), node.stringtable());
                Map<Integer, String> meshKeys = new HashMap<>();
                for (G3Vegetation.Mesh mesh : vegetation.meshes()) {
                    // Embedded vegetation meshes are exact copies of their source xcmsh
                    // streams. Use the source mesh as the durable archetype identity so
                    // the persistent world index does not need to store geometry payloads.
                    String meshResource = meshLocator.find(mesh.meshFilePath());
                    if (meshResource == null) continue;
                    String diffuseTexture = String.valueOf(mesh.diffuseTexture());
                    String key = vegetationArchetypeKey(diffuseTexture, meshResource);
                    scan.vegMeshByKey.putIfAbsent(key, new VegMeshData(
                        diffuseTexture, meshResource, mesh.vertexCount(), mesh.indices().length));
                    meshKeys.put((mesh.type() << 16) | mesh.index(), key);
                }
                for (G3Vegetation.Placement placement : vegetation.placements()) {
                    String key = meshKeys.get((placement.meshType() << 16) | placement.meshIndex());
                    if (key == null) continue;
                    float[] renderMatrix = vegetationRenderMatrix(placement);
                    scan.instancesByVegMesh.computeIfAbsent(key, k -> new ArrayList<>()).add(renderMatrix);
                    addInstanceCell(scan.instanceCellsByVegMesh, key, sourceCellKey(sourceX, sourceZ));
                    scan.vegetationPlacements++;
                }
            } catch (Exception e) {
                scan.vegetationParseFailures++;
                System.out.println("[original] vegetation parse failed in " + entity.name() + ": " + e.getMessage());
            }
        }
    }

    private static float[] vegetationRenderMatrix(G3Vegetation.Placement placement) {
        return vegetationRenderMatrix(placement.x(), placement.y(), placement.z(),
            placement.qx(), placement.qy(), placement.qz(), placement.qw(),
            placement.scaleWidth(), placement.scaleHeight(), placement.colorArgb());
    }

    private static float[] vegetationRenderMatrix(float px, float py, float pz,
            float qx, float qy, float qz, float qw, float scaleWidth, float scaleHeight, int colorArgb) {
        float[] g3 = vegetationMatrix(px, py, pz, qx, qy, qz, qw, scaleWidth, scaleHeight);
        float[] render = Arrays.copyOf(G3Transforms.worldBakedMatrix(g3), InstanceLayout.GPU_INSTANCE_FLOATS);
        render[InstanceLayout.META_DATA0] = ((colorArgb >>> 16) & 0xff) / 255f;
        render[InstanceLayout.META_DATA1] = ((colorArgb >>> 8) & 0xff) / 255f;
        render[InstanceLayout.META_DATA2] = (colorArgb & 0xff) / 255f;
        return render;
    }

    private static float[] vegetationMatrix(float px, float py, float pz,
            float qx, float qy, float qz, float qw, float scaleWidth, float scaleHeight) {
        float x = qx, y = qy, z = qz, w = qw;
        float length = (float)Math.sqrt(x*x + y*y + z*z + w*w);
        if (length > 0f) { x /= length; y /= length; z /= length; w /= length; }
        float sw = scaleWidth, sh = scaleHeight;
        return new float[] {
            (1f - 2f * (z*z + y*y)) * sw,
            (2f * x*y + 2f * z*w) * sw,
            (2f * x*z - 2f * y*w) * sw,
            (2f * x*y - 2f * z*w) * sh,
            (1f - 2f * (x*x + z*z)) * sh,
            (2f * y*z + 2f * x*w) * sh,
            (2f * x*z + 2f * y*w) * sw,
            (2f * y*z - 2f * x*w) * sw,
            (1f - 2f * (x*x + y*y)) * sw,
            px, py, pz
        };
    }

    private static void writeBackdropClipMetadata(float[] instances) {
        float centerX = sectorCenter(CENTER_X_CM) / 100f;
        float centerY = sectorCenter(CENTER_Z_CM) / 100f;
        float halfExtent = BACKDROP_CLIP ? (RADIUS_SECTORS * 10_000f + 25_000f) / 100f : -1f;
        for (int i = 0; i < instances.length; i += InstanceLayout.CPU_INSTANCE_FLOATS) {
            instances[i + InstanceLayout.META_DATA0] = centerX;
            instances[i + InstanceLayout.META_DATA1] = centerY;
            instances[i + InstanceLayout.META_DATA2] = halfExtent;
        }
    }

    private static void addLandscapeCoverage(Scan scan, Xcmsh mesh) {
        float minX = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        boolean positions = false;
        for (Xcmsh.MeshElement element : mesh.elements()) {
            float[] elementPositions = element.positions();
            if (elementPositions == null) continue;
            positions = true;
            for (int i = 0; i < elementPositions.length; i += 3) {
                minX = Math.min(minX, elementPositions[i]);
                maxX = Math.max(maxX, elementPositions[i]);
                minZ = Math.min(minZ, elementPositions[i + 2]);
                maxZ = Math.max(maxZ, elementPositions[i + 2]);
            }
        }
        if (!positions) return;
        // xcmsh landscape vertices are world-baked Gothic centimetres. Mark every
        // 100 m world-sector cell touched by the actual geometry bounds rather
        // than relying on the sparse sector file that happened to store the cell.
        int firstX = Math.floorDiv((int) Math.floor(minX - 1f), 10_000);
        int lastX = Math.floorDiv((int) Math.floor(maxX + 1f), 10_000);
        int firstZ = Math.floorDiv((int) Math.floor(minZ - 1f), 10_000);
        int lastZ = Math.floorDiv((int) Math.floor(maxZ + 1f), 10_000);
        for (int x = firstX; x <= lastX; x++) {
            for (int z = firstZ; z <= lastZ; z++) scan.landscapeCells.add(packCell(x, z));
        }
    }

    private void createBackdropCoverage(Scan scan) {
        if (!LOAD_BACKDROP || !BACKDROP_CLIP || scan.landscapeCells.isEmpty()) return;
        ByteBuffer data = ByteBuffer.allocate(BACKDROP_COVERAGE_SIZE * BACKDROP_COVERAGE_SIZE);
        int written = 0;
        for (long key : scan.landscapeCells) {
            int cellX = (int) (key >> 32);
            int cellZ = (int) key;
            int x = cellX + BACKDROP_COVERAGE_HALF_CELLS;
            int z = cellZ + BACKDROP_COVERAGE_HALF_CELLS;
            if (x < 0 || x >= BACKDROP_COVERAGE_SIZE || z < 0 || z >= BACKDROP_COVERAGE_SIZE) continue;
            int offset = z * BACKDROP_COVERAGE_SIZE + x;
            if (data.get(offset) == 0) written++;
            data.put(offset, (byte) 255);
        }
        backdropCoverage = textures.uploadRawTexture("backdrop_landscape_coverage",
            BACKDROP_COVERAGE_SIZE, BACKDROP_COVERAGE_SIZE, VK11.VK_FORMAT_R8_UNORM, data);
        System.out.println("[original] backdrop landscape coverage: cells=" + written
            + " grid=" + BACKDROP_COVERAGE_SIZE + "x" + BACKDROP_COVERAGE_SIZE);
    }

    private void createBaseMaterials() {
        ByteBuffer fallbackBuf = ByteBuffer.wrap(new byte[]{(byte)160,(byte)160,(byte)160,(byte)255});
        Material fallback = textures.uploadTextureData("__fallback__", 1, 1, fallbackBuf);
        mats.add(fallback);
        mats.materialIndex.put("__fallback__", 0);

        ByteBuffer waterBuf = ByteBuffer.wrap(new byte[]{0,(byte)128,0,(byte)128}); // DXT5nm flat normal: x=alpha=.5, y=green=.5
        Material water = textures.uploadTextureData("__water__", 1, 1, waterBuf);
        mats.add(water);
        mats.waterMaterialIndex = mats.materials.size() - 1;

        Material invisible = textures.uploadTextureData("__invisible__", 1, 1, ByteBuffer.wrap(new byte[]{0, 0, 0, 0}));
        invisible.maskRef = 0.5f;
        mats.add(invisible);
        mats.invisibleMaterialIndex = mats.materials.size() - 1;
    }

    private void loadGeometryAndMaterials(G3Vfs vfs, Scan scan, BackdropScan backdropScan, AssetLocator meshLocator,
            AssetLocator materialLocator, AssetLocator imageLocator, AssetLocator speedTreeLocator) throws IOException {
        sampler = new VulkanSampler.Builder().setMaxLod(32)
            .setAddressModeU(VK11.VK_SAMPLER_ADDRESS_MODE_REPEAT)
            .setAddressModeV(VK11.VK_SAMPLER_ADDRESS_MODE_REPEAT)
            .build(device);
        Map<String, GpuMesh> geometryByKey = new LinkedHashMap<>();
        Map<String, GpuMesh[]> meshLodsByKey = new LinkedHashMap<>();
        java.util.Set<String> materialNames = new java.util.LinkedHashSet<>();
        int meshIndex = 0;
        int lodMeshes = 0;
        boolean truncatedLodChain = false;
        for (Map.Entry<String, List<float[]>> entry : scan.instancesByMesh.entrySet()) {
            String meshKey = entry.getKey();
            MeshLodInfo lodInfo = scan.lodInfoByMeshKey.get(meshKey);
            if (lodInfo == null || lodInfo.resources.isEmpty()) continue;
            int wantedLevels = Math.min(lodInfo.resources.size(), 5);
            truncatedLodChain |= lodInfo.resources.size() > wantedLevels;
            List<GpuMesh> levels = new ArrayList<>(wantedLevels);
            for (int level = 0; level < wantedLevels; level++) {
                String resource = lodInfo.resources.get(level);
                String meshPath = meshLocator.find(resource);
                if (meshPath == null) {
                    if (level == 0) System.out.println("[original] mesh not found: " + resource);
                    break;
                }
                try {
                    Xcmsh mesh = Xcmsh.parse(vfs.read(meshPath));
                    if (level == 0 && meshKey.contains("_landscape_cell_")) addLandscapeCoverage(scan, mesh);
                    GpuMesh gpuMesh = uploadXcmsh(mesh);
                    if (gpuMesh == null) break;
                    levels.add(gpuMesh);
                    lodMeshes++;
                    for (String materialName : gpuMesh.rangeMaterialName) materialNames.add(materialName);
                } catch (Exception e) {
                    System.out.println("[original] mesh load failed " + meshPath + ": " + e.getMessage());
                    break;
                }
            }
            if (!levels.isEmpty()) {
                GpuMesh[] levelArray = levels.toArray(GpuMesh[]::new);
                meshLodsByKey.put(meshKey, levelArray);
                geometryByKey.put(meshKey, levelArray[0]);
            }
            if (++meshIndex % 100 == 0) {
                System.out.println("[original] meshes " + meshIndex + "/" + scan.instancesByMesh.size());
                uploader.flushUploads();
            }
        }
        if (truncatedLodChain) System.out.println("[original] warning: xlmsh LOD chains truncated at 5 levels");
        System.out.println("[original] xcmsh lod meshes uploaded=" + lodMeshes + " meshKeys=" + scan.instancesByMesh.size());
        createBackdropCoverage(scan);

        Map<String, GpuMesh> backdropGeometryByKey = new LinkedHashMap<>();
        int backdropMeshes = 0, backdropFailures = 0;
        for (Map.Entry<String, List<float[]>> entry : backdropScan.instancesByMesh.entrySet()) {
            String meshKey = entry.getKey();
            String resource = backdropScan.resourceByMeshKey.get(meshKey);
            String meshPath = meshLocator.find(resource);
            if (meshPath == null) {
                backdropFailures++;
                System.out.println("[original] backdrop mesh not found: " + resource);
                continue;
            }
            try {
                Xcmsh mesh = Xcmsh.parse(vfs.read(meshPath));
                GpuMesh gpuMesh = uploadXcmsh(mesh);
                if (gpuMesh != null) {
                    backdropGeometryByKey.put(meshKey, gpuMesh);
                    backdropMeshes++;
                    for (String materialName : gpuMesh.rangeMaterialName) materialNames.add(materialName);
                }
            } catch (Exception e) {
                backdropFailures++;
                System.out.println("[original] backdrop mesh load failed " + meshPath + ": " + e.getMessage());
            }
        }
        System.out.println("[original] backdrop meshes uploaded=" + backdropMeshes
            + " failed=" + backdropFailures);
        for (Map.Entry<String, VegMeshData> entry : scan.vegMeshByKey.entrySet()) {
            if (!scan.instancesByVegMesh.containsKey(entry.getKey())) continue;
            try {
                VegMeshData archetype = entry.getValue();
                String meshPath = meshLocator.find(archetype.meshResource);
                if (meshPath == null) throw new IOException("source xcmsh not found: " + archetype.meshResource);
                Xcmsh sourceMesh = Xcmsh.parse(vfs.read(meshPath));
                Xcmsh.MeshElement sourceElement = null;
                for (Xcmsh.MeshElement element : sourceMesh.elements()) {
                    if (element.vertexCount() == archetype.expectedVertexCount
                        && element.indices() != null && element.indices().length == archetype.expectedIndexCount) {
                        sourceElement = element;
                        break;
                    }
                }
                if (sourceElement == null) throw new IOException("no matching xcmsh element in " + meshPath);
                GpuMesh gpuMesh = uploadVegetationMesh(new VegMeshData(archetype.diffuseTexture, meshPath, sourceElement));
                if (gpuMesh != null) {
                    geometryByKey.put("veg:" + entry.getKey(), gpuMesh);
                    for (String materialName : gpuMesh.rangeMaterialName) materialNames.add(materialName);
                }
            } catch (Exception e) {
                System.out.println("[original] vegetation mesh load failed " + entry.getKey() + ": " + e.getMessage());
            }
        }
        int treeMeshes = 0, treeFailures = 0;
        Map<String, GpuMesh[]> treeLevelsByKey = new LinkedHashMap<>();
        Map<String, SptRuntimeTree.Built[]> treeBuiltByKey = new LinkedHashMap<>();
        Map<String, Integer> treeMeshCountByKey = new HashMap<>();
        for (Map.Entry<String, List<float[]>> entry : scan.instancesByTree.entrySet()) {
            String resource = scan.resourceByTreeKey.get(entry.getKey());
            String treePath = speedTreeLocator.find(resource);
            if (treePath == null) {
                treeFailures++;
                System.out.println("[original] speedtree not found: " + resource);
                continue;
            }
            try {
                SptRuntimeTree.Built[] built = SptRuntimeTree.buildLevels(vfs.read(treePath), 1200);
                GpuMesh[] levels = new GpuMesh[built.length];
                for (int l = 0; l < built.length; l++) {
                    levels[l] = uploadSpeedTree(built[l]);
                    if (levels[l] == null) { levels = java.util.Arrays.copyOf(levels, l); break; }
                    for (String materialName : levels[l].rangeMaterialName) materialNames.add(materialName);
                }
                if (levels.length > 0) {
                    geometryByKey.put("tree:" + entry.getKey(), levels[0]);
                    treeLevelsByKey.put(entry.getKey(), levels);
                    treeBuiltByKey.put(entry.getKey(), java.util.Arrays.copyOf(built, levels.length));
                    treeMeshes++;
                }
            } catch (Exception e) {
                treeFailures++;
                System.out.println("[original] speedtree load failed " + treePath + ": " + e.getMessage());
            }
        }
        System.out.println("[original] speedtrees generated=" + treeMeshes + " failed=" + treeFailures);
        uploader.flushUploads();

        uploadOriginalMaterials(vfs, materialNames, materialLocator, imageLocator);
        bakeTreeCards(vfs, treeBuiltByKey, treeLevelsByKey, treeMeshCountByKey, materialLocator, imageLocator);
        uploader.flushUploads();

        float minX=Float.MAX_VALUE, minY=Float.MAX_VALUE, minZ=Float.MAX_VALUE;
        float maxX=-Float.MAX_VALUE, maxY=-Float.MAX_VALUE, maxZ=-Float.MAX_VALUE;
        for (Map.Entry<String, List<float[]>> entry : scan.instancesByMesh.entrySet()) {
            GpuMesh[] levels = meshLodsByKey.get(entry.getKey());
            if (levels == null || levels.length == 0) continue;
            GpuMesh gpuMesh = levels[0];
            MeshLodInfo lodInfo = scan.lodInfoByMeshKey.get(entry.getKey());
            MeshSet meshSet = new MeshSet();
            meshSet.lod0 = gpuMesh;
            meshSet.instanceCount = entry.getValue().size();
            float[] selectionBounds = selectionBounds(gpuMesh, lodInfo);
            InstanceBuild instanceBuild = buildInstanceData(entry.getValue(), scan.instanceCellsByMesh.get(entry.getKey()),
                selectionBounds[0], selectionBounds[1], selectionBounds[2], selectionBounds[3]);
            meshSet.instances = instanceBuild.data;
            if (USE_INSTANCE_CELLS) {
                meshSet.cellFirst = instanceBuild.cellFirst;
                meshSet.cellCount = instanceBuild.cellCount;
                meshSet.cellSphere = instanceBuild.cellSphere;
            }
            if (levels.length > 1) {
                meshSet.meshLevels = levels;
                meshSet.meshLodScale = lodInfo == null ? 1f : lodInfo.lodScale;
                initialiseLodState(meshSet);
            }
            for (GpuMesh level : levels) {
                resolveMaterials(level);
                for (int r = 0; r < level.rangeMaterial.length; r++) {
                    Material material = mats.materials.get(level.rangeMaterial[r]);
                    if (material.blend || level.rangeMaterial[r] == mats.waterMaterialIndex) meshSet.hasBlend = true;
                    else meshSet.hasOpaque = true;
                }
            }
            totalInstances += meshSet.instanceCount;
            meshSets.add(meshSet);
            for (int i = 0; i < meshSet.instanceCount; i++) {
                int d = i * InstanceLayout.CPU_INSTANCE_FLOATS;
                minX=Math.min(minX,meshSet.instances[d+12]); maxX=Math.max(maxX,meshSet.instances[d+12]);
                minY=Math.min(minY,meshSet.instances[d+13]); maxY=Math.max(maxY,meshSet.instances[d+13]);
                minZ=Math.min(minZ,meshSet.instances[d+14]); maxZ=Math.max(maxZ,meshSet.instances[d+14]);
            }
        }
        int backdropInstances = 0;
        for (Map.Entry<String, List<float[]>> entry : backdropScan.instancesByMesh.entrySet()) {
            GpuMesh gpuMesh = backdropGeometryByKey.get(entry.getKey());
            if (gpuMesh == null) continue;
            MeshSet meshSet = new MeshSet();
            meshSet.lod0 = gpuMesh;
            meshSet.instanceCount = entry.getValue().size();
            meshSet.instances = buildInstanceData(entry.getValue(), gpuMesh);
            meshSet.backdrop = true;
            resolveMaterials(gpuMesh);
            int type = backdropScan.typeByMeshKey.get(entry.getKey());
            boolean unclippedBarrier = entry.getKey().contains("magic_barrier");
            if ((type == BackdropScan.TERRAIN || type == BackdropScan.OBJECT) && !unclippedBarrier) {
                writeBackdropClipMetadata(meshSet.instances);
                meshSet.graphModeBits = type == BackdropScan.OBJECT ? 512 | 2048 : 512;
            }
            for (int r = 0; r < gpuMesh.rangeMaterial.length; r++) {
                Material material = mats.materials.get(gpuMesh.rangeMaterial[r]);
                if (material.blend || gpuMesh.rangeMaterial[r] == mats.waterMaterialIndex) meshSet.hasBlend = true;
                else meshSet.hasOpaque = true;
            }
            totalInstances += meshSet.instanceCount;
            backdropInstances += meshSet.instanceCount;
            meshSets.add(meshSet);
        }
        if (backdropInstances > 0) {
            System.out.println("[original] backdrop instances=" + backdropInstances);
        }
        for (Map.Entry<String, List<float[]>> entry : scan.instancesByVegMesh.entrySet()) {
            GpuMesh gpuMesh = geometryByKey.get("veg:" + entry.getKey());
            if (gpuMesh == null) continue;
            MeshSet meshSet = new MeshSet();
            meshSet.lod0 = gpuMesh;
            meshSet.paintedVegetation = true;
            meshSet.instanceCount = entry.getValue().size();
            InstanceBuild instanceBuild = buildInstanceData(entry.getValue(), scan.instanceCellsByVegMesh.get(entry.getKey()), gpuMesh);
            meshSet.instances = instanceBuild.data;
            if (USE_INSTANCE_CELLS) {
                meshSet.cellFirst = instanceBuild.cellFirst;
                meshSet.cellCount = instanceBuild.cellCount;
                meshSet.cellSphere = instanceBuild.cellSphere;
            }
            resolveMaterials(gpuMesh);
            meshSet.hasOpaque = true;
            totalInstances += meshSet.instanceCount;
            meshSets.add(meshSet);
            for (int i = 0; i < meshSet.instanceCount; i++) {
                int d = i * InstanceLayout.CPU_INSTANCE_FLOATS;
                minX=Math.min(minX,meshSet.instances[d+12]); maxX=Math.max(maxX,meshSet.instances[d+12]);
                minY=Math.min(minY,meshSet.instances[d+13]); maxY=Math.max(maxY,meshSet.instances[d+13]);
                minZ=Math.min(minZ,meshSet.instances[d+14]); maxZ=Math.max(maxZ,meshSet.instances[d+14]);
            }
        }
        for (Map.Entry<String, List<float[]>> entry : scan.instancesByTree.entrySet()) {
            GpuMesh gpuMesh = geometryByKey.get("tree:" + entry.getKey());
            if (gpuMesh == null) continue;
            MeshSet meshSet = new MeshSet();
            meshSet.lod0 = gpuMesh;
            meshSet.instanceCount = entry.getValue().size();
            InstanceBuild instanceBuild = buildInstanceData(entry.getValue(), scan.instanceCellsByTree.get(entry.getKey()), gpuMesh);
            meshSet.instances = instanceBuild.data;
            if (USE_INSTANCE_CELLS) {
                meshSet.cellFirst = instanceBuild.cellFirst;
                meshSet.cellCount = instanceBuild.cellCount;
                meshSet.cellSphere = instanceBuild.cellSphere;
            }
            GpuMesh[] levels = treeLevelsByKey.get(entry.getKey());
            if (levels.length > 1) {
                meshSet.treeLevels = levels;
                meshSet.treeMeshCount = treeMeshCountByKey.getOrDefault(entry.getKey(), levels.length);
                initialiseLodState(meshSet);
            }
            for (GpuMesh level : levels) {
                resolveMaterials(level);
                for (int r = 0; r < level.rangeMaterial.length; r++) {
                    Material material = mats.materials.get(level.rangeMaterial[r]);
                    if (material.blend) meshSet.hasBlend = true;
                    else meshSet.hasOpaque = true;
                }
            }
            totalInstances += meshSet.instanceCount;
            meshSets.add(meshSet);
            for (int i = 0; i < meshSet.instanceCount; i++) {
                int d = i * InstanceLayout.CPU_INSTANCE_FLOATS;
                minX=Math.min(minX,meshSet.instances[d+12]); maxX=Math.max(maxX,meshSet.instances[d+12]);
                minY=Math.min(minY,meshSet.instances[d+13]); maxY=Math.max(maxY,meshSet.instances[d+13]);
                minZ=Math.min(minZ,meshSet.instances[d+14]); maxZ=Math.max(maxZ,meshSet.instances[d+14]);
            }
        }
        if (totalInstances > 0) {
            System.out.println("[original] placement bounds render=(" + minX + ".." + maxX + ", "
                + minY + ".." + maxY + ", " + minZ + ".." + maxZ + ")");
        }
    }

    /** Shader bit: raise alpha with the sampled mip so alpha-tested foliage does not thin out with distance. */
    private static final int COVERAGE_BIT = 4096;

    private static boolean keepFoliageCoverage() {
        return TreeMode.current() == TreeMode.EXACTV2 && !"0".equals(System.getProperty("artemis.foliageCoverage"));
    }

    /**
     * Adanos-style tree impostor: bake an 8-view cylindrical atlas from the chosen source mesh
     * level and append a 4-vertex card mesh as the last entry of the tree's level array.
     * -Dartemis.treeCards=0 disables; -Dartemis.treeCardSource=last|0 picks the bake source.
     */
    private void bakeTreeCards(G3Vfs vfs, Map<String, SptRuntimeTree.Built[]> builtByKey, Map<String, GpuMesh[]> levelsByKey,
            Map<String, Integer> meshCountByKey, AssetLocator materialLocator, AssetLocator imageLocator) {
        if (TreeMode.current() == TreeMode.LEGACY || "0".equals(System.getProperty("artemis.treeCards"))) return;
        boolean sourceLast = !"0".equals(System.getProperty("artemis.treeCardSource",
            TreeMode.current() == TreeMode.EXACTV2 ? "0" : "last"));
        Map<String, ca.artemis.game.assets.XimgDecoder> texCache = new HashMap<>();
        int baked = 0;
        long t0 = System.nanoTime();
        for (Map.Entry<String, SptRuntimeTree.Built[]> entry : builtByKey.entrySet()) {
            try {
                SptRuntimeTree.Built[] built = entry.getValue();
                SptRuntimeTree.Built full = built[0];
                SptRuntimeTree.Built source = sourceLast ? built[built.length - 1] : full;
                String[] names = {full.barkMaterial, full.leafMaterial, full.frondMaterial};
                // card extents always come from the full-detail tree
                SptRuntimeTree.Part[] fullParts = {full.bark, full.leaves, full.fronds};
                SptRuntimeTree.Part[] srcParts = {source.bark, source.leaves, source.fronds};
                boolean[] leafFlag = {false, true, false};
                float[] ext = ca.artemis.game.world.speedtree.TreeImpostorBaker.extents(fullParts, leafFlag);
                java.util.List<ca.artemis.game.world.speedtree.TreeImpostorBaker.Range> ranges = new ArrayList<>();
                for (int p = 0; p < 3; p++) {
                    if (srcParts[p].positions.length == 0 || srcParts[p].indices.length == 0) continue;
                    ca.artemis.game.world.speedtree.TreeImpostorBaker.Range r = new ca.artemis.game.world.speedtree.TreeImpostorBaker.Range();
                    r.part = srcParts[p];
                    r.leaf = p == 1;
                    String name = names[p];
                    if (name != null && !name.isEmpty()) {
                        ca.artemis.game.assets.XimgDecoder tex = texCache.computeIfAbsent(name, n -> cpuDiffuse(vfs, n, materialLocator, imageLocator));
                        if (tex != null) { r.texture = tex.argb; r.texW = tex.width; r.texH = tex.height; }
                        Integer mi = mats.materialIndex.get(name.toLowerCase(Locale.ROOT));
                        if (mi != null) r.alphaRef = mats.materials.get(mi).maskRef;
                    }
                    ranges.add(r);
                }
                var result = ca.artemis.game.world.speedtree.TreeImpostorBaker.bake(
                    ranges.toArray(new ca.artemis.game.world.speedtree.TreeImpostorBaker.Range[0]), ext[0], ext[1], ext[2]);
                if (System.getProperty("artemis.dumpTreeCards") != null) {
                    java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(
                        ca.artemis.game.world.speedtree.TreeImpostorBaker.ATLAS_W, ca.artemis.game.world.speedtree.TreeImpostorBaker.ATLAS_H,
                        java.awt.image.BufferedImage.TYPE_INT_ARGB);
                    img.setRGB(0, 0, img.getWidth(), img.getHeight(), result.argb, 0, img.getWidth());
                    java.nio.file.Path dir = Path.of(System.getProperty("artemis.dumpTreeCards"));
                    java.nio.file.Files.createDirectories(dir);
                    javax.imageio.ImageIO.write(img, "png", dir.resolve(entry.getKey().replaceAll("[^A-Za-z0-9_.-]", "_") + ".png").toFile());
                }
                ByteBuffer rgba = org.lwjgl.system.MemoryUtil.memAlloc(result.argb.length * 4);
                try {
                    for (int px : result.argb) {
                        rgba.put((byte) ((px >> 16) & 0xFF)).put((byte) ((px >> 8) & 0xFF)).put((byte) (px & 0xFF)).put((byte) ((px >> 24) & 0xFF));
                    }
                    rgba.flip();
                    String cardName = "treecard:" + entry.getKey();
                    Material mat = textures.uploadTextureData(cardName, ca.artemis.game.world.speedtree.TreeImpostorBaker.ATLAS_W,
                        ca.artemis.game.world.speedtree.TreeImpostorBaker.ATLAS_H, rgba, VK11.VK_FORMAT_R8G8B8A8_SRGB, 4);
                    mat.maskRef = 0.5f;
                    if (keepFoliageCoverage()) mat.graphMode |= COVERAGE_BIT;
                    mats.materialIndex.put(cardName.toLowerCase(Locale.ROOT), mats.materials.size());
                    mats.add(mat);
                    GpuMesh[] old = levelsByKey.get(entry.getKey());
                    GpuMesh[] withCard = java.util.Arrays.copyOf(old, old.length + 1);
                    withCard[old.length] = uploadTreeCard(result.halfWidth, result.halfHeight, result.centerY, cardName);
                    meshCountByKey.put(entry.getKey(), old.length);
                    levelsByKey.put(entry.getKey(), withCard);
                    baked++;
                } finally {
                    org.lwjgl.system.MemoryUtil.memFree(rgba);
                }
            } catch (Exception e) {
                System.out.println("[original] tree card bake failed " + entry.getKey() + ": " + e);
            }
        }
        System.out.printf("[original] tree impostor cards baked=%d in %.0f ms (source=%s)%n", baked, (System.nanoTime() - t0) / 1e6, sourceLast ? "last mesh LOD" : "LOD0");
    }

    private ca.artemis.game.assets.XimgDecoder cpuDiffuse(G3Vfs vfs, String materialName, AssetLocator materialLocator, AssetLocator imageLocator) {
        try {
            String materialPath = materialLocator.find(materialName);
            if (materialPath == null) return null;
            Xshmat xshmat = Xshmat.parse(vfs.read(materialPath));
            Xshmat.DiffuseGraph graph = xshmat.diffuseGraph();
            String diffuse = graph.supported && graph.first != null ? graph.first.colorTexture : xshmat.diffuseTexture();
            String imagePath = imageLocator.findImage(diffuse);
            if (imagePath == null) return null;
            return ca.artemis.game.assets.XimgDecoder.decode(Ximg.parse(vfs.read(imagePath)));
        } catch (Exception e) {
            return null;
        }
    }

    /** Vertical card quad: pos = (right, up, 0) offsets, normal = local card centre, uv = atlas tile coords. */
    private GpuMesh uploadTreeCard(float halfW, float halfH, float centerY, String materialName) {
        float[] vertices = new float[4 * 12];
        float[][] corners = {{-1, 1, 0, 1}, {1, 1, 1, 1}, {1, -1, 1, 0}, {-1, -1, 0, 0}};
        for (int v = 0; v < 4; v++) {
            int o = v * 12;
            vertices[o] = corners[v][0] * halfW;
            vertices[o + 1] = corners[v][1] * halfH;
            vertices[o + 3] = 0f; vertices[o + 4] = centerY; vertices[o + 5] = 0f;
            vertices[o + 6] = corners[v][2]; vertices[o + 7] = corners[v][3];
            vertices[o + 8] = 1f;
        }
        int[] indices = {0, 1, 2, 0, 2, 3};
        GpuMesh gpuMesh = new GpuMesh();
        gpuMesh.vertexBuffer = new VulkanBuffer.Builder()
            .setLength(4).setSize(48)
            .setBufferUsage(VK11.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
            .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
            .build(allocator);
        uploader.queueUpload(gpuMesh.vertexBuffer, toByteBuffer(vertices));
        gpuMesh.indexBuffer = new VulkanBuffer.Builder()
            .setLength(6).setSize(4)
            .setBufferUsage(VK11.VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
            .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
            .build(allocator);
        uploader.queueUpload(gpuMesh.indexBuffer, toByteBuffer(indices));
        gpuMesh.rangeFirst = new int[] {0};
        gpuMesh.rangeCount = new int[] {6};
        gpuMesh.rangeMaterialName = new String[] {materialName};
        gpuMesh.rangeMaterial = new int[1];
        gpuMesh.boundsCenter = new float[] {0f, centerY, 0f};
        gpuMesh.boundsRadius = (float) Math.hypot(halfW, halfH);
        return gpuMesh;
    }

    /**
     * Replaces the generated flat-water placeholder with the original eCShaderWater
     * bump textures. Gothic uses the DXT5nm convention: x in alpha, y in green.
     */
    private void upgradeWaterMaterial(G3Vfs vfs, AssetLocator imageLocator, Xshmat xshmat) {
        Material water = mats.materials.get(mats.waterMaterialIndex);
        if (!"__water__".equals(water.name)) return;
        String staticBump = xshmat.textureByRole().get("staticBump");
        if (staticBump == null) return;
        try {
            String staticImagePath = imageLocator.findImage(staticBump);
            if (staticImagePath == null) return;
            Material staticNormal = textures.uploadTextureXimg("__water_static_normal__",
                Ximg.parse(vfs.read(staticImagePath)), false);
            water.view.close();
            water.image.close();
            water.image = staticNormal.image;
            water.view = staticNormal.view;

            String flowingBump = xshmat.textureByRole().get("flowingBump");
            String flowingImagePath = imageLocator.findImage(flowingBump);
            if (flowingImagePath != null && !flowingImagePath.equals(staticImagePath)) {
                Material flowingNormal = textures.uploadTextureXimg("__water_flowing_normal__",
                    Ximg.parse(vfs.read(flowingImagePath)), false);
                water.image2 = flowingNormal.image;
                water.view2 = flowingNormal.view;
            }
            water.name = "__water_original__";
            System.out.println("[original] water normal textures loaded: " + staticBump
                + (flowingBump != null ? ", " + flowingBump : ""));
        } catch (Exception e) {
            System.out.println("[original] water normal texture fallback: " + e.getMessage());
        }
    }

    private void uploadOriginalMaterials(G3Vfs vfs, java.util.Set<String> materialNames,
            AssetLocator materialLocator, AssetLocator imageLocator) {
        int uploaded = 0, missing = 0;
        List<String> sortedMaterialNames = new ArrayList<>(materialNames);
        sortedMaterialNames.sort(String.CASE_INSENSITIVE_ORDER);
        String preferredWaterKey = null;
        for (String materialName : sortedMaterialNames) {
            if ("g3_myrtana_water_ocean_01_a.xshmat".equals(materialName.toLowerCase(Locale.ROOT))) {
                preferredWaterKey = materialName.toLowerCase(Locale.ROOT);
                break;
            }
        }
        for (String materialName : sortedMaterialNames) {
            String key = materialName.toLowerCase(Locale.ROOT);
            if (mats.materialIndex.containsKey(key)) continue;
            try {
                if (materialName.startsWith("vegtexture:")) {
                    String textureName = materialName.substring("vegtexture:".length());
                    String imagePath = imageLocator.findImage(textureName);
                    if (imagePath == null) throw new IOException("vegetation diffuse ximg not found: " + textureName);
                    Ximg ximg = Ximg.parse(vfs.read(imagePath));
                    Material material = textures.uploadTextureXimg(materialName, ximg);
                    // Gothic's painted vegetation uses the diffuse alpha channel as
                    // leaf/card coverage rather than specular payload. Preserve it as
                    // alpha-tested coverage until the exact vegetation shader path is ported.
                    material.maskRef = 100f / 255f;
                    material.graphMode = 16 | 32;
                    mats.materialIndex.put(key, mats.materials.size());
                    mats.add(material);
                    uploaded++;
                    continue;
                }
                String materialPath = materialLocator.find(materialName);
                if (materialPath == null) throw new IOException("material not found");
                Xshmat xshmat = Xshmat.parse(vfs.read(materialPath));
                String lowerName = materialName.toLowerCase(Locale.ROOT);
                if (System.getProperty("artemis.dumpMaterials") != null && (lowerName.contains("fall") || lowerName.contains("water") || lowerName.contains("river") || lowerName.contains("foam"))) System.out.println("[mat] " + materialName + " shader=" + xshmat.shaderClass() + " blend=" + xshmat.blendMode() + " diffuse=" + xshmat.diffuseTexture());
                boolean isWater = "eCShaderWater".equalsIgnoreCase(xshmat.shaderClass())
                    || ((lowerName.contains("water") || lowerName.contains("rivermesh"))
                        && !lowerName.contains("fall") && !lowerName.contains("lily") && !lowerName.contains("plant"));
                if (isWater) {
                    if (!lowerName.contains("depth") && (preferredWaterKey == null || preferredWaterKey.equals(key)))
                        upgradeWaterMaterial(vfs, imageLocator, xshmat);
                    mats.materialIndex.put(key, lowerName.contains("depth") ? mats.invisibleMaterialIndex : mats.waterMaterialIndex);
                    continue;
                }
                if (xshmat.blendMode() == 8) {
                    mats.materialIndex.put(key, mats.invisibleMaterialIndex);
                    continue;
                }
                Xshmat.DiffuseGraph graph = xshmat.diffuseGraph();
                String diffuse = graph.supported && graph.first != null ? graph.first.colorTexture : xshmat.diffuseTexture();
                String imagePath = imageLocator.findImage(diffuse);
                if (imagePath == null) throw new IOException("diffuse ximg not found: " + diffuse);
                Ximg ximg = Ximg.parse(vfs.read(imagePath));
                Material material = textures.uploadTextureXimg(materialName, ximg);
                material.graphMode = 8;
                if ("eCShaderLeaf".equals(xshmat.shaderClass()) || lowerName.contains("speedtree") || lowerName.startsWith("g3_spt_")) {
                    material.graphMode |= 16;
                }
                if (lowerName.endsWith("_leafs")) {
                    // 64: exact SpeedTree leaves (Adanos tree-local axes); 128: legacy cards (view-matrix right/up)
                    material.graphMode |= TreeMode.current() != TreeMode.LEGACY ? 64 : 128;
                }
                if (keepFoliageCoverage() && (lowerName.endsWith("_leafs") || lowerName.endsWith("_fronds"))) {
                    material.graphMode |= COVERAGE_BIT;
                }
                if (graph.supported && graph.first != null) {
                    material.graphMode |= 8 | graph.shaderMode();
                    material.uvScales[0] = graph.first.colorScale;
                    material.uvScales[1] = graph.first.detailScale;
                    material.uvScales[2] = graph.second.colorScale;
                    material.uvScales[3] = graph.second.detailScale;
                    attachGraphTexture(vfs, imageLocator, material, 2, graph.first.detailTexture, diffuse, materialName + "#detailA");
                    if (graph.vertexAlphaBlend) {
                        attachGraphTexture(vfs, imageLocator, material, 3, graph.second.colorTexture, diffuse, materialName + "#colorB");
                        attachGraphTexture(vfs, imageLocator, material, 4, graph.second.detailTexture, diffuse, materialName + "#detailB");
                    }
                }
                if (xshmat.blendMode() == 1) {
                    // A zero original MaskReference means D3D alpha-test > 0. Use a
                    // tiny positive reference rather than treating zero as "disabled".
                    material.maskRef = xshmat.maskReference() == 0 ? 100f / 255f : xshmat.maskReference() / 255f;
                }
                if (xshmat.blendMode() == 2 || xshmat.blendMode() == 4 || xshmat.blendMode() == 5) material.blend = true;
                if (xshmat.blendMode() == 7) { // 'brighten': additive in the original renderer
                    material.blend = true;
                    material.additive = true;
                    if (lowerName.contains("water_falls")) material.graphMode |= 256;
                }
                material.useDepthBias = xshmat.useDepthBias();
                mats.materialIndex.put(key, mats.materials.size());
                mats.add(material);
                uploaded++;
            } catch (Exception e) {
                mats.materialIndex.put(key, 0);
                missing++;
                System.out.println("[original] material fallback " + materialName + ": " + e.getMessage());
            }
        }
        System.out.println("[original] materials uploaded=" + uploaded + " fallback=" + missing);
    }

    private void attachGraphTexture(G3Vfs vfs, AssetLocator imageLocator, Material target, int slot,
            String texturePath, String primaryTexturePath, String logicalName) throws IOException {
        if (texturePath == null || texturePath.isEmpty()) return;
        String key = Xshmat.compiledImageName(texturePath);
        if (key != null && key.equals(Xshmat.compiledImageName(primaryTexturePath))) return; // primary view already correct
        String imagePath = imageLocator.findImage(texturePath);
        if (imagePath == null) throw new IOException("diffuse graph ximg not found: " + texturePath);
        Material extra = textures.uploadTextureXimg(logicalName, Ximg.parse(vfs.read(imagePath)));
        if (slot == 2) {
            target.image2 = extra.image;
            target.view2 = extra.view;
        } else if (slot == 3) {
            target.image3 = extra.image;
            target.view3 = extra.view;
        } else if (slot == 4) {
            target.image4 = extra.image;
            target.view4 = extra.view;
        }
    }

    private GpuMesh uploadSpeedTree(SptRuntimeTree.Built tree) throws IOException {
        SptRuntimeTree.Part[] parts = new SptRuntimeTree.Part[] {tree.bark, tree.leaves, tree.fronds};
        String[] materials = new String[] {tree.barkMaterial, tree.leafMaterial, tree.frondMaterial};
        int vertexCount = 0, indexCount = 0, rangeCount = 0;
        for (SptRuntimeTree.Part part : parts) {
            if (part.positions.length == 0 || part.indices.length == 0) continue;
            vertexCount += part.positions.length / 3;
            indexCount += part.indices.length;
            rangeCount++;
        }
        if (vertexCount == 0 || indexCount == 0) return null;
        float[] vertices = new float[vertexCount * 12];
        int[] indices = new int[indexCount];
        int[] rangeFirst = new int[rangeCount];
        int[] rangeIndexCount = new int[rangeCount];
        String[] rangeMaterialName = new String[rangeCount];
        int vertexBase = 0, indexCursor = 0, range = 0;
        for (int p = 0; p < parts.length; p++) {
            SptRuntimeTree.Part part = parts[p];
            if (part.positions.length == 0 || part.indices.length == 0) continue;
            int count = part.positions.length / 3;
            for (int v = 0; v < count; v++) {
                int src = v * 3;
                int dst = (vertexBase + v) * 12;
                vertices[dst] = part.positions[src];
                vertices[dst + 1] = part.positions[src + 1];
                vertices[dst + 2] = part.positions[src + 2];
                vertices[dst + 3] = part.normals[src];
                vertices[dst + 4] = part.normals[src + 1];
                vertices[dst + 5] = part.normals[src + 2];
                vertices[dst + 6] = part.uvs[v * 2];
                vertices[dst + 7] = part.uvs[v * 2 + 1];
                vertices[dst + 8] = part.shades[v];
                if (p == 1) { // SpeedTree leaf cards: original center used by the camera-facing vertex shader
                    vertices[dst + 9] = part.centers[src];
                    vertices[dst + 10] = part.centers[src + 1];
                    vertices[dst + 11] = part.centers[src + 2];
                } else {
                    vertices[dst + 9] = 0f;
                    vertices[dst + 10] = 0f;
                    vertices[dst + 11] = 1f;
                }
            }
            rangeFirst[range] = indexCursor;
            rangeIndexCount[range] = part.indices.length;
            rangeMaterialName[range] = materials[p] == null || materials[p].isEmpty() ? "__fallback__" : materials[p];
            for (int i = 0; i < part.indices.length; i++) indices[indexCursor + i] = vertexBase + part.indices[i];
            indexCursor += part.indices.length;
            vertexBase += count;
            range++;
        }
        GpuMesh gpuMesh = new GpuMesh();
        gpuMesh.vertexBuffer = new VulkanBuffer.Builder()
            .setLength(vertexCount).setSize(48)
            .setBufferUsage(VK11.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
            .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
            .build(allocator);
        uploader.queueUpload(gpuMesh.vertexBuffer, toByteBuffer(vertices));
        gpuMesh.indexBuffer = new VulkanBuffer.Builder()
            .setLength(indexCount).setSize(4)
            .setBufferUsage(VK11.VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
            .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
            .build(allocator);
        uploader.queueUpload(gpuMesh.indexBuffer, toByteBuffer(indices));
        gpuMesh.rangeFirst = rangeFirst;
        gpuMesh.rangeCount = rangeIndexCount;
        gpuMesh.rangeMaterialName = rangeMaterialName;
        gpuMesh.rangeMaterial = new int[rangeCount];
        computeBounds(vertices, gpuMesh);
        return gpuMesh;
    }

    private GpuMesh uploadVegetationMesh(VegMeshData mesh) throws IOException {
        int vertexCount = mesh.positions.length / 3;
        int indexCount = mesh.indices.length;
        if (vertexCount == 0 || indexCount == 0) return null;
        float[] vertices = new float[vertexCount * 12];
        for (int v = 0; v < vertexCount; v++) {
            int src = v * 3;
            int dst = v * 12;
            vertices[dst] = mesh.positions[src];
            vertices[dst + 1] = mesh.positions[src + 1];
            vertices[dst + 2] = mesh.positions[src + 2];
            if (mesh.normals.length >= src + 3) {
                vertices[dst + 3] = mesh.normals[src];
                vertices[dst + 4] = mesh.normals[src + 1];
                vertices[dst + 5] = mesh.normals[src + 2];
            } else {
                vertices[dst + 3] = 0f; vertices[dst + 4] = 1f; vertices[dst + 5] = 0f;
            }
            if (mesh.uvs.length >= v * 2 + 2) {
                vertices[dst + 6] = mesh.uvs[v * 2];
                vertices[dst + 7] = mesh.uvs[v * 2 + 1];
            }
            // Painted-vegetation tint is stored per placement in the instance matrix,
            // so the vertex color channels remain neutral.
            vertices[dst + 8] = 1f;
            vertices[dst + 9] = 0f;
            vertices[dst + 10] = 0f;
            vertices[dst + 11] = 1f;
        }

        GpuMesh gpuMesh = new GpuMesh();
        gpuMesh.vertexBuffer = new VulkanBuffer.Builder()
            .setLength(vertexCount).setSize(48)
            .setBufferUsage(VK11.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
            .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
            .build(allocator);
        uploader.queueUpload(gpuMesh.vertexBuffer, toByteBuffer(vertices));
        gpuMesh.indexBuffer = new VulkanBuffer.Builder()
            .setLength(indexCount).setSize(4)
            .setBufferUsage(VK11.VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
            .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
            .build(allocator);
        uploader.queueUpload(gpuMesh.indexBuffer, toByteBuffer(mesh.indices));
        gpuMesh.rangeFirst = new int[] {0};
        gpuMesh.rangeCount = new int[] {indexCount};
        gpuMesh.rangeMaterialName = new String[] {"vegtexture:" + mesh.diffuseTexture};
        gpuMesh.rangeMaterial = new int[1];
        computeBounds(vertices, gpuMesh);
        return gpuMesh;
    }

    private GpuMesh uploadXcmsh(Xcmsh mesh) throws IOException {
        int vertexCount = 0, indexCount = 0, rangeCount = 0;
        for (Xcmsh.MeshElement element : mesh.elements()) {
            float[] positions = element.positions();
            int[] faces = element.indices();
            if (positions == null || faces == null || faces.length == 0) continue;
            vertexCount += element.vertexCount();
            indexCount += faces.length;
            rangeCount++;
        }
        if (vertexCount == 0 || indexCount == 0) return null;

        float[] vertices = new float[vertexCount * 12];
        int[] indices = new int[indexCount];
        int[] rangeFirst = new int[rangeCount];
        int[] rangeIndexCount = new int[rangeCount];
        String[] rangeMaterialName = new String[rangeCount];
        int vertexBase = 0, indexCursor = 0, range = 0;
        for (Xcmsh.MeshElement element : mesh.elements()) {
            float[] positions = element.positions();
            int[] faces = element.indices();
            if (positions == null || faces == null || faces.length == 0) continue;
            float[] normals = element.normals();
            int[] diffuse = element.diffuseColors();
            Xcmsh.StreamArray bakedStream = element.stream(5);
            int[] baked = bakedStream == null ? null : bakedStream.ints();
            boolean bakedValid = false;
            if (baked != null) {
                for (int color : baked) if (color != 0) { bakedValid = true; break; }
            }
            float[] texcoords = element.texCoords();
            int count = element.vertexCount();
            for (int v = 0; v < count; v++) {
                int src = v * 3;
                int dst = (vertexBase + v) * 12;
                vertices[dst] = positions[src];
                vertices[dst + 1] = positions[src + 1];
                vertices[dst + 2] = positions[src + 2];
                if (normals != null && normals.length >= src + 3) {
                    vertices[dst + 3] = normals[src];
                    vertices[dst + 4] = normals[src + 1];
                    vertices[dst + 5] = normals[src + 2];
                } else {
                    vertices[dst + 3] = 0f; vertices[dst + 4] = 1f; vertices[dst + 5] = 0f;
                }
                if (texcoords != null && texcoords.length >= v * 2 + 2) {
                    vertices[dst + 6] = texcoords[v * 2];
                    vertices[dst + 7] = 1f - texcoords[v * 2 + 1];
                }
                // Adanos derives vertex shade from stream-4 (COLOR0) alpha. The
                // same value is also the terrain diffuse-graph branch weight.
                // Stream 5 remains parsed for analysis, but Adanos's standard
                // world lighting path does not use it as baked RGB/AO.
                vertices[dst + 8] = diffuse != null && v < diffuse.length ? (diffuse[v] >>> 24) / 255f : 1f;
                vertices[dst + 9] = 0f;
                vertices[dst + 10] = 0f;
                vertices[dst + 11] = bakedValid && v < baked.length ? (baked[v] >>> 24) / 255f : 1f;
            }
            rangeFirst[range] = indexCursor;
            rangeIndexCount[range] = faces.length;
            rangeMaterialName[range] = element.materialName() == null || element.materialName().isEmpty()
                ? "__fallback__" : element.materialName();
            for (int i = 0; i < faces.length; i++) indices[indexCursor + i] = vertexBase + faces[i];
            indexCursor += faces.length;
            vertexBase += count;
            range++;
        }

        GpuMesh gpuMesh = new GpuMesh();
        gpuMesh.vertexBuffer = new VulkanBuffer.Builder()
            .setLength(vertexCount).setSize(48)
            .setBufferUsage(VK11.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
            .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
            .build(allocator);
        uploader.queueUpload(gpuMesh.vertexBuffer, toByteBuffer(vertices));
        gpuMesh.indexBuffer = new VulkanBuffer.Builder()
            .setLength(indexCount).setSize(4)
            .setBufferUsage(VK11.VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
            .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
            .build(allocator);
        uploader.queueUpload(gpuMesh.indexBuffer, toByteBuffer(indices));
        gpuMesh.rangeFirst = rangeFirst;
        gpuMesh.rangeCount = rangeIndexCount;
        gpuMesh.rangeMaterialName = rangeMaterialName;
        gpuMesh.rangeMaterial = new int[rangeCount];
        computeBounds(vertices, gpuMesh);
        return gpuMesh;
    }

    private static void computeBounds(float[] vertices, GpuMesh mesh) {
        float minX=Float.MAX_VALUE, minY=Float.MAX_VALUE, minZ=Float.MAX_VALUE;
        float maxX=-Float.MAX_VALUE, maxY=-Float.MAX_VALUE, maxZ=-Float.MAX_VALUE;
        for (int i = 0; i < vertices.length; i += 12) {
            minX=Math.min(minX,vertices[i]); maxX=Math.max(maxX,vertices[i]);
            minY=Math.min(minY,vertices[i+1]); maxY=Math.max(maxY,vertices[i+1]);
            minZ=Math.min(minZ,vertices[i+2]); maxZ=Math.max(maxZ,vertices[i+2]);
        }
        mesh.boundsCenter = new float[]{(minX+maxX)/2, (minY+maxY)/2, (minZ+maxZ)/2};
        float dx=maxX-minX, dy=maxY-minY, dz=maxZ-minZ;
        mesh.boundsRadius = (float) Math.sqrt(dx*dx+dy*dy+dz*dz) / 2;
    }

    private static float[] selectionBounds(GpuMesh lod0, MeshLodInfo lodInfo) {
        float[] box = lodInfo == null ? null : lodInfo.boundingBox;
        if (box == null || box.length < 6) {
            return new float[] {lod0.boundsCenter[0], lod0.boundsCenter[1], lod0.boundsCenter[2], lod0.boundsRadius};
        }
        float dx = box[3] - box[0], dy = box[4] - box[1], dz = box[5] - box[2];
        return new float[] {
            (box[0] + box[3]) * 0.5f,
            (box[1] + box[4]) * 0.5f,
            (box[2] + box[5]) * 0.5f,
            (float) Math.sqrt(dx * dx + dy * dy + dz * dz) * 0.5f
        };
    }

    private static void initialiseLodState(MeshSet meshSet) {
        meshSet.lodState = new byte[meshSet.instanceCount];
        java.util.Arrays.fill(meshSet.lodState, (byte) -1);
        meshSet.lodFadeFrom = new byte[meshSet.instanceCount];
        java.util.Arrays.fill(meshSet.lodFadeFrom, (byte) -1);
        meshSet.lodFadeStart = new float[meshSet.instanceCount];
        meshSet.lodSeen = new float[meshSet.instanceCount];
        java.util.Arrays.fill(meshSet.lodSeen, -1f);
    }

    private static final class InstanceBuild {
        final float[] data;
        final int[] cellFirst;
        final int[] cellCount;
        final float[] cellSphere;

        InstanceBuild(float[] data, int[] cellFirst, int[] cellCount, float[] cellSphere) {
            this.data = data;
            this.cellFirst = cellFirst;
            this.cellCount = cellCount;
            this.cellSphere = cellSphere;
        }
    }

    private static float[] buildInstanceData(List<float[]> matrices, GpuMesh lod0) {
        return buildInstanceData(matrices, null, lod0).data;
    }

    private static InstanceBuild buildInstanceData(List<float[]> matrices, List<Long> cellKeys, GpuMesh lod0) {
        return buildInstanceData(matrices, cellKeys,
            lod0.boundsCenter[0], lod0.boundsCenter[1], lod0.boundsCenter[2], lod0.boundsRadius);
    }

    /**
     * Packs matrices into MeshSet instance data and reorders them into contiguous 100 m
     * sector-cell runs. The MeshSet remains the global geometry/material archetype; each
     * cell run is the sector-local batch metadata used for coarse culling and, later,
     * streaming residency decisions.
     */
    private static InstanceBuild buildInstanceData(List<float[]> matrices, List<Long> cellKeys, float cx, float cy, float cz, float r) {
        int count = matrices.size();
        float[] unordered = new float[count * InstanceLayout.CPU_INSTANCE_FLOATS];
        for (int i = 0; i < count; i++) {
            float[] m = matrices.get(i);
            int d = i * InstanceLayout.CPU_INSTANCE_FLOATS;
            System.arraycopy(m, 0, unordered, d, InstanceLayout.MATRIX_FLOATS);
            if (m.length >= InstanceLayout.GPU_INSTANCE_FLOATS) {
                System.arraycopy(m, InstanceLayout.META_FADE, unordered, d + InstanceLayout.META_FADE, InstanceLayout.METADATA_FLOATS);
            } else {
                unordered[d + InstanceLayout.META_DATA0] = 1f;
                unordered[d + InstanceLayout.META_DATA1] = 1f;
                unordered[d + InstanceLayout.META_DATA2] = 1f;
            }
            unordered[d + InstanceLayout.BOUNDS_CENTER] = m[0]*cx + m[4]*cy + m[8]*cz + m[12];
            unordered[d + InstanceLayout.BOUNDS_CENTER + 1] = m[1]*cx + m[5]*cy + m[9]*cz + m[13];
            unordered[d + InstanceLayout.BOUNDS_CENTER + 2] = m[2]*cx + m[6]*cy + m[10]*cz + m[14];
            float sx = m[0]*m[0] + m[1]*m[1] + m[2]*m[2];
            float sy = m[4]*m[4] + m[5]*m[5] + m[6]*m[6];
            float sz = m[8]*m[8] + m[9]*m[9] + m[10]*m[10];
            unordered[d + InstanceLayout.BOUNDS_RADIUS] = r * (float) Math.sqrt(Math.max(sx, Math.max(sy, sz)));
        }

        java.util.TreeMap<Long, List<Integer>> groups = new java.util.TreeMap<>();
        boolean keyed = cellKeys != null && cellKeys.size() == count;
        for (int i = 0; i < count; i++) {
            groups.computeIfAbsent(keyed ? cellKeys.get(i) : 0L, k -> new ArrayList<>()).add(i);
        }
        int cells = groups.size();
        int[] cellFirst = new int[cells];
        int[] cellCount = new int[cells];
        float[] cellSphere = new float[cells * 4];
        float[] data = new float[unordered.length];
        int cell = 0;
        int out = 0;
        for (List<Integer> indices : groups.values()) {
            int first = out;
            float minX=Float.MAX_VALUE, minY=Float.MAX_VALUE, minZ=Float.MAX_VALUE;
            float maxX=-Float.MAX_VALUE, maxY=-Float.MAX_VALUE, maxZ=-Float.MAX_VALUE;
            for (int index : indices) {
                int src = index * InstanceLayout.CPU_INSTANCE_FLOATS;
                float x = unordered[src + InstanceLayout.BOUNDS_CENTER];
                float y = unordered[src + InstanceLayout.BOUNDS_CENTER + 1];
                float z = unordered[src + InstanceLayout.BOUNDS_CENTER + 2];
                float radius = unordered[src + InstanceLayout.BOUNDS_RADIUS];
                minX = Math.min(minX, x - radius); maxX = Math.max(maxX, x + radius);
                minY = Math.min(minY, y - radius); maxY = Math.max(maxY, y + radius);
                minZ = Math.min(minZ, z - radius); maxZ = Math.max(maxZ, z + radius);
                System.arraycopy(unordered, src, data, out * InstanceLayout.CPU_INSTANCE_FLOATS, InstanceLayout.CPU_INSTANCE_FLOATS);
                out++;
            }
            float centerX = (minX + maxX) * 0.5f;
            float centerY = (minY + maxY) * 0.5f;
            float centerZ = (minZ + maxZ) * 0.5f;
            float sphereRadius = 0f;
            for (int index : indices) {
                int src = index * InstanceLayout.CPU_INSTANCE_FLOATS;
                float dx = unordered[src + InstanceLayout.BOUNDS_CENTER] - centerX;
                float dy = unordered[src + InstanceLayout.BOUNDS_CENTER + 1] - centerY;
                float dz = unordered[src + InstanceLayout.BOUNDS_CENTER + 2] - centerZ;
                sphereRadius = Math.max(sphereRadius, (float) Math.sqrt(dx*dx + dy*dy + dz*dz) + unordered[src + InstanceLayout.BOUNDS_RADIUS]);
            }
            cellFirst[cell] = first;
            cellCount[cell] = out - first;
            cellSphere[cell*4] = centerX;
            cellSphere[cell*4+1] = centerY;
            cellSphere[cell*4+2] = centerZ;
            cellSphere[cell*4+3] = sphereRadius;
            cell++;
        }
        return new InstanceBuild(data, cellFirst, cellCount, cellSphere);
    }

    private static void addInstanceCell(Map<String, List<Long>> cellsByKey, String key, long cellKey) {
        cellsByKey.computeIfAbsent(key, k -> new ArrayList<>()).add(cellKey);
    }

    private static long instanceCellKey(boolean useSourceSector, int sourceX, int sourceZ, float worldX, float worldZ) {
        return useSourceSector ? sourceCellKey(sourceX, sourceZ)
            : packCell(Math.floorDiv((int) Math.floor(worldX), 10_000), Math.floorDiv((int) Math.floor(worldZ), 10_000));
    }

    private static long sourceCellKey(int sourceX, int sourceZ) {
        if (sourceX == Integer.MIN_VALUE || sourceZ == Integer.MIN_VALUE) return 0L;
        return packCell(Math.floorDiv(sourceX, 10_000), Math.floorDiv(sourceZ, 10_000));
    }

    private static long packCell(int x, int z) {
        return ((long) x << 32) | (z & 0xffffffffL);
    }

    private void resolveMaterials(GpuMesh mesh) {
        for (int i = 0; i < mesh.rangeMaterialName.length; i++) {
            Integer index = mats.materialIndex.get(mesh.rangeMaterialName[i].toLowerCase(Locale.ROOT));
            mesh.rangeMaterial[i] = index != null ? index : 0;
        }
    }

    private static float[] matrix12(float[] matrix) {
        float[] m12 = new float[12];
        if (matrix != null && matrix.length >= 16) {
            m12[0]=matrix[0]; m12[1]=matrix[1]; m12[2]=matrix[2];
            m12[3]=matrix[4]; m12[4]=matrix[5]; m12[5]=matrix[6];
            m12[6]=matrix[8]; m12[7]=matrix[9]; m12[8]=matrix[10];
            m12[9]=matrix[12]; m12[10]=matrix[13]; m12[11]=matrix[14];
        }
        return m12;
    }

    private static String meshKey(String resource) {
        String base = basename(resource.replace('\\', '/').toLowerCase(Locale.ROOT));
        int dot = base.lastIndexOf('.');
        return dot > 0 ? base.substring(0, dot) : base;
    }

    private static String basename(String path) {
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    private static int sectorCenter(float v) {
        return Math.floorDiv((int) Math.floor(v), 10_000) * 10_000 + 5_000;
    }

    private static int sectorCoordinate(String filename, boolean x) {
        try {
            int xi = filename.indexOf("_x") + 2;
            int yi = filename.indexOf("y0z", xi);
            int zi = yi + 3;
            int end = filename.indexOf("_cstat", zi);
            if (end < 0) end = filename.indexOf("_shyb", zi);
            return Integer.parseInt(filename.substring(x ? xi : zi, x ? yi : end));
        } catch (Exception e) {
            return Integer.MIN_VALUE;
        }
    }

    private static boolean sectorInRange(String filename, int baseX, int baseZ, int span) {
        try {
            int xi = filename.indexOf("_x") + 2;
            int yi = filename.indexOf("y0z", xi);
            int zi = yi + 3;
            int end = filename.indexOf("_cstat", zi);
            int x = Integer.parseInt(filename.substring(xi, yi));
            int z = Integer.parseInt(filename.substring(zi, end));
            return Math.max(Math.abs(x - baseX), Math.abs(z - baseZ)) <= span;
        } catch (Exception e) {
            return false;
        }
    }

    private static final class AssetLocator {
        private final G3Vfs vfs;
        private final String extension;
        private final Map<String, List<String>> byBaseName = new HashMap<>();

        AssetLocator(G3Vfs vfs, String extension) {
            this.vfs = vfs;
            this.extension = extension;
            for (String key : vfs.assets().keySet()) {
                if (!key.endsWith(extension)) continue;
                byBaseName.computeIfAbsent(basename(key), k -> new ArrayList<>()).add(key);
            }
        }

        String find(String resource) {
            if (resource == null || resource.isEmpty()) return null;
            String normalized = resource.replace('\\', '/').toLowerCase(Locale.ROOT);
            if (vfs.contains(normalized)) return normalized;
            String base = basename(normalized);
            if (!base.endsWith(extension)) {
                int dot = base.lastIndexOf('.');
                base = (dot > 0 ? base.substring(0, dot) : base) + extension;
            }
            List<String> candidates = byBaseName.get(base);
            if (candidates == null || candidates.isEmpty()) return null;
            String best = null;
            int bestScore = Integer.MAX_VALUE;
            for (String candidate : candidates) {
                int score = candidate.length() + (candidate.contains("/lod/") ? 1000 : 0);
                if (score < bestScore) {
                    bestScore = score;
                    best = candidate;
                }
            }
            return best;
        }

        String findImage(String materialImagePath) {
            String stem = Xshmat.compiledImageName(materialImagePath);
            return stem == null ? null : find(stem + extension);
        }
    }
}
