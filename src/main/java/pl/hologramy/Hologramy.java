package pl.hologramy;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.*;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.view.AnvilView;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.*;

public final class Hologramy extends JavaPlugin implements Listener {

    private static final int LINES = 5, PARTS = 8;

    record Part(NamedTextColor color, String text) {}

    private record Swatch(NamedTextColor color, Material icon, String label) {}
    private static final List<Swatch> SWATCHES = List.of(
            new Swatch(NamedTextColor.WHITE, Material.WHITE_WOOL, "Biały"),
            new Swatch(NamedTextColor.GRAY, Material.LIGHT_GRAY_WOOL, "Szary"),
            new Swatch(NamedTextColor.DARK_GRAY, Material.GRAY_WOOL, "Ciemnoszary"),
            new Swatch(NamedTextColor.BLACK, Material.BLACK_WOOL, "Czarny"),
            new Swatch(NamedTextColor.RED, Material.RED_WOOL, "Czerwony"),
            new Swatch(NamedTextColor.DARK_RED, Material.RED_CONCRETE, "Bordowy"),
            new Swatch(NamedTextColor.GOLD, Material.ORANGE_WOOL, "Złoty"),
            new Swatch(NamedTextColor.YELLOW, Material.YELLOW_WOOL, "Żółty"),
            new Swatch(NamedTextColor.GREEN, Material.LIME_WOOL, "Zielony"),
            new Swatch(NamedTextColor.DARK_GREEN, Material.GREEN_WOOL, "Ciemnozielony"),
            new Swatch(NamedTextColor.AQUA, Material.LIGHT_BLUE_WOOL, "Błękitny"),
            new Swatch(NamedTextColor.DARK_AQUA, Material.CYAN_WOOL, "Morski"),
            new Swatch(NamedTextColor.BLUE, Material.BLUE_WOOL, "Niebieski"),
            new Swatch(NamedTextColor.DARK_BLUE, Material.BLUE_CONCRETE, "Granatowy"),
            new Swatch(NamedTextColor.LIGHT_PURPLE, Material.PINK_WOOL, "Różowy"),
            new Swatch(NamedTextColor.DARK_PURPLE, Material.PURPLE_WOOL, "Fioletowy"));

    /** id = "świat;x;y;z" bloku, nad którym wisi hologram. */
    private static final class Editor implements InventoryHolder {
        final String id; Inventory inv;
        Editor(String id) { this.id = id; }
        @Override public Inventory getInventory() { return inv; }
    }
    private static final class Picker implements InventoryHolder {
        final String id, text; final int line, part; Inventory inv;
        Picker(String id, int line, int part, String text) { this.id = id; this.line = line; this.part = part; this.text = text; }
        @Override public Inventory getInventory() { return inv; }
    }
    private record Typing(String id, int line, int part, Inventory anvil) {}

    private final Map<String, List<List<Part>>> holograms = new HashMap<>();
    private final Map<String, TextDisplay> displays = new HashMap<>();
    private final Map<UUID, Typing> typing = new HashMap<>();

    @Override
    public void onEnable() {
        load();
        getServer().getPluginManager().registerEvents(this, this);
        holograms.keySet().forEach(this::spawn);
    }

