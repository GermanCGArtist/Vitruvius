package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

/**
 * Renders what a node makes into a small PNG, without Minecraft or OpenGL, so an AI client (the MCP server) can see
 * the result of its edits: an isometric view of the blocks from one of the four corners, or a flat top, front or side
 * view. Block colours are guessed from the block's name; good enough to tell stone from wood, glass and wool.
 */
public final class PreviewImage {
    private PreviewImage() {}

    public enum View { ISO_SE, ISO_SW, ISO_NW, ISO_NE, ISO_BOTTOM_SE, ISO_BOTTOM_SW, ISO_BOTTOM_NW, ISO_BOTTOM_NE, TOP, BOTTOM, FRONT, SIDE }

    /** Cutaway and sign-rendering options for {@link #render(GraphEvaluator.Geometry, View, int, Options)}. */
    public record Options(Integer minY, Integer maxY, Integer clipY, boolean showSigns) {
        public static final Options DEFAULT = new Options(null, null, null, true);

        public Integer effectiveMaxY() {
            if (maxY == null) return clipY;
            if (clipY == null) return maxY;
            return Math.min(maxY, clipY);
        }

        public boolean includesY(int y) {
            if (minY != null && y < minY) return false;
            Integer max = effectiveMaxY();
            return max == null || y <= max;
        }
    }

    private record SignLabel(SignTextData.Label label, int plateRgb) {}
    private record DrawnSign(int x, int y, int depth, SignTextData.Label label, int plateRgb) {}

    private static final int BACKGROUND = 0x24272C, CURVE = 0xFF5FD7;

    /** A PNG of {@code geometry} at most {@code maxSize} pixels on its longer side. */
    public static byte[] render(GraphEvaluator.Geometry geometry, View view, int maxSize) {
        return render(geometry, view, maxSize, Options.DEFAULT);
    }

    /** A PNG of {@code geometry} with optional Y-cutaway bounds and sign text rendering. */
    public static byte[] render(GraphEvaluator.Geometry geometry, View view, int maxSize, Options options) {
        if (options == null) options = Options.DEFAULT;
        maxSize = Math.clamp(maxSize, 64, 2048);
        if (geometry == null) return emptyPng();
        if (geometry.field != null) return field(geometry.field, maxSize);
        Map<Vec3i,Integer> colors = new HashMap<>();
        List<SignLabel> signs = new ArrayList<>();
        for (var e : geometry.blocks.entrySet()) {
            if (!options.includesY(e.getKey().y())) continue;
            int rgb = color(e.getValue().state());
            colors.put(e.getKey(), rgb);
            if (options.showSigns() && e.getValue().blockEntity() != null) {
                SignTextData.Label label = SignTextData.extract(e.getKey(), e.getValue().state(), e.getValue().blockEntity());
                if (label != null) signs.add(new SignLabel(label, rgb));
            }
        }
        for (Curve c : geometry.curves) {
            for (Vec3i p : c.rasterize(200_000)) {
                if (options.includesY(p.y())) colors.putIfAbsent(p, CURVE);
            }
        }
        if (colors.isEmpty()) return emptyPng();
        if (signs.isEmpty()) colors=shapes(geometry,colors);
        return switch (view) {
            case TOP, BOTTOM, FRONT, SIDE -> flat(colors, signs, view, maxSize);
            default -> iso(colors, signs, view, maxSize);
        };
    }

