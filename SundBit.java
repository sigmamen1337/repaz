package ru.sundbit;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.CustomModelData;
import io.papermc.paper.datacomponent.item.ItemLore;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Registry;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

public final class SundBit extends JavaPlugin implements Listener, TabExecutor {

    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();
    private static final double VIEW_DISTANCE_SQ = 64.0 * 64.0;

    private final Map<String, Cosmetic> cosmetics = new LinkedHashMap<>();
    private final Map<String, ItemStack> virtualItems = new HashMap<>();
    private final Map<UUID, String> equipped = new HashMap<>();
    private final Map<UUID, ItemDisplay> displays = new HashMap<>();
    private final List<BukkitTask> tasks = new ArrayList<>();

    private NamespacedKey equippedKey;
    private Material baseItem = Material.PAPER;
    private boolean overlayMode = true;
    private String showSelf = "bedrock";
    private boolean hideWhenRealHelmet;
    private boolean particlesEnabled;
    private int checkInterval = 5;
    private int particleInterval = 10;
    private int particleCount = 2;
    private int removeSlot = 22;

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void onEnable() {
        saveDefaultConfig();
        equippedKey = new NamespacedKey(this, "equipped");
        getServer().getPluginManager().registerEvents(this, this);
        if (getCommand("sundbit") != null) {
            getCommand("sundbit").setExecutor(this);
            getCommand("sundbit").setTabCompleter(this);
        }
        loadConfigValues();
        for (Player p : Bukkit.getOnlinePlayers()) {
            loadPlayer(p);
        }
        startTasks();
    }

    @Override
    public void onDisable() {
        stopTasks();
        for (Player p : Bukkit.getOnlinePlayers()) {
            removeDisplay(p);
            if (overlayMode && equipped.containsKey(p.getUniqueId())) {
                restoreHead(p);
            }
        }
        equipped.clear();
    }

    private void reloadAll() {
        stopTasks();
        for (Player p : Bukkit.getOnlinePlayers()) {
            removeDisplay(p);
            if (overlayMode && equipped.containsKey(p.getUniqueId())) {
                restoreHead(p);
            }
        }
        reloadConfig();
        loadConfigValues();
        for (Player p : Bukkit.getOnlinePlayers()) {
            loadPlayer(p);
        }
        startTasks();
    }

    private void loadConfigValues() {
        FileConfiguration c = getConfig();
        Material m = Material.matchMaterial(c.getString("base-item", "PAPER"));
        baseItem = m != null ? m : Material.PAPER;
        overlayMode = !"display".equalsIgnoreCase(c.getString("mode", "overlay"));
        showSelf = c.getString("overlay.show-self", "bedrock").toLowerCase(Locale.ROOT);
        hideWhenRealHelmet = c.getBoolean("overlay.hide-when-real-helmet", false);
        checkInterval = Math.max(1, c.getInt("check-interval-ticks", 5));
        particlesEnabled = c.getBoolean("particles.enabled", true);
        particleInterval = Math.max(1, c.getInt("particles.interval-ticks", 10));
        particleCount = Math.max(1, c.getInt("particles.count", 2));
        removeSlot = c.getInt("menu.remove-slot", 22);

        cosmetics.clear();
        virtualItems.clear();
        ConfigurationSection sec = c.getConfigurationSection("cosmetics");
        int auto = 0;
        if (sec != null) {
            for (String id : sec.getKeys(false)) {
                ConfigurationSection s = sec.getConfigurationSection(id);
                if (s == null) {
                    continue;
                }
                Particle particle = null;
                String pn = s.getString("particle", "");
                if (!pn.isBlank()) {
                    particle = Registry.PARTICLE_TYPE.get(NamespacedKey.minecraft(pn.trim().toLowerCase(Locale.ROOT)));
                    if (particle == null) {
                        getLogger().warning("Неизвестная частица '" + pn + "' у косметики " + id);
                    }
                }
                Cosmetic cs = new Cosmetic(id, s.getString("name", id), s.getInt("model"),
                        s.getString("permission", ""), particle, s.getInt("slot", auto), s.getStringList("lore"));
                auto++;
                cosmetics.put(id, cs);
                virtualItems.put(id, buildItem(cs));
            }
        }
        getLogger().info("Загружено косметики: " + cosmetics.size() + " (режим " + (overlayMode ? "overlay" : "display") + ")");
    }

