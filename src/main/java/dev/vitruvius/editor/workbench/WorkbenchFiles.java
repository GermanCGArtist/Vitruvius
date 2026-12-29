package dev.vitruvius.editor.workbench;

import com.google.gson.*;
import dev.vitruvius.Compat;
import dev.vitruvius.editor.assets.ThumbFile;
import dev.vitruvius.editor.assets.ThumbnailCache;
import dev.vitruvius.editor.assets.ThumbnailRaster;
import dev.vitruvius.editor.core.*;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.mc.*;
import dev.vitruvius.shape.mc.BlockParsing;
import dev.vitruvius.schematic.BlockPaletteGrid;
import dev.vitruvius.schematic.Schematic;
import dev.vitruvius.schematic.SchematicCache;
import dev.vitruvius.schematic.SchematicIo;
import dev.vitruvius.schematic.SchematicRegion;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.UnaryOperator;
import static dev.vitruvius.editor.workbench.GraphEvaluator.*;

/** Asset coordinates stay relative to the source origin, including negative region offsets. */
public final class WorkbenchFiles implements GraphEvaluator.Sources {
    private final Path directory;
    private final Set<Path> ancestors;
    final Set<Path> dependencies;
    /** The files each linked .lasm read when it was last loaded, so its stamp covers them too. */
    private static final Map<Path,List<Path>> LINKED = new java.util.concurrent.ConcurrentHashMap<>();
    public WorkbenchFiles(Path directory) { this(directory,new HashSet<>(),new LinkedHashSet<>()); }
    private WorkbenchFiles(Path directory,Set<Path> ancestors,Set<Path> dependencies) {
        this.directory = directory; this.ancestors = ancestors; this.dependencies=dependencies;
    }
    public Geometry customSchematic(String name) {
        try {
            var root=directory.toRealPath();
            var file=root.resolve(name).toRealPath();
            if(!file.startsWith(root) || !name.endsWith(".litematic")) throw new IOException("Expected a bundled .litematic");
            return schematic(file);
        } catch(IOException ex){throw new IllegalArgumentException("Invalid custom geometry: "+name,ex);}
    }