    /** Four samples per axis for small headless close-ups. Avoid expanding entire builds. */
    static Map<Vec3i,Integer> shapes(GraphEvaluator.Geometry g,Map<Vec3i,Integer> colors) {
        if (colors.size()>2048 || colors.keySet().stream().map(g.blocks::get).filter(Objects::nonNull)
                .noneMatch(c->GeometryAnalyzer.partial(c) && !GeometryAnalyzer.type(c).endsWith("glass"))) return colors;
        Map<Vec3i,Integer> detail=new HashMap<>();
        for (var entry:colors.entrySet()) {
            Vec3i p=entry.getKey();
            var cell=g.blocks.get(p);
            String state=cell==null?"":cell.state(), name=GeometryAnalyzer.type(cell);
            boolean rail=GeometryAnalyzer.rail(cell), torch=name.endsWith("torch");
            boolean slab=name.endsWith("_slab") && !state.contains("type=double");
            boolean stairs=name.endsWith("_stairs");
            boolean top=state.contains("half=top") || state.contains("type=top");
            for (int x=0;x<4;x++) for (int y=0;y<4;y++) for (int z=0;z<4;z++) {
                boolean middleX=x==1 || x==2, middleZ=z==1 || z==2;
                if (rail && !(middleX && middleZ)) {
                    String dir=middleX?(z==0?"north":"south"):middleZ?(x==0?"west":"east"):null;
                    if (dir==null || !(state.contains(dir+"=true") || state.contains(dir+"=tall")
                            || y<3 && state.contains(dir+"=low"))) continue;
                }
                if (torch && (x!=1 || z!=1 || y==3)) continue;
                if ((slab || stairs) && (y>=2)!=top) {
                    if (slab) continue;
                    boolean raised=state.contains("facing=east")?x>=2:state.contains("facing=west")?x<2:
                            state.contains("facing=south")?z>=2:z<2;
                    if (!raised) continue;
                }
                detail.put(new Vec3i(4*p.x()+x,4*p.y()+y,4*p.z()+z),torch && y==2?0xffdd33:entry.getValue());
            }
        }
        return detail;
    }

    static byte[] renderColors(Map<Vec3i,Integer> colors,View view,int size) {
        if (colors.isEmpty()) return emptyPng();
        return switch(view) {
            case TOP, BOTTOM, FRONT, SIDE -> flat(colors,List.of(),view,size);
            default -> iso(colors,List.of(),view,size);
        };
    }

    private static byte[] emptyPng() {
        int[] px = new int[64 * 64];
        Arrays.fill(px, BACKGROUND);
        return png(px, 64, 64);
    }

    // ------------------------------------------------------------------ isometric

    private static Vec3i turn(Vec3i p, View view) {
        // looking from +X +Z (south-east); the other corners turn the model first
        return switch (view) {
            case ISO_BOTTOM_SE -> new Vec3i(p.x(),-p.y(),p.z());
            case ISO_BOTTOM_SW -> new Vec3i(p.z(),-p.y(),-p.x());
            case ISO_BOTTOM_NE -> new Vec3i(-p.z(),-p.y(),p.x());
            case ISO_BOTTOM_NW -> new Vec3i(-p.x(),-p.y(),-p.z());
            case ISO_SW -> new Vec3i(p.z(), p.y(), -p.x());
            case ISO_NW -> new Vec3i(-p.x(), p.y(), -p.z());
            case ISO_NE -> new Vec3i(-p.z(), p.y(), p.x());
            default -> p;
        };
    }

    private static Vec3d turnDir(Vec3d d, View view) {
        return switch (view) {
            case ISO_BOTTOM_SE -> new Vec3d(d.x(),-d.y(),d.z());
            case ISO_BOTTOM_SW -> new Vec3d(d.z(),-d.y(),-d.x());
            case ISO_BOTTOM_NE -> new Vec3d(-d.z(),-d.y(),d.x());
            case ISO_BOTTOM_NW -> new Vec3d(-d.x(),-d.y(),-d.z());
            case ISO_SW -> new Vec3d(d.z(), d.y(), -d.x());
            case ISO_NW -> new Vec3d(-d.x(), d.y(), -d.z());
            case ISO_NE -> new Vec3d(-d.z(), d.y(), d.x());
            default -> d;
        };
    }