    @Override
    public void onDisable() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            Typing t = typing.remove(p.getUniqueId());
            InventoryHolder h = p.getOpenInventory().getTopInventory().getHolder();
            if (t != null) t.anvil().clear();
            if (t != null || h instanceof Editor || h instanceof Picker) p.closeInventory();
        }
        displays.values().forEach(TextDisplay::remove);
        displays.clear();
    }

    // ---------- komendy ----------

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] args) {
        if (!(s instanceof Player p) || !p.hasPermission("hologramy.admin")) {
            s.sendMessage(text("&cTylko w grze i z uprawnieniami."));
            return true;
        }
        String sub = args.length == 1 ? args[0].toLowerCase(Locale.ROOT) : "";
        if (!sub.equals("hologram") && !sub.equals("usun")) {
            p.sendMessage(text("&cUżycie: /stworz hologram &7lub &c/stworz usun"));
            return true;
        }
        Block b = p.getTargetBlockExact(6);
        if (b == null) { p.sendMessage(text("&cPopatrz na blok (max 6 kratek).")); return true; }
        String id = b.getWorld().getName() + ";" + b.getX() + ";" + b.getY() + ";" + b.getZ();
        if (sub.equals("hologram")) open(p, id);
        else if (holograms.remove(id) != null) {
            changed(id);
            p.sendMessage(text("&aUsunięto hologram."));
        } else p.sendMessage(text("&cNad tym blokiem nie ma hologramu."));
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command cmd, String alias, String[] args) {
        if (args.length != 1) return List.of();
        return List.of("hologram", "usun").stream().filter(x -> x.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
    }

    // ---------- hologram ----------

    private static Component line(List<Part> parts) {
        TextComponent.Builder b = Component.text().decoration(TextDecoration.ITALIC, false);
        parts.forEach(p -> b.append(Component.text(p.text(), p.color())));
        return b.build();
    }

    private void spawn(String id) {
        TextDisplay old = displays.remove(id);
        if (old != null) old.remove();
        List<List<Part>> lines = holograms.get(id);
        if (lines == null) return;
        String[] a = id.split(";");
        World w = Bukkit.getWorld(a[0]);
        if (w == null) return;
        int x = Integer.parseInt(a[1]), y = Integer.parseInt(a[2]), z = Integer.parseInt(a[3]);
        if (!w.isChunkLoaded(x >> 4, z >> 4)) return;
        TextComponent.Builder all = Component.text();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) all.append(Component.newline());
            all.append(line(lines.get(i)));
        }
        displays.put(id, w.spawn(new Location(w, x + 0.5, y + 1.3, z + 0.5), TextDisplay.class, d -> {
            d.text(all.build());
            d.setBillboard(Display.Billboard.CENTER);
            d.setLineWidth(1000);
            d.setShadowed(true);
            d.setDefaultBackground(false);
            d.setBackgroundColor(Color.fromARGB(110, 8, 8, 14));
            d.setPersistent(false);
        }));
    }

    @EventHandler
    public void onChunk(ChunkLoadEvent e) {
        for (String id : holograms.keySet()) {
            String[] a = id.split(";");
            if (a[0].equals(e.getWorld().getName()) && Integer.parseInt(a[1]) >> 4 == e.getChunk().getX()
                    && Integer.parseInt(a[3]) >> 4 == e.getChunk().getZ()) spawn(id);
        }
    }

    // ---------- GUI ----------

    /** Ta sama ramka co w Skrzynkach (czcionka skrzynki:gui z paczki tekstur). */
    private static Component frame(String title) {
        Key font = Key.key("skrzynki", "gui");
        int width = title.length() * 6;
        return Component.text()
                .append(Component.text(space(-8) + (char) 0xE002, NamedTextColor.WHITE).font(font)) // niebieska
                .append(Component.text(space(88 - width / 2 - 177)).font(font))
                .append(Component.text(title, NamedTextColor.WHITE))
                .build();
    }

    private static String space(int pixels) {
        StringBuilder out = new StringBuilder();
        int left = -pixels;
        for (int bit = 7; bit >= 0; bit--)
            while (left >= 1 << bit) { out.append((char) (0xF800 + bit)); left -= 1 << bit; }
        return out.toString();
    }

    private void open(Player p, String id) {
        Editor ed = new Editor(id);
        ed.inv = Bukkit.createInventory(ed, 54, frame("Hologram"));
        List<List<Part>> lines = holograms.getOrDefault(id, List.of());
        for (int l = 0; l < LINES && l <= lines.size(); l++) {
            List<Part> line = l < lines.size() ? lines.get(l) : List.of();
            for (int i = 0; i < line.size(); i++) {
                Part part = line.get(i);
                ed.inv.setItem(l * 9 + i, icon(Material.PAPER, Component.text(part.text(), part.color()),
                        "&eLPM &7- zmień kolor", "&ePPM &7- zmień tekst", "&cShift + klik &7- usuń"));
            }
            if (line.size() < PARTS)
                ed.inv.setItem(l * 9 + line.size(), icon(Material.LIME_DYE,
                        text(line.isEmpty() ? "&aNowa linijka " + (l + 1) : "&aDopisz kawałek w tej linijce")));
        }
        ed.inv.setItem(45, icon(Material.BARRIER, text("&cUsuń hologram"), "&7Shift + klik"));
        ItemStack preview = icon(Material.NAME_TAG, text("&ePodgląd"));
        ItemMeta m = preview.getItemMeta();
        m.lore(lines.stream().map(Hologramy::line).toList());
        preview.setItemMeta(m);
        ed.inv.setItem(49, preview);
        ed.inv.setItem(53, icon(Material.EMERALD, text("&aGotowe"), "&7Hologram zapisuje się sam"));
        p.openInventory(ed.inv);
    }

    private static Component text(String s) {
        return LegacyComponentSerializer.legacyAmpersand().deserialize(s)
                .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    private static ItemStack icon(Material type, Component name, String... lore) {
        ItemStack item = new ItemStack(type);
        ItemMeta m = item.getItemMeta();
        m.displayName(name.decoration(TextDecoration.ITALIC, false));
        m.lore(Arrays.stream(lore).map(Hologramy::text).toList());
        item.setItemMeta(m);
        return item;
    }

    private void pickColor(Player p, String id, int line, int part, String text) {
        Picker pick = new Picker(id, line, part, text);
        pick.inv = Bukkit.createInventory(pick, 18, text("&8Wybierz kolor"));
        for (int i = 0; i < SWATCHES.size(); i++) {
            Swatch s = SWATCHES.get(i);
            pick.inv.setItem(i, icon(s.icon(), Component.text(text, s.color()), "&7" + s.label()));
        }
        p.openInventory(pick.inv);
    }

    private void type(Player p, String id, int line, int part, String current) {
        InventoryView view = p.openAnvil(null, true);
        if (view == null) return;
        Inventory anvil = view.getTopInventory();
        typing.put(p.getUniqueId(), new Typing(id, line, part, anvil));
        anvil.setItem(0, icon(Material.PAPER, Component.text(current)));
        p.sendMessage(text("&7Wpisz tekst i kliknij papier po prawej. Spacje też się liczą. Esc anuluje."));
    }

    private void later(Runnable r) { Bukkit.getScheduler().runTask(this, r); }

    @EventHandler
    public void onAnvil(PrepareAnvilEvent e) {
        Typing t = typing.get(e.getView().getPlayer().getUniqueId());
        if (t == null || !e.getInventory().equals(t.anvil())) return;
        e.setResult(icon(Material.PAPER, text("&aDalej: wybierz kolor")));
        if (e.getView() instanceof AnvilView view) view.setRepairCost(0);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;
        Inventory top = e.getView().getTopInventory();
        int slot = e.getRawSlot();
        Typing t = typing.get(p.getUniqueId());
        if (t != null && top.equals(t.anvil())) {
            e.setCancelled(true);
            if (slot != 2 || !(e.getView() instanceof AnvilView view)) return;
            String text = view.getRenameText();
            if (text == null || text.isBlank()) { p.sendMessage(text("&cWpisz jakiś tekst.")); return; }
            later(() -> pickColor(p, t.id(), t.line(), t.part(), text));
        } else if (top.getHolder() instanceof Picker pick) {
            e.setCancelled(true);
            if (slot < 0 || slot >= SWATCHES.size() ) return;
            List<List<Part>> lines = holograms.computeIfAbsent(pick.id, k -> new ArrayList<>());
            if (pick.line >= lines.size()) lines.add(new ArrayList<>());
            List<Part> line = lines.get(Math.min(pick.line, lines.size() - 1));
            Part part = new Part(SWATCHES.get(slot).color(), pick.text);
            if (pick.part < line.size()) line.set(pick.part, part);
            else if (line.size() < PARTS) line.add(part);
            changed(pick.id);
            later(() -> open(p, pick.id));
        } else if (top.getHolder() instanceof Editor ed) {
            e.setCancelled(true);
            if (slot == 53) { later(p::closeInventory); return; }
            if (slot == 45) {
                if (e.isShiftClick()) { holograms.remove(ed.id); changed(ed.id); later(p::closeInventory); }
                return;
            }
            if (slot < 0 || slot >= LINES * 9 || slot % 9 >= PARTS || e.getCurrentItem() == null) return;
            int l = slot / 9, i = slot % 9;
            List<List<Part>> lines = holograms.getOrDefault(ed.id, List.of());
            List<Part> line = l < lines.size() ? lines.get(l) : List.of();
            if (i >= line.size()) { later(() -> type(p, ed.id, l, i, "tekst")); return; }
            Part part = line.get(i);
            if (e.isShiftClick()) {
                line.remove(i);
                if (line.isEmpty()) lines.remove(l);
                if (lines.isEmpty()) holograms.remove(ed.id);
                changed(ed.id);
                later(() -> open(p, ed.id));
            } else if (e.isRightClick()) later(() -> type(p, ed.id, l, i, part.text()));
            else if (e.isLeftClick()) later(() -> pickColor(p, ed.id, l, i, part.text()));
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        InventoryHolder h = e.getView().getTopInventory().getHolder();
        Typing t = typing.get(e.getWhoClicked().getUniqueId());
        if (h instanceof Editor || h instanceof Picker || (t != null && e.getView().getTopInventory().equals(t.anvil())))
            e.setCancelled(true);
    }

    @EventHandler
    public void onClose(InventoryCloseEvent e) {
        Typing t = typing.get(e.getPlayer().getUniqueId());
        if (t == null || !e.getInventory().equals(t.anvil())) return;
        t.anvil().clear(); // papier nie może wrócić do gracza
        typing.remove(e.getPlayer().getUniqueId());
    }

    // ---------- dane ----------

    private void changed(String id) {
        save();
        spawn(id);
    }

    private void load() {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(new File(getDataFolder(), "data.yml"));
        ConfigurationSection cs = y.getConfigurationSection("holograms");
        if (cs == null) return;
        for (String n : cs.getKeys(false)) {
            String id = cs.getString(n + ".block");
            List<List<Part>> lines = new ArrayList<>();
            for (Object raw : cs.getList(n + ".lines", List.of())) {
                if (!(raw instanceof List<?> parts)) continue;
                List<Part> line = new ArrayList<>();
                for (Object o : parts) {
                    String[] s = o.toString().split("\\|", 2);
                    NamedTextColor color = NamedTextColor.NAMES.value(s[0]);
                    if (s.length == 2 && color != null) line.add(new Part(color, s[1]));
                }
                if (!line.isEmpty()) lines.add(line);
            }
            if (id != null && !lines.isEmpty()) holograms.put(id, lines);
        }
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        int n = 0;
        for (var entry : holograms.entrySet()) {
            y.set("holograms." + n + ".block", entry.getKey()); // nazwa świata może mieć kropkę
            y.set("holograms." + n + ".lines", entry.getValue().stream()
                    .map(line -> line.stream().map(p -> NamedTextColor.NAMES.key(p.color()) + "|" + p.text()).toList())
                    .toList());
            n++;
        }
        try { y.save(new File(getDataFolder(), "data.yml")); }
        catch (IOException e) { getLogger().severe("Nie można zapisać data.yml: " + e.getMessage()); }
    }
}