    private void startTasks() {
        tasks.add(Bukkit.getScheduler().runTaskTimer(this, this::tick, 20L, checkInterval));
        if (particlesEnabled) {
            tasks.add(Bukkit.getScheduler().runTaskTimer(this, this::particleTick, 20L, particleInterval));
        }
    }

    private void stopTasks() {
        for (BukkitTask t : tasks) {
            t.cancel();
        }
        tasks.clear();
    }

    // ------------------------------------------------------------------ helpers

    private Component comp(String legacy) {
        return LEGACY.deserialize(legacy == null ? "" : legacy);
    }

    private void send(CommandSender to, String key, String name) {
        String prefix = getConfig().getString("messages.prefix", "");
        String text = getConfig().getString("messages." + key, key);
        if (name != null) {
            text = text.replace("%name%", name);
        }
        to.sendMessage(comp(prefix + text));
    }

    private boolean hasAccess(Player p, Cosmetic c) {
        return c.permission().isBlank() || p.hasPermission(c.permission());
    }

    private boolean isBedrock(Player p) {
        // UUID игроков Bedrock через Floodgate начинаются с нулей
        return p.getUniqueId().getMostSignificantBits() == 0L;
    }

    private boolean canSeeOwn(Player p) {
        return switch (showSelf) {
            case "all" -> true;
            case "none" -> false;
            default -> isBedrock(p);
        };
    }

    private ItemStack buildItem(Cosmetic c) {
        ItemStack item = ItemStack.of(baseItem);
        item.setData(DataComponentTypes.CUSTOM_MODEL_DATA,
                CustomModelData.customModelData().addFloat((float) c.model()).build());
        return item;
    }

    private ItemStack menuItem(Cosmetic c, Player p) {
        ItemStack item = buildItem(c);
        item.setData(DataComponentTypes.CUSTOM_NAME, comp(c.name()).decoration(TextDecoration.ITALIC, false));
        List<Component> lore = new ArrayList<>();
        for (String line : c.lore()) {
            lore.add(comp(line).decoration(TextDecoration.ITALIC, false));
        }
        item.setData(DataComponentTypes.LORE, ItemLore.lore().addLines(lore).build());
        if (c.id().equals(equipped.get(p.getUniqueId()))) {
            item.setData(DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, true);
        }
        return item;
    }

    // ------------------------------------------------------------------ equip / unequip

    private void loadPlayer(Player p) {
        String id = p.getPersistentDataContainer().get(equippedKey, PersistentDataType.STRING);
        if (id != null && cosmetics.containsKey(id)) {
            equipped.put(p.getUniqueId(), id);
        } else {
            equipped.remove(p.getUniqueId());
        }
    }

    private void equip(Player p, Cosmetic c) {
        equipped.put(p.getUniqueId(), c.id());
        p.getPersistentDataContainer().set(equippedKey, PersistentDataType.STRING, c.id());
        if (overlayMode) {
            refreshOverlay(p);
        } else {
            ensureDisplay(p);
        }
        send(p, "equipped", c.name());
    }

    private void unequip(Player p, boolean message) {
        boolean had = equipped.remove(p.getUniqueId()) != null;
        p.getPersistentDataContainer().remove(equippedKey);
        removeDisplay(p);
        if (overlayMode) {
            restoreHead(p);
        }
        if (message && had) {
            send(p, "removed", null);
        }
    }

    // ------------------------------------------------------------------ overlay (виртуальный шлем)

    private boolean canView(Player viewer, Player owner) {
        if (viewer.equals(owner)) {
            return canSeeOwn(viewer);
        }
        return viewer.getWorld().equals(owner.getWorld())
                && viewer.getLocation().distanceSquared(owner.getLocation()) <= VIEW_DISTANCE_SQ;
    }

    private void refreshOverlay(Player owner) {
        Cosmetic c = cosmetics.get(equipped.get(owner.getUniqueId()));
        if (c == null) {
            return;
        }
        if (hideWhenRealHelmet && owner.getInventory().getHelmet() != null) {
            return;
        }
        ItemStack virtual = virtualItems.get(c.id());
        for (Player viewer : owner.getWorld().getPlayers()) {
            if (canView(viewer, owner)) {
                viewer.sendEquipmentChange(owner, EquipmentSlot.HEAD, virtual);
            }
        }
    }

