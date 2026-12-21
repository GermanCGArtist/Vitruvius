package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.view.Ui;
import imgui.ImGui;
import imgui.ImGuiListClipper;
import imgui.flag.ImGuiCond;
import imgui.type.ImString;
import net.minecraft.core.registries.BuiltInRegistries;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** Registry-backed picker for the Block node's editable state. */
final class BlockBrowser {
    static final String BUTTON_LABEL = "Browse…";

    private enum Category {
        ALL("All"), BUILDING("Building"), WOOD("Wood"), GLASS("Glass and panes"),
        NATURAL("Natural"), DECORATION("Decoration"), REDSTONE("Redstone"), OTHER("Other");

        final String label;
        Category(String label) { this.label = label; }
    }

    private record Entry(String id, String name, String searchable, Category category) {}

    private final BlockModelIcon icons = new BlockModelIcon();
    private final ImString search = new ImString(128);
    private Category category = Category.ALL;
    private List<Entry> catalog = List.of();
    private List<Entry> matches = List.of();

    void draw(String state, Consumer<String> choose) {
        String popup = "Block browser";
        if (ImGui.button(BUTTON_LABEL)) {
            catalog = BuiltInRegistries.BLOCK.stream().filter(block -> !block.defaultBlockState().isAir())
                    .map(block -> {
                        var key = BuiltInRegistries.BLOCK.getKey(block);
                        String name = block.getName().getString();
                        return new Entry(key.toString(),name,
                                (key + " " + name).toLowerCase(Locale.ROOT),category(key.getPath()));
                    })
                    .sorted(Comparator.comparing(Entry::name,String.CASE_INSENSITIVE_ORDER).thenComparing(Entry::id))
                    .toList();
            filter();
            ImGui.openPopup(popup);
        }
        Ui.tooltip("Browse Minecraft blocks.");
        float scale = Ui.s();
        var viewport = ImGui.getMainViewport();
        ImGui.setNextWindowSize(Math.min(440 * scale, viewport.getSizeX() * .94f),
                Math.min(440 * scale, viewport.getSizeY() * .9f), ImGuiCond.Appearing);
        if (!ImGui.beginPopup(popup)) return;
        if (ImGui.isWindowAppearing()) ImGui.setKeyboardFocusHere();
        boolean refilter = ImGui.inputTextWithHint("##block-search","Search blocks by name or ID",search);
        if (ImGui.beginCombo("Category",category.label)) {
            for (Category option : Category.values()) {
                if (ImGui.selectable(option.label,option == category)) {
                    category = option;
                    refilter = true;
                }
            }
            ImGui.endCombo();
        }
        if (refilter) filter();

        String selected = state.split("\\[",2)[0].strip();
        if (!selected.contains(":")) selected = "minecraft:" + selected;
        ImGui.beginChild("##block-results",0,0,true);
        if (refilter) ImGui.setScrollY(0);
        if (matches.isEmpty()) ImGui.textDisabled("No blocks match your search.");
        float rowHeight = Math.max(34 * scale, ImGui.getTextLineHeight() + 6 * scale);
        ImGuiListClipper clipper = new ImGuiListClipper();
        clipper.begin(matches.size(),rowHeight+ImGui.getStyle().getItemSpacingY());
        while (clipper.step()) {
            for (int i=clipper.getDisplayStart();i<clipper.getDisplayEnd();i++) {
                Entry entry = matches.get(i);
                float x = ImGui.getCursorScreenPosX(), y = ImGui.getCursorScreenPosY();
                if (ImGui.selectable("##"+entry.id(),entry.id().equals(selected),0,0,rowHeight)) {
                    choose.accept(entry.id());
                    ImGui.closeCurrentPopup();
                }
                var draw = ImGui.getWindowDrawList();
                icons.draw(draw,entry.id(),x+3,y+3,rowHeight-6);
                draw.addText(x+rowHeight+6,y+(rowHeight-ImGui.getTextLineHeight())/2,
                        ImGui.getColorU32(imgui.flag.ImGuiCol.Text),entry.name());
                if (ImGui.isItemHovered()) ImGui.setTooltip(entry.name()+"\n"+entry.id());
            }
        }
        clipper.destroy();
        ImGui.endChild();
        ImGui.endPopup();
    }

    private void filter() {
        String[] words = search.get().strip().toLowerCase(Locale.ROOT).split("\\s+");
        matches = catalog.stream()
                .filter(entry -> category == Category.ALL || category == entry.category())
                .filter(entry -> Arrays.stream(words).allMatch(entry.searchable()::contains))
                .toList();
    }

    private static Category category(String id) {
        if (id.contains("glass") || id.equals("iron_bars")) return Category.GLASS;
        if (id.matches(".*(redstone|piston|repeater|comparator|observer|dispenser|dropper|hopper|lever|button|pressure_plate|copper_bulb).*"))
            return Category.REDSTONE;
        if (id.matches(".*(planks|wood|log|stem|hyphae|bamboo|fence|door|sign).*")) return Category.WOOD;
        if (id.matches(".*(bed|wool|carpet|banner|terracotta|candle|lantern|torch|head|skull|bookshelf|pot|chest).*"))
            return Category.DECORATION;
        if (id.matches(".*(leaves|sapling|flower|grass|moss|dirt|sand|gravel|ore|coral|mushroom|vine|ice|snow).*"))
            return Category.NATURAL;
        if (id.matches(".*(stone|brick|concrete|slab|stairs|wall|quartz|prismarine|copper|deepslate|basalt|tuff).*"))
            return Category.BUILDING;
        return Category.OTHER;
    }
}
