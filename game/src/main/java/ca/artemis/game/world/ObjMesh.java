package ca.artemis.game.world;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimal OBJ loader producing interleaved vertices (pos3 + norm3 + uv2 + col4)
 * and per-material index ranges, matching the OBJs produced by XcmshToObj.
 */
public class ObjMesh {

    public static class MaterialRange {
        public final String material;
        public final int firstIndex;
        public final int indexCount;

        public MaterialRange(String material, int firstIndex, int indexCount) {
            this.material = material;
            this.firstIndex = firstIndex;
            this.indexCount = indexCount;
        }
    }

    public float[] vertices;   // 12 floats per vertex
    public int[] indices;
    public MaterialRange[] ranges;

    public static ObjMesh load(Path path) throws IOException {
        List<float[]> positions = new ArrayList<>();
        List<float[]> vcolors = new ArrayList<>();
        List<float[]> normals = new ArrayList<>();
        List<float[]> texcoords = new ArrayList<>();

        // material name -> list of triangles; each triangle = 3 verts x {vi,ti,ni}
        Map<String, List<int[][]>> facesByMat = new LinkedHashMap<>();
        String currentMat = "default";

        try (BufferedReader br = Files.newBufferedReader(path)) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isEmpty() || line.charAt(0) == '#') continue;
                if (line.startsWith("v ")) {
                    String[] t = line.substring(2).trim().split("\\s+");
                    positions.add(new float[]{f(t[0]), f(t[1]), f(t[2])});
                    if (t.length >= 7) {
                        vcolors.add(new float[]{f(t[3]), f(t[4]), f(t[5]), f(t[6])});
                    } else {
                        vcolors.add(new float[]{0f, 0f, 0f, 1f});
                    }
                } else if (line.startsWith("vt ")) {
                    String[] t = line.substring(3).trim().split("\\s+");
                    texcoords.add(new float[]{f(t[0]), f(t[1])});
                } else if (line.startsWith("vn ")) {
                    String[] t = line.substring(3).trim().split("\\s+");
                    normals.add(new float[]{f(t[0]), f(t[1]), f(t[2])});
                } else if (line.startsWith("usemtl ")) {
                    currentMat = line.substring(7).trim();
                } else if (line.startsWith("f ")) {
                    String[] t = line.substring(2).trim().split("\\s+");
                    if (t.length < 3) continue;
                    int[][] face = new int[3][];
                    for (int i = 0; i < 3; i++) {
                        face[i] = parseFaceVertex(t[i]);
                    }
                    facesByMat.computeIfAbsent(currentMat, k -> new ArrayList<>()).add(face);
                }
            }
        }

        // weld vertices on (v,vt,vn)
        Map<Long, Integer> weld = new HashMap<>();
        List<Float> verts = new ArrayList<>();
        List<Integer> idx = new ArrayList<>();

        List<MaterialRange> ranges = new ArrayList<>();
        for (Map.Entry<String, List<int[][]>> e : facesByMat.entrySet()) {
            int start = idx.size();
            for (int[][] face : e.getValue()) {
                for (int[] fv : face) {
                    long key = ((long) fv[0] << 42) | ((long) (fv[1] + 1) << 21) | (fv[2] + 1);
                    Integer id = weld.get(key);
                    if (id == null) {
                        id = verts.size() / 12;
                        weld.put(key, id);
                        float[] p = positions.get(fv[0]);
                        float[] n = fv[2] >= 0 && fv[2] < normals.size() ? normals.get(fv[2]) : new float[]{0,1,0};
                        float[] uv = fv[1] >= 0 && fv[1] < texcoords.size() ? texcoords.get(fv[1]) : new float[]{0,0};
                        verts.add(p[0]); verts.add(p[1]); verts.add(p[2]);
                        verts.add(n[0]); verts.add(n[1]); verts.add(n[2]);
                        verts.add(uv[0]); verts.add(uv[1]);
                        float[] vc = vcolors.get(fv[0]);
                        verts.add(vc[0]); verts.add(vc[1]); verts.add(vc[2]); verts.add(vc[3]);
                    }
                    idx.add(id);
                }
            }
            ranges.add(new MaterialRange(e.getKey(), start, idx.size() - start));
        }

        ObjMesh m = new ObjMesh();
        m.vertices = new float[verts.size()];
        for (int i = 0; i < verts.size(); i++) m.vertices[i] = verts.get(i);
        m.indices = idx.stream().mapToInt(Integer::intValue).toArray();
        m.ranges = ranges.toArray(new MaterialRange[0]);
        return m;
    }

    private static float f(String s) {
        return Float.parseFloat(s);
    }

    /** Parse "a/b/c" (b and c optional) into {vi, ti, ni}, 0-based; missing -> -1. */
    private static int[] parseFaceVertex(String token) {
        String[] p = token.split("/");
        int vi = Integer.parseInt(p[0]) - 1;
        int ti = p.length > 1 && !p[1].isEmpty() ? Integer.parseInt(p[1]) - 1 : -1;
        int ni = p.length > 2 && !p[2].isEmpty() ? Integer.parseInt(p[2]) - 1 : -1;
        return new int[]{vi, ti, ni};
    }
}