    @Override public Geometry load(String path) {
        try {
            Path file = directory.resolve(path).toRealPath();
            dependencies.add(file);
            if (!ancestors.add(file)) throw new IOException("Linked assembly cycle at " + file);
            try {
                if (path.endsWith(".heavymatic")) return readRegions(Files.readString(file));
                if (path.endsWith(".lasm")) {
                    var graph = AssemblyIo.read(file).graph;
                    if (graph == null) throw new IOException("Open a procedural assembly or import its schematic");
                    Set<Path> linked = new LinkedHashSet<>();
                    Geometry result = new GraphEvaluator(graph,new WorkbenchFiles(file.getParent(),ancestors,linked)).geometry(graph.output);
                    dependencies.addAll(linked);
                    LINKED.put(file, List.copyOf(linked));
                    return result;
                }
                if (!path.endsWith(".litematic")) throw new IOException("Choose a .litematic, .heavymatic or .lasm");
                return schematic(file);
            } finally { ancestors.remove(file); }
        } catch (IOException e) { throw new IllegalArgumentException(e.getMessage(),e); }
    }
    /** Paths, modification times and sizes of the file and, for a linked assembly, every file it read. */
    @Override public Object stamp(String path) {
        try {
            Path file = directory.resolve(path).toRealPath();
            List<Path> files = new ArrayList<>(List.of(file));
            if (path.endsWith(".lasm")) {
                List<Path> linked = LINKED.get(file);
                if (linked == null) return null;                // not loaded yet: its dependencies are unknown
                files.addAll(linked);
            }
            StringBuilder stamp = new StringBuilder();
            for (Path f : files)
                stamp.append(f).append('@').append(Files.getLastModifiedTime(f).toMillis()).append(':').append(Files.size(f)).append(';');
            return stamp.toString();
        } catch (IOException | RuntimeException e) { return null; }
    }
    @Override public UnaryOperator<String> blockRotation(GridRotation rotation) {
        var orientation = new BlockOrientation(rotation);
        return id -> BlockStateParser.serialize(orientation.apply(state(id)));
    }
    @Override public UnaryOperator<String> blockMirror(int axis) {
        return id -> {
            BlockState s = BlockParsing.parse(id);
            if (s == null) return id;
            BlockState m = switch (axis) {
                case 0 -> s.mirror(net.minecraft.world.level.block.Mirror.FRONT_BACK);     // east <-> west
                case 2 -> s.mirror(net.minecraft.world.level.block.Mirror.LEFT_RIGHT);     // north <-> south
                default -> upsideDown(s);
            };
            return m == s ? id : BlockStateParser.serialize(m);
        };
    }
    /** Mirrored top to bottom: stairs and trapdoors flip their half, slabs their type, up and down facings swap. */
    private static BlockState upsideDown(BlockState s) {
        BlockState out = s;
        for (var property : s.getProperties()) out = flipVertical(out, property);
        return out;
    }
    private static <T extends Comparable<T>> BlockState flipVertical(BlockState s, net.minecraft.world.level.block.state.properties.Property<T> property) {
        T value = s.getValue(property);
        Object flipped = switch (value) {
            case net.minecraft.world.level.block.state.properties.Half h -> h == net.minecraft.world.level.block.state.properties.Half.TOP
                    ? net.minecraft.world.level.block.state.properties.Half.BOTTOM : net.minecraft.world.level.block.state.properties.Half.TOP;
            case net.minecraft.world.level.block.state.properties.SlabType t -> t == net.minecraft.world.level.block.state.properties.SlabType.TOP
                    ? net.minecraft.world.level.block.state.properties.SlabType.BOTTOM
                    : t == net.minecraft.world.level.block.state.properties.SlabType.BOTTOM ? net.minecraft.world.level.block.state.properties.SlabType.TOP : t;
            case Direction d -> d.getAxis() == Direction.Axis.Y ? d.getOpposite() : d;
            default -> value;
        };
        if (flipped == value || !property.getPossibleValues().contains(flipped)) return s;
        return s.setValue(property, property.getValueClass().cast(flipped));
    }
    @Override public String withProperties(String block, String from) {
        BlockState to = BlockParsing.parse(block), old = BlockParsing.parse(from);
        if (to == null || old == null) return block;
        BlockState out = to;
        for (var property : old.getProperties()) out = copyProperty(out, old, property);
        return BlockStateParser.serialize(out);
    }
    private static <T extends Comparable<T>> BlockState copyProperty(BlockState into, BlockState from, net.minecraft.world.level.block.state.properties.Property<T> property) {
        return into.hasProperty(property) ? into.setValue(property, from.getValue(property)) : into;
    }
    @Override public String setProperties(String state, String targetBlock, String properties, boolean keepProperties) {
        return BlockPropertyOps.applyMc(state, targetBlock, properties, keepProperties);
    }
    @Override public void completeBlock(Geometry geometry, Cell anchor, boolean beds, boolean doors) {
        completeBlock(geometry, anchor, beds, doors, false);
    }
    @Override public void completeBlock(Geometry geometry, Cell anchor, boolean beds, boolean doors, boolean chests) {
        BlockState state = BlockParsing.parse(anchor.state());
        if (state == null) return;
        boolean pairChest = chests && state.getBlock() instanceof ChestBlock;
        boolean pair = pairChest || (beds && state.getBlock() instanceof AbstractBedBlock) || (doors && state.getBlock() instanceof DoorBlock);
        if (!pair) return;
        if (pairChest && state.getValue(ChestBlock.TYPE) == ChestType.SINGLE) {
            state = state.setValue(ChestBlock.TYPE, ChestType.LEFT);
            geometry.put(Vec3i.ZERO, new Cell(BlockStateParser.serialize(state), anchor.blockEntity()));
        }
        BlockParts other = BlockParts.companion(state);
        if (other != null) geometry.put(other.offset(), new Cell(BlockStateParser.serialize(other.state()), null));
    }
    @Override public Object blockEntity(String state, String signText, String signColor, boolean signGlow) {
        if (signText == null || signText.isBlank()) return null;
        BlockState parsed = BlockParsing.parse(state);
        if (parsed == null || !(parsed.getBlock() instanceof net.minecraft.world.level.block.SignBlock block)) return null;
        boolean hanging = block instanceof net.minecraft.world.level.block.HangingSignBlock;
        return SignTextData.toTag(hanging, signText, signColor, signGlow);
    }
    @Override public void connectNeighbors(Geometry geometry) {
        Map<String,Optional<BlockState>> palette = new HashMap<>();
        Map<BlockState,String> serialized = new HashMap<>();
        List<Map.Entry<Vec3i,Cell>> walls = new ArrayList<>();
        for (var entry : geometry.blocks.entrySet()) {
            Cell cell = entry.getValue();
            BlockState original = parsed(cell,palette);
            if (original == null) continue;
            if (original.getBlock() instanceof WallBlock) {
                walls.add(entry);
                continue;
            }
            if (!(original.getBlock() instanceof IronBarsBlock || original.getBlock() instanceof FenceBlock)) continue;
            BlockState connected = original;
            for (var side : CrossCollisionBlock.PROPERTY_BY_DIRECTION.entrySet()) {
                Direction direction = side.getKey();
                Vec3i neighborPos = offset(entry.getKey(),direction);
                BlockState neighbor = parsed(geometry.blocks.get(neighborPos),palette);
                boolean attaches = false;
                if (neighbor != null) {
                    Direction face = direction.getOpposite();
                    boolean sturdy = neighbor.isFaceSturdy(EmptyBlockGetter.INSTANCE,pos(neighborPos),face);
                    attaches = original.getBlock() instanceof FenceBlock fence
                            ? neighbor.is(fence) || fence.connectsTo(neighbor,sturdy,face)
                            : ((IronBarsBlock)original.getBlock()).attachsTo(neighbor,sturdy);
                }
                connected = connected.setValue(side.getValue(),attaches);
            }
            if (connected != original)
                entry.setValue(new Cell(serialized.computeIfAbsent(connected,BlockStateParser::serialize),cell.blockEntity()));
        }
        // A lower wall can inherit its post from the wall above it.
        walls.sort(Comparator.comparingInt((Map.Entry<Vec3i,Cell> entry) -> entry.getKey().y()).reversed());
        for (var entry : walls) {
            Cell cell = entry.getValue();
            BlockState original = parsed(cell,palette);
            BlockState connected = WallConnections.connect(original,pos(entry.getKey()),neighbor ->
                    parsed(geometry.blocks.get(new Vec3i(neighbor.getX(),neighbor.getY(),neighbor.getZ())),palette));
            if (connected != original)
                entry.setValue(new Cell(serialized.computeIfAbsent(connected,BlockStateParser::serialize),cell.blockEntity()));
        }
    }
    private static BlockState parsed(Cell cell, Map<String,Optional<BlockState>> palette) {
        return cell == null ? null : palette.computeIfAbsent(cell.state(),
                id -> Optional.ofNullable(BlockParsing.parse(id))).orElse(null);
    }
    private static Vec3i offset(Vec3i position, Direction direction) {
        return position.add(new Vec3i(direction.getStepX(),direction.getStepY(),direction.getStepZ()));
    }
    private static BlockState state(String id) {
        BlockState s = BlockParsing.parse(id);
        if (s == null || s.isAir()) throw new IllegalArgumentException("Expected a solid or decorative block: " + id);
        return s;
    }
    public static Geometry schematic(Path file) throws IOException {
        Schematic s = SchematicCache.shared().get(file);
        Geometry g = new Geometry();
        long scanned = 0;
        List<SchematicRegion> regions = new ArrayList<>(s.regions().values());
        regions.sort(Comparator.comparing(SchematicRegion::name));
        for (SchematicRegion r : regions) {
            BlockPaletteGrid grid = r.blocks();
            scanned += grid.volume();
            if (scanned > LIMIT) throw new IOException("Schematic exceeds evaluation budget");
            Map<Vec3i, CompoundTag> tiles = new HashMap<>();
            for (CompoundTag be : r.blockEntities()) {
                tiles.put(new Vec3i(be.getIntOr("x", 0), be.getIntOr("y", 0), be.getIntOr("z", 0)), be);
            }
            for (int y = 0; y < grid.sizeY(); y++) {
                for (int z = 0; z < grid.sizeZ(); z++) {
                    for (int x = 0; x < grid.sizeX(); x++) {
                        String st = grid.get(x, y, z);
                        if (BlockPaletteGrid.isAir(st)) continue;
                        g.put(new Vec3i(s.originX() + r.posX() + x, s.originY() + r.posY() + y, s.originZ() + r.posZ() + z),
                                new Cell(st, tiles.get(new Vec3i(x, y, z))));
                    }
                }
            }
        }
        return g;
    }
    /** Downsample an evaluated asset to a bounded grid for the library tile. */
    static ThumbFile.Thumb thumbnail(Path file,String name) {
        Geometry geometry=new WorkbenchFiles(file.getParent()).load(file.toAbsolutePath().toString());
        Box bounds=geometry.bounds();
        if (geometry.blocks.isEmpty() && geometry.regions.isEmpty()) return null;
        Vec3i size=bounds.size();
        int scale=Math.max(1,Math.ceilDiv(Math.max(size.x(),Math.max(size.y(),size.z())),32));
        int gx=Math.ceilDiv(size.x(),scale), gy=Math.ceilDiv(size.y(),scale), gz=Math.ceilDiv(size.z(),scale);
        Map<Vec3i,Integer> cells=new LinkedHashMap<>();
        Map<String,Integer> palette=new HashMap<>();
        for (var entry:geometry.blocks.entrySet()) {
            Vec3i p=entry.getKey().sub(bounds.min());
            int rgb=palette.computeIfAbsent(entry.getValue().state(), state->{
                BlockState block=BlockParsing.parse(state);
                return block==null?0x9ca3af:block.getMapColor(net.minecraft.world.level.EmptyBlockGetter.INSTANCE,BlockPos.ZERO).col;
            });
            cells.putIfAbsent(new Vec3i(p.x()/scale,p.y()/scale,p.z()/scale),0xff000000|rgb);
        }
        if (cells.isEmpty()) for (Region region:geometry.regions) {
            Vec3i min=region.box().min().sub(bounds.min());
            Vec3i max=region.box().maxExclusive().sub(bounds.min()).sub(ONE);
            for (int y=min.y()/scale;y<=max.y()/scale;y++)
                for (int z=min.z()/scale;z<=max.z()/scale;z++)
                    for (int x=min.x()/scale;x<=max.x()/scale;x++)
                        cells.put(new Vec3i(x,y,z),0xff659cba);
        }
        var cubes=cells.entrySet().stream().map(entry->{
            Vec3i p=entry.getKey();
            return new ThumbnailRaster.Cube(p.x(),p.y(),p.z(),entry.getValue(),63);
        }).toList();
        int pixels=ThumbnailCache.SIZE;
        int[] image=ThumbnailRaster.render(cubes,gx,gy,gz,pixels,pixels,Math.toRadians(225),Math.toRadians(32),0);
        return new ThumbFile.Thumb(new ThumbFile.Info(name,"","",size.x(),size.y(),size.z(),geometry.blocks.size()),
                pixels,pixels,image);
    }