    private static byte[] iso(Map<Vec3i,Integer> colors, List<SignLabel> signs, View view, int maxSize) {
        Map<Vec3i,Integer> turned = new HashMap<>(colors.size() * 2);
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (var e : colors.entrySet()) {
            Vec3i p = turn(e.getKey(), view);
            turned.put(p, e.getValue());
            minX = Math.min(minX, p.x()); minY = Math.min(minY, p.y()); minZ = Math.min(minZ, p.z());
            maxX = Math.max(maxX, p.x()); maxY = Math.max(maxY, p.y()); maxZ = Math.max(maxZ, p.z());
        }
        int dx = maxX - minX + 1, dy = maxY - minY + 1, dz = maxZ - minZ + 1;
        // screen: u = (x - z) * s, v = (x + z) * s / 2 - y * s
        double unitsW = dx + dz, unitsH = (dx + dz) / 2.0 + dy;
        double s = Math.min(24, (maxSize - 16) / Math.max(unitsW, unitsH));
        if (dx<=0 || dy<=0 || dz<=0 || unitsW<=0 || unitsH<=0)
            throw new IllegalArgumentException("Invalid preview extent, use a smaller crop");
        int w = (int) Math.ceil(unitsW * s) + 16, h = (int) Math.ceil(unitsH * s) + 16;
        double ox = dz * s + 8, oy = dy * s + 8;
        int[] px = new int[w * h];
        Arrays.fill(px, BACKGROUND);
        List<Vec3i> order = new ArrayList<>(turned.keySet());
        order.sort(Comparator.comparingInt((Vec3i p) -> p.x() + p.y() + p.z()).thenComparingInt(Vec3i::y));
        int[] owner = signs.isEmpty() ? null : new int[w * h];
        Map<Vec3i, Integer> indexByPos = signs.isEmpty() ? Map.of() : new HashMap<>(order.size() * 2);
        if (owner != null) Arrays.fill(owner, -1);
        boolean edges = s >= 5;
        for (int idx = 0; idx < order.size(); idx++) {
            Vec3i p = order.get(idx);
            if (owner != null) indexByPos.put(p, idx);
            int c = turned.get(p);
            double x = p.x() - minX, y = p.y() - minY, z = p.z() - minZ;
            boolean top = !turned.containsKey(new Vec3i(p.x(), p.y() + 1, p.z()));
            boolean east = !turned.containsKey(new Vec3i(p.x() + 1, p.y(), p.z()));
            boolean south = !turned.containsKey(new Vec3i(p.x(), p.y(), p.z() + 1));
            if (top) quad(px, owner, idx, w, h, s, ox, oy, edges, shade(c, 1.0),
                    x, y + 1, z, x + 1, y + 1, z, x + 1, y + 1, z + 1, x, y + 1, z + 1);
            if (east) quad(px, owner, idx, w, h, s, ox, oy, edges, shade(c, 0.78),
                    x + 1, y, z, x + 1, y + 1, z, x + 1, y + 1, z + 1, x + 1, y, z + 1);
            if (south) quad(px, owner, idx, w, h, s, ox, oy, edges, shade(c, 0.62),
                    x, y, z + 1, x + 1, y, z + 1, x + 1, y + 1, z + 1, x, y + 1, z + 1);
        }
        if (owner != null) {
            List<DrawnSign> drawn = new ArrayList<>();
            double invSqrt3 = 1.0 / Math.sqrt(3.0);
            for (SignLabel sLabel : signs) {
                SignTextData.Label lbl = sLabel.label();
                Vec3d tn = turnDir(lbl.normal(), view);
                if ((tn.x() + tn.y() + tn.z()) * invSqrt3 <= 0.1) continue;
                Vec3i tp = turn(lbl.pos(), view);
                Integer idx = indexByPos.get(tp);
                if (idx == null) continue;
                double fx = tp.x() - minX + 0.5 + 0.45 * tn.x();
                double fy = tp.y() - minY + 0.5;
                double fz = tp.z() - minZ + 0.5 + 0.45 * tn.z();
                int tu = (int) Math.floor((fx - fz) * s + ox);
                int tv = (int) Math.floor((fx + fz) * s / 2.0 - fy * s + oy);
                if (tu < 0 || tu >= w || tv < 0 || tv >= h || owner[tv * w + tu] != idx) continue;
                drawn.add(new DrawnSign(tu, tv, tp.x() + tp.y() + tp.z(), lbl, sLabel.plateRgb()));
            }
            drawn.sort(Comparator.comparingInt(DrawnSign::depth));
            for (DrawnSign ds : drawn) {
                PreviewSignRaster.drawPlate(px, w, h, ds.x(), ds.y(), ds.label().lines(), ds.label().rgb(), ds.label().glow(), ds.plateRgb());
            }
        }
        return png(px, w, h);
    }