    private void restoreHead(Player owner) {
        ItemStack real = owner.getInventory().getHelmet();
        ItemStack shown = real != null ? real : ItemStack.of(Material.AIR);
        for (Player viewer : owner.getWorld().getPlayers()) {
            if (viewer.equals(owner) || canView(viewer, owner)) {
                viewer.sendEquipmentChange(owner, EquipmentSlot.HEAD, shown);
            }
        }
    }

    // ------------------------------------------------------------------ display (сущность на голове, только Java)

    private void ensureDisplay(Player owner) {
        ItemDisplay d = displays.get(owner.getUniqueId());
        if (d != null && d.isValid() && owner.getPassengers().contains(d)) {
            return;
        }
        removeDisplay(owner);
        Cosmetic c = cosmetics.get(equipped.get(owner.getUniqueId()));
        if (c == null) {
            return;
        }
        FileConfiguration cfg = getConfig();
        float scale = (float) cfg.getDouble("display.scale", 0.586);
        float offsetY = (float) cfg.getDouble("display.offset-y", -0.16);
        boolean turn = cfg.getBoolean("display.turn-180", true);
        Display.Billboard billboard;
        try {
            billboard = Display.Billboard.valueOf(cfg.getString("display.billboard", "VERTICAL").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            billboard = Display.Billboard.VERTICAL;
        }
        final Display.Billboard bb = billboard;
        ItemStack item = virtualItems.get(c.id());
        ItemDisplay display = owner.getWorld().spawn(owner.getLocation(), ItemDisplay.class, e -> {
            e.setItemStack(item);
            e.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.HEAD);
            e.setBillboard(bb);
            Quaternionf rot = new Quaternionf();
            if (turn) {
                rot.rotateY((float) Math.PI);
            }
            e.setTransformation(new Transformation(new Vector3f(0f, offsetY, 0f), rot,
                    new Vector3f(scale, scale, scale), new Quaternionf()));
            e.setPersistent(false);
        });
        owner.addPassenger(display);
        if (!showSelf.equals("all")) {
            owner.hideEntity(this, display);
        }
        displays.put(owner.getUniqueId(), display);
    }

    private void removeDisplay(Player owner) {
        ItemDisplay d = displays.remove(owner.getUniqueId());
        if (d != null && d.isValid()) {
            d.remove();
        }
    }

    // ------------------------------------------------------------------ tasks

