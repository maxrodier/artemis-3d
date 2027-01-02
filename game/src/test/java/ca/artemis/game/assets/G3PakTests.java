package ca.artemis.game.assets;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;

/** JUnit regression suite for the original Gothic asset readers. */
public class G3PakTests {

    private static int failed, passed;

    private static void check(String name, boolean ok, String detail) {
        if (ok) passed++; else failed++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + (ok ? "" : "  " + detail));
    }

    private static String sha256(byte[] bytes) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] hash = digest.digest(bytes);
        StringBuilder out = new StringBuilder(hash.length * 2);
        for (byte b : hash) out.append(String.format("%02x", b & 0xff));
        return out.toString();
    }

    private static int archiveLayerCount(Path data, String stem) {
        int count = Files.exists(data.resolve(stem + ".pak")) ? 1 : 0;
        for (int patch = 0; patch < 100; patch++) {
            if (Files.exists(data.resolve(stem + ".p" + String.format("%02d", patch)))) count++;
        }
        return count;
    }

    static int run(Path game) throws Exception {
        failed = 0;
        passed = 0;
        Path data = Files.isDirectory(game.resolve("Data")) ? game.resolve("Data") : game;
        Path speedtrees = data.resolve("Speedtrees.pak");
        if (!Files.exists(speedtrees)) {
            System.out.println("SKIP: original Gothic 3 Data/Speedtrees.pak not found");
            return 0;
        }

        try (G3Pak pak = G3Pak.open(speedtrees)) {
            check("Speedtrees entry count", pak.size() == 98, "count " + pak.size());
            G3Pak.Entry entry = pak.entry("Myrtana/G3_Speedtree_Broadleaf_05_Var_01.spt");
            check("known tree entry exists", entry != null, "missing");
            if (entry != null) {
                check("entry reports zlib", entry.compressed() && entry.compression() == 2, "compression " + entry.compression());
                check("entry uncompressed size", entry.size() == 5473, "size " + entry.size());
                byte[] bytes = pak.read(entry);
                check("payload size", bytes.length == 5473, "bytes " + bytes.length);
                check("payload sha256",
                    "7235e3a64b839ac13024c716c5b72a7badff0ef3d94cec3fe5155a8b3664d4ef".equals(sha256(bytes)),
                    sha256(bytes));
            }
        }

        Path projects = data.resolve("Projects_compiled.pak");
        try (G3Pak pak = G3Pak.open(projects)) {
            check("Projects entry count", pak.size() == 8066 || pak.size() == 8100, "count " + pak.size());
            G3Pak.Entry world = pak.entry("G3_World_01/G3_World_01.wrl");
            check("world file exists", world != null, "missing");
            if (world != null) {
                byte[] bytes = pak.read(world);
                check("world payload exact size", bytes.length == world.size(),
                    "bytes " + bytes.length + " size " + world.size());
                check("world payload sha256",
                    "da352d050ce5c1b67954010d743ba4f8f6a2b4f4043f08c81c8d9480511892c2".equals(sha256(bytes)),
                    sha256(bytes));
            }
        }

        try (G3Vfs vfs = G3Vfs.open(data, java.util.List.of("Speedtrees", "_compiledImage"))) {
            int expectedArchives = archiveLayerCount(data, "Speedtrees") + archiveLayerCount(data, "_compiledImage");
            check("selected VFS archives mounted", vfs.archives().size() == expectedArchives,
                "archives " + vfs.archives().size() + " expected " + expectedArchives);
            check("VFS sees speedtree asset", vfs.contains("Myrtana/G3_Speedtree_Broadleaf_05_Var_01.spt"), "missing");
            byte[] bytes = vfs.read("Myrtana/G3_Speedtree_Broadleaf_05_Var_01.spt");
            check("VFS payload sha256",
                "7235e3a64b839ac13024c716c5b72a7badff0ef3d94cec3fe5155a8b3664d4ef".equals(sha256(bytes)),
                sha256(bytes));
            byte[] firBytes = vfs.read("Myrtana/G3_Tree_M_DouglasFir_01.spt");
            ca.artemis.game.world.speedtree.SptRuntimeTree.Built fir =
                ca.artemis.game.world.speedtree.SptRuntimeTree.build(firBytes, 1);
            check("runtime speedtree generates geometry", fir.bark.indices.length > 0 && fir.leaves.indices.length > 0,
                "bark " + fir.bark.indices.length + " leaves " + fir.leaves.indices.length);
            check("runtime speedtree material names",
                "G3_SpT_Bark_DouglasFirBark_01_Diffuse_01".equals(fir.barkMaterial)
                    && "G3_Speedtree_Misc_Composite_02_Diffuse_01_Leafs".equals(fir.leafMaterial),
                fir.barkMaterial + " / " + fir.leafMaterial);
            boolean hasImagePatches = archiveLayerCount(data, "_compiledImage") > 1;
            if (hasImagePatches) {
                check("image patches override base entries", vfs.overriddenEntries() >= 20, "overrides " + vfs.overriddenEntries());
            }
            G3Vfs.Asset patchedSky = vfs.asset("animation/g3_human_babe_nakedbody_diffuse_s2.ximg");
            check("patched sky asset exists", patchedSky != null, "missing");
            if (patchedSky != null && hasImagePatches) {
                String archiveName = patchedSky.archive().path().getFileName().toString().toLowerCase(java.util.Locale.ROOT);
                check("patched sky comes from newest patch archive", archiveName.equals("_compiledimage.p01"), archiveName);
            }
        }

        try (G3Vfs images = G3Vfs.open(data, java.util.List.of("_compiledImage"))) {
            Ximg compressed = Ximg.parse(images.read("sky/sun_01.ximg"));
            check("ximg compressed dimensions", compressed.width() == 128 && compressed.height() == 128,
                compressed.width() + "x" + compressed.height());
            check("ximg compressed format", compressed.format() == Ximg.Format.DXT1, String.valueOf(compressed.format()));
            check("ximg compressed mip count", compressed.mipCount() == 8, "mips " + compressed.mipCount());
            check("ximg compressed data start", compressed.dataStart() == 87, "start " + compressed.dataStart());
            check("ximg compressed payload size", compressed.mipPayloadSize() == 10936, "size " + compressed.mipPayloadSize());
            check("ximg compressed mip0 size", compressed.levels().get(0).length() == 8192,
                "size " + compressed.levels().get(0).length());
            byte[] payload = new byte[compressed.mipPayloadSize()];
            compressed.copyMipPayload(payload, 0);
            String compressedHash = sha256(payload);
            check("ximg compressed payload sha256",
                "cb2dcdac23bd8d0bafd4d02562960794b885a14b20683bb324aa759d35c1e842".equals(compressedHash)
                    || "f18059f284def3e3aa3dd1be78f684568a60557b85e65ece2261566f032af80e".equals(compressedHash),
                compressedHash);

            Ximg raw = Ximg.parse(images.read("_Intern/Vegetaion_AlphaDisolve.ximg"));
            check("ximg raw format", raw.format() == Ximg.Format.A8R8G8B8, String.valueOf(raw.format()));
            check("ximg raw mip0 exact payload", raw.mipCount() == 1 && raw.mipBytes(0).length == 256 * 256 * 4,
                "mips " + raw.mipCount() + " len " + raw.mipBytes(0).length);
            check("ximg raw payload sha256",
                "5b7a43d51e22ce5543f40fd0f05904956c2cde9e2876527954d791057142d992".equals(sha256(raw.mipBytes(0))),
                sha256(raw.mipBytes(0)));
        }

        try (G3Vfs meshes = G3Vfs.open(data, java.util.List.of("_compiledMesh"))) {
            Xcmsh crystal = Xcmsh.parse(meshes.read("G3_Objects_Myrtana_Misc_01/G3_Object_Crystal_02.xcmsh"));
            check("xcmsh parses to end", crystal.endOffset() == meshes.read("G3_Objects_Myrtana_Misc_01/G3_Object_Crystal_02.xcmsh").length,
                "end " + crystal.endOffset());
            check("xcmsh triangle count matches Adanos", crystal.triangleCount() == 553,
                "triangles " + crystal.triangleCount());
            check("xcmsh has vertices and material", crystal.vertexCount() > 0 &&
                crystal.elements().get(0).materialName().toLowerCase(java.util.Locale.ROOT).endsWith(".xshmat"),
                "vertices " + crystal.vertexCount() + " material " + crystal.elements().get(0).materialName());
            int indexed = 0;
            for (Xcmsh.MeshElement element : crystal.elements()) {
                int[] indices = element.indices();
                float[] positions = element.positions();
                if (indices != null && positions != null) {
                    int max = 0;
                    for (int index : indices) max = Math.max(max, index);
                    if (max < element.vertexCount()) indexed++;
                }
            }
            check("xcmsh indices reference local vertices", indexed == crystal.elements().size(),
                indexed + "/" + crystal.elements().size());

            int type72Meshes = 0;
            for (int variant = 1; variant <= 4; variant++) {
                for (String kind : new String[] {"spiderwebs", "roots"}) {
                    String name = "g3_myrtana_city_geldern_01/g3_myrtana_geldern_dungeon_" + kind + "_0" + variant + ".xcmsh";
                    byte[] bytes = meshes.read(name);
                    Xcmsh mesh = Xcmsh.parse(bytes);
                    if (mesh.endOffset() == bytes.length) type72Meshes++;
                    for (Xcmsh.MeshElement element : mesh.elements()) {
                        Xcmsh.StreamArray type72 = element.stream(72);
                        if (type72 == null || type72.count() != element.vertexCount() || type72.components() != 3) {
                            type72Meshes = -1000;
                        }
                    }
                }
            }
            check("type72 xcmsh vertex streams parse to end", type72Meshes == 8, "valid meshes " + type72Meshes);

            Xcmsh landscape = Xcmsh.parse(meshes.read("G3_Myrtana_Landscape_01/LOD/G3_Myrtana_Landscape_Cell_142.xcmsh"));
            check("genome xcmsh landscape element count", landscape.elements().size() == 4,
                "elements " + landscape.elements().size());
            check("genome xcmsh landscape grass material",
                "G3_Nature_Ground_Grass_01_A.xshmat".equals(landscape.elements().get(0).materialName()),
                landscape.elements().get(0).materialName());
            float[] landscapeBounds = landscape.elements().get(0).boundingBox();
            check("genome xcmsh landscape bounds", Math.abs(landscapeBounds[0] + 115827.2f) < 0.1f
                && Math.abs(landscapeBounds[3] + 98968.35f) < 0.1f,
                landscapeBounds[0] + ".." + landscapeBounds[3]);

            byte[] lodBytes = meshes.read("G3_Myrtana_City_Ardea_01/G3_Myrtana_Ardea_House_2_Story_01.xlmsh");
            Xlmsh lod = Xlmsh.parse(lodBytes);
            check("xlmsh parses exact descriptor", lod.endOffset() == lodBytes.length,
                "end " + lod.endOffset() + " length " + lodBytes.length);
            check("xlmsh lod count", lod.lodResources().size() == 2, "lods " + lod.lodResources().size());
            check("xlmsh lod0 resource", "G3_Myrtana_Ardea_House_2_Story_01.xcmsh".equals(lod.lod0Resource()),
                lod.lod0Resource());
            check("xlmsh lod1 resource", "G3_Myrtana_Ardea_House_2_Story_01_LOD1.xcmsh".equals(lod.lodResources().get(1)),
                lod.lodResources().get(1));
            check("xlmsh lod scale", Math.abs(lod.lodScale() - 1f) < 0.0001f, "scale " + lod.lodScale());
            float[] lodBox = lod.boundingBox();
            check("xlmsh bounding box", lodBox != null && Math.abs(lodBox[0] + 718.7734f) < 0.01f
                && Math.abs(lodBox[3] - 839.9609f) < 0.01f && Math.abs(lodBox[5] - 1207.4033f) < 0.01f,
                lodBox == null ? "missing" : lodBox[0] + " " + lodBox[3] + " " + lodBox[5]);

            Xcmsh smallHouse = Xcmsh.parse(meshes.read(
                "G3_Objects_Myrtana_Buildings_01/G3_Myrtana_House_Small_01.xcmsh"));
            Xcmsh.MeshElement roof = smallHouse.elements().get(1);
            check("small house roof material", "G3_Architecture_Roofshingle_01_A.xshmat".equals(roof.materialName()),
                roof.materialName());
            float[] roofNormals = roof.normals();
            int roofUp = 0, roofDown = 0;
            for (int i = 0; i < roof.vertexCount(); i++) {
                float ny = roofNormals[i * 3 + 1];
                if (ny > 0.5f) roofUp++;
                else if (ny < -0.5f) roofDown++;
            }
            check("thatch roof contains opposing underside sheets",
                roofUp > roof.vertexCount() / 8 && roofDown > roof.vertexCount() / 4,
                "up " + roofUp + " down " + roofDown + " vertices " + roof.vertexCount());
        }

        try (G3Vfs meshPatches = G3Vfs.open(data, java.util.List.of("_compiledMesh"))) {
            if (archiveLayerCount(data, "_compiledMesh") > 1) {
                check("mesh patches override base entries", meshPatches.overriddenEntries() > 0,
                    "overrides " + meshPatches.overriddenEntries());
                G3Vfs.Asset shield = meshPatches.asset("G3_Items_Armor_01/G3_Armor_Shield_Knight_01.xcmsh");
                check("known patched mesh asset exists", shield != null, "missing");
                if (shield != null) {
                    String archiveName = shield.archive().path().getFileName().toString().toLowerCase(java.util.Locale.ROOT);
                    check("patched mesh comes from patch archive", archiveName.equals("_compiledmesh.p00"), archiveName);
                }
            }
        }

        try (G3Vfs projectNodes = G3Vfs.open(data, java.util.List.of("Projects_compiled"))) {
            String nodeName = "G3_World_01/Myrtana/Ardea_City/G3_Myrtana_01_Ardea_Dynamic_Objects_01/G3_Myrtana_01_Ardea_Dynamic_Objects_01_SHyb.node";
            byte[] nodeBytes = projectNodes.read(nodeName);
            G3Node node = G3Node.parse(nodeBytes);
            check("node entity count", node.entities().size() == 185 || node.entities().size() == 188, "entities " + node.entities().size());
            // Adanos reports exactly 106 rendered object rows for this exact source path.
            check("node mesh entity count matches Adanos", node.meshEntityCount() == 106,
                "mesh entities " + node.meshEntityCount());
            G3Node.Entity bench = null;
            for (G3Node.Entity entity : node.entities()) {
                if ("G3_Object_Interact_Bench_01".equals(entity.name()) && entity.meshResource() != null) {
                    bench = entity;
                    break;
                }
            }
            check("bench visual entity found", bench != null, "missing");
            if (bench != null) {
                check("bench mesh resource", bench.meshResource().toLowerCase(java.util.Locale.ROOT).endsWith("g3_object_interact_bench_01.xcmsh"),
                    bench.meshResource());
                check("bench world x matches Adanos", Math.abs(bench.worldX() - 90547.8f) < 0.05f, "x " + bench.worldX());
                check("bench world y matches Adanos", Math.abs(bench.worldY() - 5080.17f) < 0.05f, "y " + bench.worldY());
                check("bench world z matches Adanos", Math.abs(bench.worldZ() + 11881.9f) < 0.05f, "z " + bench.worldZ());
            }
            check("node parse reaches child-table end", node.endOffset() <= nodeBytes.length && node.endOffset() > 191000,
                "end " + node.endOffset() + " length " + nodeBytes.length);

            byte[] sectorBytes = projectNodes.read("G3_World_01/SysDyn_{9A103CC2-4190-4DB3-9618-0419E5445AAD}/G3_World_01_x-105000y0z-15000_CStat.node");
            G3Node sector = G3Node.parse(sectorBytes);
            check("sector entity count", sector.entities().size() == 64, "entities " + sector.entities().size());
            check("sector mesh entity count", sector.meshEntityCount() == 4, "meshes " + sector.meshEntityCount());
            check("sector speedtree count matches Adanos", sector.speedTreeEntityCount() == 57, "speedtrees " + sector.speedTreeEntityCount());
            check("sector render resource count matches Adanos", sector.renderResourceEntityCount() == 61,
                "render resources " + sector.renderResourceEntityCount());
            G3Node.Entity firstTree = null;
            for (G3Node.Entity entity : sector.entities()) {
                if (entity.speedTreeResource() != null) { firstTree = entity; break; }
            }
            check("sector first speedtree found", firstTree != null, "missing");
            if (firstTree != null) {
                check("first speedtree resource", "G3_Tree_M_DouglasFir_01.spt".equals(firstTree.speedTreeResource()), firstTree.speedTreeResource());
                check("first speedtree x matches Adanos", Math.abs(firstTree.worldX() + 109974.21f) < 0.05f, "x " + firstTree.worldX());
                check("first speedtree y matches Adanos", Math.abs(firstTree.worldY() - 17506.28f) < 0.05f, "y " + firstTree.worldY());
                check("first speedtree z matches Adanos", Math.abs(firstTree.worldZ() + 11219.254f) < 0.05f, "z " + firstTree.worldZ());
            }

            byte[] vegNodeBytes = projectNodes.read("G3_World_01/SysDyn_{9A103CC2-4190-4DB3-9618-0419E5445AAD}/G3_World_01_x95000y0z-15000_CStat.node");
            G3Node vegNode = G3Node.parse(vegNodeBytes);
            G3Vegetation vegetation = null;
            for (G3Node.Entity entity : vegNode.entities()) {
                for (G3Node.PropertySet set : entity.propertySets()) {
                    if ("eCVegetation_PS".equals(set.className()) && set.classPayload() != null) {
                        vegetation = G3Vegetation.parse(set.classPayload(), vegNode.stringtable());
                        break;
                    }
                }
                if (vegetation != null) break;
            }
            check("vegetation property payload found", vegetation != null, "missing");
            if (vegetation != null) {
                check("vegetation archetype count", vegetation.meshes().size() == 28, "meshes " + vegetation.meshes().size());
                check("vegetation placement count", vegetation.placements().size() == 2302 || vegetation.placements().size() == 2277, "placements " + vegetation.placements().size());
                check("vegetation first texture", "G3_Nature_Plant_Herbs_Composit_01_Diffuse_S1.dds".equals(vegetation.meshes().get(0).diffuseTexture()),
                    vegetation.meshes().get(0).diffuseTexture());
                check("vegetation crop source mesh path", vegetation.meshes().get(5).meshFilePath() != null
                    && vegetation.meshes().get(5).meshFilePath().endsWith("G3_Brush_Plant_Crops_01.xcmsh"),
                    String.valueOf(vegetation.meshes().get(5).meshFilePath()));
                G3Vegetation.Placement firstPlant = vegetation.placements().get(0);
                check("vegetation tint channel order", firstPlant.colorArgb() == 0xffe2decf
                    && Math.abs(firstPlant.colorRed() - 0xE2 / 255f) < 0.0001f
                    && Math.abs(firstPlant.colorGreen() - 0xDE / 255f) < 0.0001f
                    && Math.abs(firstPlant.colorBlue() - 0xCF / 255f) < 0.0001f,
                    Integer.toHexString(firstPlant.colorArgb()));
                check("vegetation first placement sector position", Math.abs(vegetation.placements().get(0).x() - 90426.91f) < 0.05f
                    && Math.abs(vegetation.placements().get(0).z() + 19599.846f) < 0.05f,
                    vegetation.placements().get(0).x() + "," + vegetation.placements().get(0).z());

                try (G3Vfs compiledMeshes = G3Vfs.open(data, java.util.List.of("_compiledMesh"))) {
                    Xcmsh cropSource = Xcmsh.parse(compiledMeshes.read("g3_objects_myrtana_brushes_01/g3_brush_plant_crops_01.xcmsh"));
                    G3Vegetation.Mesh cropEmbedded = vegetation.meshes().get(5);
                    check("vegetation crop source element count", cropSource.elements().size() == 1,
                        "elements " + cropSource.elements().size());
                    Xcmsh.MeshElement cropElement = cropSource.elements().get(0);
                    check("vegetation crop positions are raw xcmsh", java.util.Arrays.equals(cropElement.positions(), cropEmbedded.positions()), "positions differ");
                    check("vegetation crop UVs are raw xcmsh", java.util.Arrays.equals(cropElement.texCoords(), cropEmbedded.uvs()), "uvs differ");
                    check("vegetation crop indices are raw xcmsh", java.util.Arrays.equals(cropElement.indices(), cropEmbedded.indices()), "indices differ");
                }
            }

            byte[] compiledBytes = projectNodes.read("G3_World_01/Myrtana/_Level/G3_Myrtana_01_Levelmesh_01/G3_Myrtana_Landscape_02_SpG.node");
            G3Node compiled = G3Node.parse(compiledBytes);
            check("compiled node entity count", compiled.entities().size() == 286, "entities " + compiled.entities().size());
            check("compiled node mesh count", compiled.meshEntityCount() == 177, "meshes " + compiled.meshEntityCount());
            check("compiled node parses to end", compiled.endOffset() == compiledBytes.length,
                "end " + compiled.endOffset() + " length " + compiledBytes.length);

            G3Node lowpoly = G3Node.parse(projectNodes.read(
                "G3_World_01/World/_Level/G3_World_Lowpoly_01_Levelmesh_01/G3_World_Lowpoly_Landscape_01_SpG.node"));
            check("lowpoly world node entity count", lowpoly.entities().size() == 351,
                "entities " + lowpoly.entities().size());
            check("lowpoly world mesh count", lowpoly.meshEntityCount() == 349,
                "meshes " + lowpoly.meshEntityCount());

            G3Node lowpolyObjects = G3Node.parse(projectNodes.read(
                "G3_World_01/World/_Level/G3_World_Lowpoly_01_Levelmesh_01/G3_World_Lowpoly_01_Levelmesh_01_SPat.node"));
            check("lowpoly object node entity count", lowpolyObjects.entities().size() == 8386,
                "entities " + lowpolyObjects.entities().size());
            check("lowpoly object mesh count", lowpolyObjects.meshEntityCount() == 8386,
                "meshes " + lowpolyObjects.meshEntityCount());

            G3Node border = G3Node.parse(projectNodes.read(
                "G3_World_01/World/_Level/G3_World_Oceanmeshes_01/G3_World_Border_01_SpG.node"));
            check("world border node shape", border.entities().size() == 3 && border.meshEntityCount() == 1,
                "entities " + border.entities().size() + " meshes " + border.meshEntityCount());

            try (G3Vfs compiledMeshes = G3Vfs.open(data, java.util.List.of("_compiledMesh"))) {
                Xcmsh tile = Xcmsh.parse(compiledMeshes.read(
                    "g3_world_lowpoly_landscape_01/g3_world_landscape_lowpoly_089.xcmsh"));
                check("lowpoly terrain tile vertex count", tile.vertexCount() == 2660,
                    "vertices " + tile.vertexCount());
                check("lowpoly terrain tile triangle count", tile.triangleCount() == 2383,
                    "triangles " + tile.triangleCount());
                float[] tileBounds = tile.elements().get(0).boundingBox();
                check("lowpoly terrain tile world-baked bounds", Math.abs(tileBounds[0] - 90000f) < 0.1f
                    && Math.abs(tileBounds[2] + 30000f) < 0.1f && Math.abs(tileBounds[3] - 120000f) < 0.1f,
                    tileBounds[0] + "," + tileBounds[2] + ".." + tileBounds[3]);

                Xcmsh water = Xcmsh.parse(compiledMeshes.read(
                    "g3_world_lowpoly_landscape_01/g3_world_landscape_water_lowpoly_010.xcmsh"));
                float[] waterBounds = water.elements().get(0).boundingBox();
                check("lowpoly water tile is local geometry", water.vertexCount() == 4
                    && Math.abs(waterBounds[0] + 25000f) < 0.1f && Math.abs(waterBounds[3] - 25000f) < 0.1f,
                    "vertices " + water.vertexCount() + " x " + waterBounds[0] + ".." + waterBounds[3]);
                check("lowpoly water material", "G3_Myrtana_Water_River_LOWPOLY_01_A.xshmat"
                    .equals(water.elements().get(0).materialName()), water.elements().get(0).materialName());

                Xcmsh sea = Xcmsh.parse(compiledMeshes.read(
                    "g3_world_sea_01/g3_world_seamesh_001.xcmsh"));
                Xcmsh.MeshElement seaElement = sea.elements().get(0);
                check("sea tile material", "G3_Myrtana_Water_Sea_01_A.xshmat"
                    .equals(seaElement.materialName()), seaElement.materialName());
                check("sea tile authored planar UVs", seaElement.texCoords() != null
                    && seaElement.texCoords().length >= 6 && seaElement.texCoords()[0] > 80f,
                    seaElement.texCoords() == null ? "missing" : "uv0 " + seaElement.texCoords()[0] + "," + seaElement.texCoords()[1]);
            }
        }

        try (G3Vfs materials = G3Vfs.open(data, java.util.List.of("_compiledMaterial"))) {
            Xshmat wood = Xshmat.parse(materials.read("G3_Architecture_Wood_04_A.xshmat"));
            check("wood material shader class", "eCShaderDefault".equals(wood.shaderClass()), wood.shaderClass());
            check("wood material object end", wood.endOffset() == 1327, "end " + wood.endOffset());
            check("wood material blend normal", wood.blendMode() == 0, "blend " + wood.blendMode());
            check("wood material specular enabled", wood.enableSpecular(), "disabled");
            check("wood diffuse texture", "G3_Architecture_Wood_04_Diffuse_01.tga".equals(wood.diffuseTexture()), wood.diffuseTexture());
            check("wood normal texture", "G3_Architecture_Wood_04_Normal_02.tga".equals(wood.normalTexture()), wood.normalTexture());
            check("wood diffuse compiled-image name", "g3_architecture_wood_04_diffuse_01".equals(Xshmat.compiledImageName(wood.diffuseTexture())),
                Xshmat.compiledImageName(wood.diffuseTexture()));

            Xshmat crystal = Xshmat.parse(materials.read("G3_Nature_Crystal_Green_01_A.xshmat"));
            check("crystal material object end", crystal.endOffset() == 1180, "end " + crystal.endOffset());
            check("crystal brighten blend", crystal.blendMode() == 7, "blend " + crystal.blendMode());
            check("crystal diffuse texture", "G3_Special_Lightstreak_02_Diffuse_01.tga".equals(crystal.diffuseTexture()), crystal.diffuseTexture());
            check("crystal self-illumination texture", "G3_Special_Lightstreak_02_Diffuse_01.tga".equals(crystal.textureByRole().get("selfIllumination")),
                crystal.textureByRole().get("selfIllumination"));
            check("crystal constant specular role", crystal.constantByRole().containsKey("specular"), crystal.constantByRole().keySet().toString());

            Xshmat wall = Xshmat.parse(materials.read("G3_Nature_Wall_Stone_01_B.xshmat"));
            Xshmat.DiffuseGraph wallGraph = wall.diffuseGraph();
            check("wall diffuse graph supported", wallGraph.supported, "supported " + wallGraph.supported);
            if ("G3_Nature_Wall_Stone_07_Diffuse_02.tga".equals(wall.diffuseTexture())) {
                check("wall diffuse graph is vertex-alpha blend", wallGraph.vertexAlphaBlend,
                    "supported " + wallGraph.supported + " blend " + wallGraph.vertexAlphaBlend);
                check("wall diffuse graph branches", wallGraph.first.colorTexture.endsWith("G3_Nature_Wall_Stone_07_Diffuse_02.tga")
                    && wallGraph.second.colorTexture.endsWith("G3_Nature_Wall_Stone_01_Diffuse_01.tga"),
                    wallGraph.first.colorTexture + " / " + wallGraph.second.colorTexture);
            } else {
                check("wall diffuse texture", "G3_Nature_Wall_Stone_01_Diffuse_01.tga".equals(wall.diffuseTexture()),
                    wall.diffuseTexture());
                check("wall diffuse graph is direct sampler", !wallGraph.vertexAlphaBlend
                    && wallGraph.first.colorTexture.endsWith("G3_Nature_Wall_Stone_01_Diffuse_01.tga"),
                    wallGraph.first.colorTexture + " blend " + wallGraph.vertexAlphaBlend);
            }

            Xshmat roofshingle = Xshmat.parse(materials.read("G3_Architecture_Roofshingle_01_A.xshmat"));
            check("thatch roof material is opaque", roofshingle.blendMode() == 0 && roofshingle.maskReference() == 0,
                "blend " + roofshingle.blendMode() + " mask " + roofshingle.maskReference());
            check("thatch roof material shader", "eCShaderDefault".equals(roofshingle.shaderClass()), roofshingle.shaderClass());

            Xshmat grass = Xshmat.parse(materials.read("G3_Nature_Ground_Grass_01_A.xshmat"));
            Xshmat.DiffuseGraph grassGraph = grass.diffuseGraph();
            check("grass diffuse graph supported", grassGraph.supported && !grassGraph.vertexAlphaBlend,
                "supported " + grassGraph.supported + " blend " + grassGraph.vertexAlphaBlend);
            check("grass detail multiply branch", grassGraph.first.detailTexture != null
                && grassGraph.first.detailTexture.endsWith("G3_Misc_Detailmap_01_Diffuse_01.tga"),
                String.valueOf(grassGraph.first.detailTexture));
            check("grass original texcoord scales", Math.abs(grassGraph.first.colorScale - 0.1428f) < 0.00001f
                && Math.abs(grassGraph.first.detailScale - 0.025f) < 0.00001f,
                grassGraph.first.colorScale + "/" + grassGraph.first.detailScale);

            Xshmat city = Xshmat.parse(materials.read("G3_Architecture_Ground_City_04_A.xshmat"));
            Xshmat.DiffuseGraph cityGraph = city.diffuseGraph();
            check("city terrain diffuse graph is detail blend", cityGraph.supported && cityGraph.vertexAlphaBlend
                && cityGraph.first.detailTexture != null && cityGraph.second.detailTexture != null,
                "supported " + cityGraph.supported + " blend " + cityGraph.vertexAlphaBlend);

            Xshmat river = Xshmat.parse(materials.read("G3_Myrtana_Water_River_01_A.xshmat"));
            check("river water shader class", "eCShaderWater".equals(river.shaderClass()), river.shaderClass());
            check("river water translucent blend", river.blendMode() == 2, "blend " + river.blendMode());

            Xshmat sea = Xshmat.parse(materials.read("G3_Myrtana_Water_Sea_01_A.xshmat"));
            check("sea water shader class", "eCShaderWater".equals(sea.shaderClass()), sea.shaderClass());
            check("sea water opaque blend", sea.blendMode() == 0, "blend " + sea.blendMode());

            Xshmat ocean = Xshmat.parse(materials.read("G3_Myrtana_Water_Ocean_01_A.xshmat"));
            check("ocean water translucent blend", ocean.blendMode() == 2, "blend " + ocean.blendMode());
            check("ocean water bump textures", "G3_Special_Water_01_Normal_01.tga".equals(ocean.textureByRole().get("staticBump"))
                && "G3_Special_Water_01_Normal_04.tga".equals(ocean.textureByRole().get("flowingBump")),
                ocean.textureByRole().get("staticBump") + " / " + ocean.textureByRole().get("flowingBump"));

            Xshmat lowpolyRiver = Xshmat.parse(materials.read("g3_myrtana_water_river_lowpoly_01_a.xshmat"));
            check("lowpoly river water shader class", "eCShaderWater".equals(lowpolyRiver.shaderClass()), lowpolyRiver.shaderClass());
            check("river water bump textures", "G3_Special_Water_01_Normal_01.tga".equals(river.textureByRole().get("staticBump"))
                && "G3_Special_Water_01_Normal_01.tga".equals(river.textureByRole().get("flowingBump")),
                river.textureByRole().get("staticBump") + " / " + river.textureByRole().get("flowingBump"));

            Xshmat falls = Xshmat.parse(materials.read("G3_Myrtana_Water_Falls_01_A.xshmat"));
            check("waterfall brighten blend", falls.blendMode() == 7, "blend " + falls.blendMode());
            check("waterfall opacity texture", "G3_Special_Waterfall_01_Diffuse_01.tga".equals(falls.textureByRole().get("opacity")),
                falls.textureByRole().get("opacity"));

            Xshmat eyes = Xshmat.parse(materials.read("DiegoEyes.xshmat"));
            check("diego eyes occlusion blend", eyes.blendMode() == 8, "blend " + eyes.blendMode());

            Xshmat direct = Xshmat.parse(materials.read("G3_Objects_Desert_Stuff_V_07_A.xshmat"));
            check("direct xshmat diffuse texture", "G3_Objects_Desert_Stuff_V_07_Diffuse_01.tga".equals(direct.diffuseTexture()),
                direct.diffuseTexture());
        }

        System.out.println(passed + " passed, " + failed + " failed");
        return failed;
    }

    @Test
    void gothicAssetRegressionSuite() throws Exception {
        Path game = ca.artemis.game.world.OriginalWorldLoader.GAME_DIRECTORY;
        Path data = Files.isDirectory(game.resolve("Data")) ? game.resolve("Data") : game;
        Assumptions.assumeTrue(Files.exists(data.resolve("Speedtrees.pak")), "original Gothic 3 data is not installed");
        assertEquals(0, run(game));
    }
}