    public static Geometry readRegions(String json) {
        var root = JsonParser.parseString(json).getAsJsonObject();
        if (root.get("version").getAsInt() != 1) throw new IllegalArgumentException("Unsupported heavymatic version");
        Geometry g = new Geometry();
        for (var item : root.getAsJsonArray("regions")) {
            var meta = item.getAsJsonObject().deepCopy();
            if (!meta.has("role") || !meta.get("role").isJsonPrimitive() || meta.get("role").getAsString().isBlank())
                throw new IllegalArgumentException("Heavymatic region is missing its role");
            var boxes = meta.remove("boxes").getAsJsonArray();
            for (var element : boxes) {
                var a = element.getAsJsonArray();
                if (a.size()!=6) throw new IllegalArgumentException("Invalid region box");
                int[] lo = new int[3], hi = new int[3];
                for (int i=0;i<3;i++) {
                    int p=a.get(i).getAsInt(), q=a.get(i+3).getAsInt();
                    lo[i]=Math.min(p,q); hi[i]=Math.addExact(Math.max(p,q),1);
                }
                g.regions.add(new Region(meta,new Box(new Vec3i(lo[0],lo[1],lo[2]),new Vec3i(hi[0],hi[1],hi[2]))));
            }
        }
        return g;
    }
    public static String regionsJson(Geometry g,String name) {
        return regionsJson(g,name,new Vec3i(0,0,0));
    }
    static String regionsJson(Geometry g,String name,Vec3i origin) {
        JsonObject root = new JsonObject();
        root.addProperty("version",1); root.addProperty("name",name);
        Map<JsonObject,JsonArray> grouped = new LinkedHashMap<>();
        for (Region r : g.regions) {
            Vec3i lo=r.box().min().sub(origin), hi=r.box().maxExclusive().sub(origin).sub(ONE);
            grouped.computeIfAbsent(r.metadata(),ignored -> new JsonArray()).add(AssemblyGraph.JSON.toJsonTree(
                    new int[]{lo.x(),lo.y(),lo.z(),hi.x(),hi.y(),hi.z()}));
        }
        JsonArray regions = new JsonArray();
        grouped.forEach((meta,boxes) -> { JsonObject r=meta.deepCopy(); r.add("boxes",boxes); regions.add(r); });
        root.add("regions",regions);
        return root.toString();
    }
    public static Schematic toSchematic(Geometry g, String name, String author) throws IOException {
        return toSchematic(g, name, author, false);
    }