    /** Fills a convex quad given by four corners in block space; darkens a thin rim when the blocks are big enough. */
    private static void quad(int[] px, int[] owner, int ownerIdx, int w, int h, double s, double ox, double oy, boolean edges, int color, double... c) {
        double[] u = new double[4], v = new double[4];
        for (int i = 0; i < 4; i++) {
            double x = c[i * 3], y = c[i * 3 + 1], z = c[i * 3 + 2];
            u[i] = (x - z) * s + ox;
            v[i] = (x + z) * s / 2 - y * s + oy;
        }
        int x0 = (int) Math.floor(Math.min(Math.min(u[0], u[1]), Math.min(u[2], u[3])));
        int x1 = (int) Math.ceil(Math.max(Math.max(u[0], u[1]), Math.max(u[2], u[3])));
        int y0 = (int) Math.floor(Math.min(Math.min(v[0], v[1]), Math.min(v[2], v[3])));
        int y1 = (int) Math.ceil(Math.max(Math.max(v[0], v[1]), Math.max(v[2], v[3])));
        x0 = Math.max(x0, 0); y0 = Math.max(y0, 0); x1 = Math.min(x1, w - 1); y1 = Math.min(y1, h - 1);
        double area = 0;
        for (int i = 0; i < 4; i++) { int j = (i + 1) & 3; area += u[i] * v[j] - u[j] * v[i]; }
        double sign = Math.signum(area);
        if (sign == 0) return;
        int rim = shade(color, 0.72);
        for (int y = y0; y <= y1; y++) for (int x = x0; x <= x1; x++) {
            double pu = x + .5, pv = y + .5, nearest = Double.MAX_VALUE;
            boolean inside = true;
            for (int i = 0; i < 4 && inside; i++) {
                int j = (i + 1) & 3;
                double eu = u[j] - u[i], ev = v[j] - v[i];
                double cross = (eu * (pv - v[i]) - ev * (pu - u[i])) * sign;
                if (cross < -1e-9) inside = false;
                else nearest = Math.min(nearest, cross / Math.max(1e-9, Math.hypot(eu, ev)));
            }
            if (inside) {
                int p = y * w + x;
                px[p] = edges && nearest < 1 ? rim : color;
                if (owner != null) owner[p] = ownerIdx;
            }
        }
    }

    // ------------------------------------------------------------------ flat views

    private static byte[] flat(Map<Vec3i,Integer> colors, List<SignLabel> signs, View view, int maxSize) {
        // (a, b) is the picture plane, d the depth towards the viewer
        int minA = Integer.MAX_VALUE, minB = Integer.MAX_VALUE, maxA = Integer.MIN_VALUE, maxB = Integer.MIN_VALUE;
        int minD = Integer.MAX_VALUE, maxD = Integer.MIN_VALUE;
        for (Vec3i p : colors.keySet()) {
            int[] abd = project(p, view);
            minA = Math.min(minA, abd[0]); maxA = Math.max(maxA, abd[0]);
            minB = Math.min(minB, abd[1]); maxB = Math.max(maxB, abd[1]);
            minD = Math.min(minD, abd[2]); maxD = Math.max(maxD, abd[2]);
        }
        int cols = maxA - minA + 1, rows = maxB - minB + 1;
        if (cols<=0 || rows<=0 || (long)cols*rows>16_000_000L || Math.max(cols,rows)>100000)
            throw new IllegalArgumentException("Preview extent too large, use a smaller crop");
        int s = Math.max(1, Math.min(24, (maxSize - 16) / Math.max(cols, rows)));
        int[] depth = new int[cols * rows], cell = new int[cols * rows];
        Arrays.fill(depth, Integer.MIN_VALUE);
        for (var e : colors.entrySet()) {
            int[] abd = project(e.getKey(), view);
            int i = (abd[1] - minB) * cols + (abd[0] - minA);
            if (abd[2] > depth[i]) { depth[i] = abd[2]; cell[i] = e.getValue(); }
        }
        int w = cols * s + 16, h = rows * s + 16;
        int[] px = new int[w * h];
        Arrays.fill(px, BACKGROUND);
        double span = Math.max(1, maxD - minD);
        for (int r = 0; r < rows; r++) for (int c = 0; c < cols; c++) {
            int i = r * cols + c;
            if (depth[i] == Integer.MIN_VALUE) continue;
            int color = shade(cell[i], 0.6 + 0.4 * (depth[i] - minD) / span);
            int rim = shade(color, 0.8);
            for (int y = 0; y < s; y++) for (int x = 0; x < s; x++)
                px[(8 + r * s + y) * w + 8 + c * s + x] = s >= 5 && (x == 0 || y == 0) ? rim : color;
        }
        if (!signs.isEmpty()) {
            Vec3d toCam = switch (view) {
                case TOP -> new Vec3d(0, 1, 0);
                case BOTTOM -> new Vec3d(0, -1, 0);
                case FRONT -> new Vec3d(0, 0, 1);
                default -> new Vec3d(1, 0, 0);
            };
            List<DrawnSign> drawn = new ArrayList<>();
            for (SignLabel sLabel : signs) {
                SignTextData.Label lbl = sLabel.label();
                if (lbl.normal().dot(toCam) <= 0.1) continue;
                int[] abd = project(lbl.pos(), view);
                int c = abd[0] - minA, r = abd[1] - minB, d = abd[2];
                if (c < 0 || c >= cols || r < 0 || r >= rows || depth[r * cols + c] != d) continue;
                int ax = 8 + c * s + s / 2;
                int ay = 8 + r * s + s / 2;
                drawn.add(new DrawnSign(ax, ay, d, lbl, sLabel.plateRgb()));
            }
            drawn.sort(Comparator.comparingInt(DrawnSign::depth));
            for (DrawnSign ds : drawn) {
                PreviewSignRaster.drawPlate(px, w, h, ds.x(), ds.y(), ds.label().lines(), ds.label().rgb(), ds.label().glow(), ds.plateRgb());
            }
        }
        return png(px, w, h);
    }

