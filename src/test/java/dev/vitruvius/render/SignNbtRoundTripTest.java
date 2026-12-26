package dev.vitruvius.render;

import com.mojang.serialization.DataResult;
import dev.vitruvius.editor.core.Mirror;
import dev.vitruvius.editor.core.Rot;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.SignTextData;
import dev.vitruvius.scene.LivePlacement;
import dev.vitruvius.scene.LiveScene;
import dev.vitruvius.schematic.BlockPaletteGrid;
import dev.vitruvius.schematic.LitematicCodec;
import dev.vitruvius.schematic.Schematic;
import dev.vitruvius.schematic.SchematicRegion;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.entity.SignText;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SignNbtRoundTripTest {

    @Test
    void signTextDataToTagParsesWithMc263SignTextCodec() {
        CompoundTag tag = SignTextData.toTag(false, "LEVEL 1\nSTORAGE\nA - D\nREADY", "white", true);
        CompoundTag front = tag.getCompound("front_text").orElseThrow();

        DataResult<SignText> parsed = SignText.CODEC.parse(NbtOps.INSTANCE, front);
        assertTrue(parsed.isSuccess(), () -> "SignText.CODEC rejected front_text: " + parsed.error().map(DataResult.Error::message).orElse("unknown"));
        SignText st = parsed.getOrThrow();
        assertEquals(DyeColor.WHITE, st.getColor());
        assertTrue(st.hasGlowingText());
        assertEquals("LEVEL 1", st.getMessages(false).get(0).getString());
        assertEquals("STORAGE", st.getMessages(false).get(1).getString());
        assertEquals("A - D", st.getMessages(false).get(2).getString());
        assertEquals("READY", st.getMessages(false).get(3).getString());

        CompoundTag back = tag.getCompound("back_text").orElseThrow();
        DataResult<SignText> backParsed = SignText.CODEC.parse(NbtOps.INSTANCE, back);
        assertTrue(backParsed.isSuccess(), () -> "SignText.CODEC rejected back_text: " + backParsed.error().map(DataResult.Error::message).orElse("unknown"));
        assertFalse(backParsed.getOrThrow().hasGlowingText());
        assertEquals(DyeColor.BLACK, backParsed.getOrThrow().getColor());
    }

    @Test
    void hangingSignRoundTripsThroughLitematicCodecAndLiveScene() throws Exception {
        CompoundTag signBe = SignTextData.toTag(true, "BRIDGE\nNORTH", "cyan", false);
        signBe.putInt("x", 1);
        signBe.putInt("y", 2);
        signBe.putInt("z", 1);

        BlockPaletteGrid.Builder builder = BlockPaletteGrid.builder(3, 3, 3);
        builder.set(1, 2, 1, "minecraft:spruce_wall_sign[facing=north,waterlogged=false]");
        SchematicRegion reg = new SchematicRegion("Main", 0, 0, 0, builder.build(), List.of(signBe), List.of());
        Schematic src = new Schematic("SignTest", "tester", "", 0, 0, 3, 3, 3, Map.of("Main", reg));

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        LitematicCodec.write(src, baos);
        Schematic loaded = LitematicCodec.read(new ByteArrayInputStream(baos.toByteArray()));

        LiveScene scene = new LiveScene();
        // Place rotated CW_90 + mirrored FRONT_BACK to verify transformed sign normal extraction
        Transform tr = new Transform(new Vec3i(10, 64, 20), Rot.CW_90, Mirror.NONE);
        scene.putPlacement(new LivePlacement("p1", "sign-test", null, loaded, tr, true, true, 0, null, List.of(), Set.of()));

        Vec3i expectedWorld = tr.apply(new Vec3i(1, 2, 1));
        int sx = expectedWorld.x() >> 4;
        int sy = expectedWorld.y() >> 4;
        int sz = expectedWorld.z() >> 4;
        assertEquals(Set.of(scene.placement("p1").ownerId()), scene.ownerIdsInSection(sx, sy, sz));

        List<LiveScene.SectionSign> signs = scene.signLabelsInSection(sx, sy, sz);
        assertEquals(1, signs.size());
        SignTextData.Label label = signs.get(0).label();
        assertEquals(expectedWorld, label.pos());
        // facing=north rotated CW_90 becomes facing=east -> normal = (1, 0, 0)
        assertEquals(1.0, label.normal().x(), 1e-6);
        assertEquals(0.0, label.normal().z(), 1e-6);
        assertEquals("BRIDGE", label.lines()[0]);
        assertEquals("NORTH", label.lines()[1]);
    }
}