    private void tick() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            String id = equipped.get(p.getUniqueId());
            if (id == null) {
                continue;
            }
            if (!cosmetics.containsKey(id)) {
                unequip(p, false);
                continue;
            }
            if (overlayMode) {
                refreshOverlay(p);
            } else {
                ensureDisplay(p);
            }
        }
    }

    private void particleTick() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            Cosmetic c = cosmetics.get(equipped.get(p.getUniqueId()));
            if (c == null || c.particle() == null || p.getGameMode() == GameMode.SPECTATOR) {
                continue;
            }
            Location loc = p.getEyeLocation().add(0, 0.5, 0);
            p.getWorld().spawnParticle(c.particle(), loc, particleCount, 0.3, 0.1, 0.3, 0.01);
        }
    }

    // ------------------------------------------------------------------ menu

    private void openMenu(Player p) {
        CosmeticMenu holder = new CosmeticMenu();
        Inventory inv = Bukkit.createInventory(holder, 27, comp(getConfig().getString("menu.title", "&bКосметика")));
        holder.setInventory(inv);
        fillMenu(inv, p);
        p.openInventory(inv);
    }

    private void fillMenu(Inventory inv, Player p) {
        inv.clear();
        for (Cosmetic c : cosmetics.values()) {
            if (c.slot() >= 0 && c.slot() < inv.getSize()) {
                inv.setItem(c.slot(), menuItem(c, p));
            }
        }
        if (removeSlot >= 0 && removeSlot < inv.getSize()) {
            ItemStack barrier = ItemStack.of(Material.BARRIER);
            barrier.setData(DataComponentTypes.CUSTOM_NAME,
                    comp(getConfig().getString("menu.remove-name", "&cСнять косметику")).decoration(TextDecoration.ITALIC, false));
            inv.setItem(removeSlot, barrier);
        }
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (!(top.getHolder() instanceof CosmeticMenu)) {
            return;
        }
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p) || e.getClickedInventory() != top) {
            return;
        }
        int slot = e.getSlot();
        if (slot == removeSlot) {
            unequip(p, true);
            fillMenu(top, p);
            return;
        }
        for (Cosmetic c : cosmetics.values()) {
            if (c.slot() != slot) {
                continue;
            }
            if (!hasAccess(p, c)) {
                send(p, "no-access", c.name());
                return;
            }
            if (c.id().equals(equipped.get(p.getUniqueId()))) {
                unequip(p, true);
            } else {
                equip(p, c);
            }
            fillMenu(top, p);
            return;
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof CosmeticMenu) {
            e.setCancelled(true);
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        loadPlayer(e.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        removeDisplay(e.getPlayer());
        equipped.remove(e.getPlayer().getUniqueId());
    }

    // ------------------------------------------------------------------ commands

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (a.length == 0) {
            if (!(s instanceof Player p)) {
                send(s, "players-only", null);
                return true;
            }
            if (!p.hasPermission("sundbit.use")) {
                send(s, "no-permission", null);
                return true;
            }
            openMenu(p);
            return true;
        }
        switch (a[0].toLowerCase(Locale.ROOT)) {
            case "list" -> {
                List<String> names = new ArrayList<>();
                for (Cosmetic c : cosmetics.values()) {
                    if (!(s instanceof Player p) || hasAccess(p, c)) {
                        names.add(c.id());
                    }
                }
                s.sendMessage(comp("&b❄ &7Косметика: &f" + String.join("&7, &f", names)));
            }
            case "equip" -> {
                if (a.length < 2) {
                    s.sendMessage(comp("&7/" + label + " equip <id> [игрок]"));
                    return true;
                }
                Cosmetic c = cosmetics.get(a[1]);
                if (c == null) {
                    send(s, "unknown-cosmetic", null);
                    return true;
                }
                Player target;
                if (a.length >= 3) {
                    if (!s.hasPermission("sundbit.admin")) {
                        send(s, "no-permission", null);
                        return true;
                    }
                    target = Bukkit.getPlayerExact(a[2]);
                    if (target == null) {
                        send(s, "player-not-found", null);
                        return true;
                    }
                } else {
                    if (!(s instanceof Player self)) {
                        send(s, "players-only", null);
                        return true;
                    }
                    if (!self.hasPermission("sundbit.use")) {
                        send(s, "no-permission", null);
                        return true;
                    }
                    if (!hasAccess(self, c)) {
                        send(s, "no-access", c.name());
                        return true;
                    }
                    target = self;
                }
                equip(target, c);
            }
            case "remove" -> {
                Player target;
                if (a.length >= 2) {
                    if (!s.hasPermission("sundbit.admin")) {
                        send(s, "no-permission", null);
                        return true;
                    }
                    target = Bukkit.getPlayerExact(a[1]);
                    if (target == null) {
                        send(s, "player-not-found", null);
                        return true;
                    }
                } else {
                    if (!(s instanceof Player self)) {
                        send(s, "players-only", null);
                        return true;
                    }
                    target = self;
                }
                unequip(target, true);
            }
            case "reload" -> {
                if (!s.hasPermission("sundbit.admin")) {
                    send(s, "no-permission", null);
                    return true;
                }
                reloadAll();
                send(s, "reloaded", null);
            }
            default -> {
                if (s instanceof Player p && p.hasPermission("sundbit.use")) {
                    openMenu(p);
                } else {
                    send(s, "no-permission", null);
                }
            }
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command cmd, String alias, String[] a) {
        List<String> out = new ArrayList<>();
        if (a.length == 1) {
            out.add("list");
            out.add("equip");
            out.add("remove");
            if (s.hasPermission("sundbit.admin")) {
                out.add("reload");
            }
        } else if (a.length == 2 && a[0].equalsIgnoreCase("equip")) {
            out.addAll(cosmetics.keySet());
        } else if ((a.length == 3 && a[0].equalsIgnoreCase("equip"))
                || (a.length == 2 && a[0].equalsIgnoreCase("remove"))) {
            if (s.hasPermission("sundbit.admin")) {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    out.add(p.getName());
                }
            }
        }
        String last = a[a.length - 1].toLowerCase(Locale.ROOT);
        out.removeIf(x -> !x.toLowerCase(Locale.ROOT).startsWith(last));
        return out;
    }
}