    /** Picture column, picture row (down) and depth towards the viewer. */
    private static int[] project(Vec3i p, View view) {
        return switch (view) {
            case BOTTOM -> new int[]{p.x(), -p.z(), -p.y()};
            case TOP -> new int[]{p.x(), p.z(), p.y()};          // north up, east right
            case FRONT -> new int[]{p.x(), -p.y(), p.z()};       // from the south, looking north
            default -> new int[]{-p.z(), -p.y(), p.x()};         // SIDE: from the east, looking west
        };
    }

    private static byte[] field(Field.Image image, int maxSize) {
        int n = image.size();
        int s = Math.max(1, Math.min(8, maxSize / n));
        int w = n * s, h = n * s;
        int[] px = new int[w * h];
        float[] values = image.values();
        for (int z = 0; z < n; z++) for (int x = 0; x < n; x++) {
            float v = Math.clamp(values[z * n + x], 0f, 1f);
            int g = Math.round(v * 255);
            for (int y = 0; y < s; y++) for (int k = 0; k < s; k++) px[(z * s + y) * w + x * s + k] = g << 16 | g << 8 | g;
        }
        return png(px, w, h);
    }

    // ------------------------------------------------------------------ colours

    private static int shade(int rgb, double f) {
        int r = (int) Math.min(255, ((rgb >> 16) & 255) * f), g = (int) Math.min(255, ((rgb >> 8) & 255) * f), b = (int) Math.min(255, (rgb & 255) * f);
        return r << 16 | g << 8 | b;
    }

    private static final String[][] COLORS = {
            {"white", "E9ECEC"}, {"light_gray", "8E8E86"}, {"gray", "3E4447"}, {"black", "1D1D21"}, {"brown", "835432"},
            {"red", "A12722"}, {"orange", "F07613"}, {"yellow", "F8C527"}, {"lime", "70B919"}, {"green", "546D1B"},
            {"cyan", "158991"}, {"light_blue", "3AAFD9"}, {"blue", "35399D"}, {"purple", "792AAC"}, {"magenta", "BD44B3"},
            {"pink", "ED8DAC"},
    };
    private static final String[][] MATERIALS = {
            {"glass", "A8D4E6"}, {"water", "3F76E4"}, {"lava", "D96415"}, {"ice", "91B7FD"}, {"snow", "F4FAFA"},
            {"gold", "F5D74A"}, {"iron", "D8D8D8"}, {"diamond", "62DBD5"}, {"emerald", "2FC96B"}, {"copper", "C06C50"},
            {"redstone", "AA1A0A"}, {"lapis", "26468E"}, {"quartz", "EBE5DE"}, {"amethyst", "8A63C2"},
            {"dark_oak", "4A3020"}, {"spruce", "6E5030"}, {"birch", "C8B77A"}, {"jungle", "A07350"}, {"acacia", "A85A32"},
            {"mangrove", "773934"}, {"cherry", "E2B2AC"}, {"bamboo", "C2AF52"}, {"crimson", "6A344B"}, {"warped", "2B6963"},
            {"oak", "A2834F"}, {"log", "6B5132"}, {"wood", "6B5132"}, {"leaves", "3C7A2A"}, {"grass", "5D9A3A"},
            {"moss", "5A7A2E"}, {"dirt", "866043"}, {"mud", "3C3936"}, {"clay", "A0A6B3"}, {"terracotta", "985E43"},
            {"sandstone", "D8CB9B"}, {"sand", "DBCFA3"}, {"gravel", "837E7E"}, {"deepslate", "4D4D51"},
            {"blackstone", "2A2328"}, {"basalt", "4E4D52"}, {"nether_brick", "2C161A"}, {"netherrack", "6F3535"},
            {"end_stone", "DCDFA0"}, {"purpur", "A97DA9"}, {"prismarine", "5DA69A"}, {"obsidian", "1B1529"},
            {"stone_brick", "7A7A7A"}, {"mud_brick", "8B6A4F"}, {"end_stone_brick", "DADC9E"}, {"brick", "966253"}, {"andesite", "888889"}, {"diorite", "BDBDBE"}, {"granite", "956755"},
            {"tuff", "6C6D66"}, {"calcite", "DFE0DC"}, {"cobblestone", "7F7F7F"}, {"stone", "7D7D7D"},
            {"bookshelf", "75603C"}, {"barrel", "8C6A3D"}, {"chest", "A3772F"}, {"lantern", "E3A24B"}, {"torch", "F2C14E"},
            {"glowstone", "F4D58C"}, {"sea_lantern", "C5DAD6"}, {"hay", "B59E2B"}, {"pumpkin", "C77718"},
            {"bone", "E1DDC9"}, {"coal", "2E2E2E"}, {"concrete", "8A8A8A"}, {"wool", "DADADA"},
    };