    /** Single-pass schematic builder using precomputed origin/bounds with cooperative cancellation. */
    static Schematic toSchematic(
            Geometry g,
            String name,
            String author,
            Vec3i origin,
            Box bounds,
            java.util.function.BooleanSupplier cancelled) throws IOException {
        if (g.blocks.isEmpty()) throw new IOException("Output contains no blocks");
        if (bounds.volume() <= 0 || bounds.volume() > 16_000_000) throw new IOException("Output bounds exceed schematic capacity");
        Vec3i sz = bounds.size();
        BlockPaletteGrid.Builder builder = BlockPaletteGrid.builder(sz.x(), sz.y(), sz.z());
        List<CompoundTag> bes = new ArrayList<>();
        int visited = 0;
        for (var entry : g.blocks.entrySet()) {
            if ((visited++ & 4095) == 0 && cancelled != null && cancelled.getAsBoolean()) {
                throw new java.util.concurrent.CancellationException("Schematic build cancelled");
            }
            Vec3i p = entry.getKey().sub(origin);
            Cell cell = entry.getValue();
            builder.set(p.x(), p.y(), p.z(), cell.state());
            if (cell.blockEntity() instanceof CompoundTag tag) {
                CompoundTag copy = tag.copy();
                copy.putInt("x", p.x());
                copy.putInt("y", p.y());
                copy.putInt("z", p.z());
                bes.add(copy);
            }
        }
        long now = System.currentTimeMillis();
        SchematicRegion region = new SchematicRegion("Output", 0, 0, 0, builder.build(), bes, List.of());
        return new Schematic(name, author, "", now, now, sz.x(), sz.y(), sz.z(), Map.of("Output", region), 0, 0, 0);
    }