    /** A colour for a block state such as {@code minecraft:oak_stairs[facing=east]}. */
    public static int color(String state) {
        String id = state == null ? "" : state;
        int bracket = id.indexOf('[');
        if (bracket >= 0) id = id.substring(0, bracket);
        id = id.substring(id.indexOf(':') + 1);
        if (id.equals("air") || id.isEmpty()) return 0x404040;
        boolean dyed = id.contains("wool") || id.contains("concrete") || id.contains("terracotta") || id.contains("glass")
                || id.contains("carpet") || id.contains("candle") || id.contains("bed") || id.contains("banner") || id.contains("shulker");
        if (dyed) for (String[] c : COLORS) if (id.startsWith(c[0] + "_")) return Integer.parseInt(c[1], 16);
        for (String[] m : MATERIALS) if (id.contains(m[0])) return Integer.parseInt(m[1], 16);
        int hash = id.hashCode();
        return 0x505050 | (hash & 0x7F7F7F);
    }

    // ------------------------------------------------------------------ PNG

    static byte[] png(int[] rgb, int w, int h) {
        try {
            ByteArrayOutputStream raw = new ByteArrayOutputStream();
            try (DeflaterOutputStream z = new DeflaterOutputStream(raw, new Deflater(6))) {
                byte[] row = new byte[1 + w * 3];
                for (int y = 0; y < h; y++) {
                    row[0] = 0;
                    for (int x = 0; x < w; x++) {
                        int c = rgb[y * w + x];
                        row[1 + x * 3] = (byte) (c >> 16);
                        row[2 + x * 3] = (byte) (c >> 8);
                        row[3 + x * 3] = (byte) c;
                    }
                    z.write(row);
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'});
            byte[] header = new byte[13];
            put(header, 0, w);
            put(header, 4, h);
            header[8] = 8;   // bit depth
            header[9] = 2;   // RGB
            chunk(out, "IHDR", header);
            chunk(out, "IDAT", raw.toByteArray());
            chunk(out, "IEND", new byte[0]);
            return out.toByteArray();
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void put(byte[] b, int at, int v) {
        b[at] = (byte) (v >>> 24); b[at + 1] = (byte) (v >>> 16); b[at + 2] = (byte) (v >>> 8); b[at + 3] = (byte) v;
    }

    private static void chunk(ByteArrayOutputStream out, String type, byte[] data) throws IOException {
        byte[] len = new byte[4];
        put(len, 0, data.length);
        out.write(len);
        byte[] t = type.getBytes(StandardCharsets.US_ASCII);
        out.write(t);
        out.write(data);
        CRC32 crc = new CRC32();
        crc.update(t);
        crc.update(data);
        byte[] c = new byte[4];
        put(c, 0, (int) crc.getValue());
        out.write(c);
    }
}