    // Scene instances supply their own translation. File exports must retain the graph origin.
    private static Schematic toSchematic(Geometry g, String name, String author, boolean preserveOrigin) throws IOException {
        if (g.blocks.isEmpty()) throw new IOException("Output contains no blocks");
        Box box = Box.ofSize(Vec3i.ZERO);
        for (Vec3i p : g.blocks.keySet()) box = box.union(new Box(p, p.add(ONE)));
        if (box.volume() <= 0 || box.volume() > 16_000_000) throw new IOException("Output bounds exceed schematic capacity");
        Vec3i sz = box.size();
        BlockPaletteGrid.Builder builder = BlockPaletteGrid.builder(sz.x(), sz.y(), sz.z());
        List<CompoundTag> bes = new ArrayList<>();
        for (var entry : g.blocks.entrySet()) {
            Vec3i p = entry.getKey().sub(box.min());
            Cell cell = entry.getValue();
            builder.set(p.x(), p.y(), p.z(), cell.state());
            if (cell.blockEntity() instanceof CompoundTag tag) {
                CompoundTag copy = tag.copy();
                copy.putInt("x", p.x());
                copy.putInt("y", p.y());
                copy.putInt("z", p.z());
                bes.add(copy);
            }
        }
        long now = System.currentTimeMillis();
        Vec3i origin = preserveOrigin ? box.min() : Vec3i.ZERO;
        SchematicRegion region = new SchematicRegion("Output", 0, 0, 0, builder.build(), bes, List.of());
        return new Schematic(name, author, "", now, now, sz.x(), sz.y(), sz.z(), Map.of("Output", region), origin.x(), origin.y(), origin.z());
    }

    public static void bake(Geometry g, Path file) throws IOException {
        SceneOutput.requirePlaceable(g);
        String name = file.getFileName().toString().replaceFirst("\\.litematic$", "");
        Schematic schematic = toSchematic(g, name, Compat.playerName(), true);
        SchematicIo.writeLitematic(schematic, file);
        SchematicCache.shared().invalidate(file);
    }
    public static String manifestJson(Geometry g, String name) {
        return ManifestExport.toJson(g, name);
    }
    public static String manifestJson(Geometry g, String name, AssemblyGraph graph) {
        return ManifestExport.toJson(g, name, graph);
    }
    public static void writeManifest(Geometry g, Path file, String name) throws IOException {
        ManifestExport.writeManifest(file, g, name, null);
    }
    public static void writeManifest(Geometry g, Path file, String name, AssemblyGraph graph) throws IOException {
        ManifestExport.writeManifest(file, g, name, graph);
    }
    private static BlockPos pos(Vec3i p) { return new BlockPos(p.x(),p.y(),p.z()); }
}
