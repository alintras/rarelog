package de.alintras.rarelog;

import com.google.gson.*;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.*;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.enchantment.EnchantItemEvent;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.text.SimpleDateFormat;
import java.util.*;

public class RareLog extends JavaPlugin implements Listener {
    private JsonArray events = new JsonArray();
    private File statsFile;
    private YamlConfiguration stats; // Casts seit letztem Schatz pro Spieler

    @Override
    public void onEnable() {
        saveDefaultConfig();
        statsFile = new File(getDataFolder(), "stats.yml");
        stats = YamlConfiguration.loadConfiguration(statsFile);
        File out = new File(getConfig().getString("output"));
        if (out.exists()) {
            try (Reader r = new InputStreamReader(new FileInputStream(out), StandardCharsets.UTF_8)) {
                events = new JsonParser().parse(r).getAsJsonObject().getAsJsonArray("events");
            } catch (Exception e) {
                getLogger().warning("alte mc-rare.json unlesbar: " + e.getMessage());
            }
        }
        getServer().getPluginManager().registerEvents(this, this);
    }

    @Override
    public void onDisable() { saveStats(); }

    // ---- Angeln ----
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFish(PlayerFishEvent e) {
        if (e.getState() != PlayerFishEvent.State.CAUGHT_FISH || !(e.getCaught() instanceof Item)) return;
        Player p = e.getPlayer();
        String key = p.getUniqueId().toString();
        int casts = stats.getInt(key) + 1;
        ItemStack it = ((Item) e.getCaught()).getItemStack();
        Material m = it.getType();
        boolean rare = m == Material.ENCHANTED_BOOK || m == Material.NAME_TAG || m == Material.SADDLE
                || ((m == Material.BOW || m == Material.FISHING_ROD) && !enchants(it).isEmpty());
        stats.set(key, rare ? 0 : casts);
        if (!rare) return;
        saveStats();
        log(p.getName(), text("caught "), item(it), with(p.getItemInHand()),
                text(" after " + casts + (casts == 1 ? " catch" : " catches")));
    }

    // ---- Verzaubern ----
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEnchant(EnchantItemEvent e) {
        boolean book = e.getItem().getType() == Material.BOOK;
        boolean high = false;
        for (int lvl : e.getEnchantsToAdd().values()) if (lvl >= 4) high = true;
        if (!book && !high) return;
        // Item hat die Enchants im Event noch nicht: Kopie fuer den Tooltip bauen
        ItemStack result = e.getItem().clone();
        if (book) result.setType(Material.ENCHANTED_BOOK);
        log(e.getEnchanter().getName(), text("enchanted "), item(result, e.getEnchantsToAdd()));
    }

    // ---- Kills & Drops ----
    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(EntityDeathEvent e) {
        LivingEntity dead = e.getEntity();
        if (dead instanceof Player) return;
        Player k = dead.getKiller();
        String mob = pretty(dead.getType().name());
        boolean elder = dead instanceof Guardian && ((Guardian) dead).isElder();
        if (elder) mob = "elder guardian";
        if (k != null && (elder || dead instanceof Wither || dead instanceof EnderDragon)) {
            log(k.getName(), text("slew the " + mob), with(k.getItemInHand()));
        }
        for (ItemStack it : e.getDrops()) {
            Material m = it.getType();
            if (m.isRecord()) {
                // Creeper wird vom Skelett erschossen -> kein Spieler-Killer
                if (k == null) log(an(mob), text("dropped "), item(it));
                else log(k.getName(), text("got "), item(it), text(" from " + an(mob)), with(k.getItemInHand()));
            } else if (k != null && (m == Material.SKULL_ITEM || !enchants(it).isEmpty())) {
                log(k.getName(), text("got "), item(it), text(" from " + an(mob)), with(k.getItemInHand()));
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPvp(PlayerDeathEvent e) {
        Player dead = e.getEntity(), k = dead.getKiller();
        if (k == null || k.equals(dead)) return;
        log(k.getName(), text("took down " + dead.getName()), with(k.getItemInHand()));
    }

    // ---- "Strukturen": Spawner geknackt ----
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (e.getBlock().getType() != Material.MOB_SPAWNER) return;
        CreatureSpawner s = (CreatureSpawner) e.getBlock().getState();
        log(e.getPlayer().getName(), text("cracked " + an(pretty(s.getSpawnedType().name()) + " spawner")),
                with(e.getPlayer().getItemInHand()));
    }

    // ---- Achievements ----
    @SuppressWarnings("deprecation")
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onAchievement(PlayerAchievementAwardedEvent e) {
        Player p = e.getPlayer();
        Achievement a = e.getAchievement();
        // 1.8 feuert das Event teils mehrfach bzw. ohne erfuellten Vorgaenger
        if (p.hasAchievement(a) || (a.hasParent() && !p.hasAchievement(a.getParent()))) return;
        String title = TITLES.get(a.name());
        if (title == null) title = titleCase(a.name());
        Part part = new Part("[" + title + "]", ChatColor.GREEN);
        part.hover.add(new Part(title, ChatColor.GREEN));
        String desc = DESCRIPTIONS.get(a.name());
        if (desc != null) part.hover.add(new Part(desc, ChatColor.GRAY));
        log(p.getName(), text("earned "), part);
    }

    private static final Map<String, String> TITLES = new HashMap<>();
    static {
        String[] t = ("OPEN_INVENTORY=Taking Inventory;MINE_WOOD=Getting Wood;BUILD_WORKBENCH=Benchmarking;"
            + "BUILD_PICKAXE=Time to Mine!;BUILD_FURNACE=Hot Topic;ACQUIRE_IRON=Acquire Hardware;BUILD_HOE=Time to Farm!;"
            + "MAKE_BREAD=Bake Bread;BAKE_CAKE=The Lie;BUILD_BETTER_PICKAXE=Getting an Upgrade;COOK_FISH=Delicious Fish;"
            + "ON_A_RAIL=On A Rail;BUILD_SWORD=Time to Strike!;KILL_ENEMY=Monster Hunter;KILL_COW=Cow Tipper;FLY_PIG=When Pigs Fly;"
            + "SNIPE_SKELETON=Sniper Duel;GET_DIAMONDS=DIAMONDS!;NETHER_PORTAL=We Need to Go Deeper;GHAST_RETURN=Return to Sender;"
            + "GET_BLAZE_ROD=Into Fire;BREW_POTION=Local Brewery;END_PORTAL=The End?;THE_END=The End.;ENCHANTMENTS=Enchanter;"
            + "OVERKILL=Overkill;BOOKCASE=Librarian;EXPLORE_ALL_BIOMES=Adventuring Time;SPAWN_WITHER=The Beginning?;"
            + "KILL_WITHER=The Beginning.;FULL_BEACON=Beaconator;BREED_COW=Repopulation;DIAMONDS_TO_YOU=Diamonds to you!;"
            + "OVERPOWERED=Overpowered").split(";");
        for (String s : t) { String[] kv = s.split("=", 2); TITLES.put(kv[0], kv[1]); }
    }

    private static final Map<String, String> DESCRIPTIONS = new HashMap<>();
    static {
        DESCRIPTIONS.put("OPEN_INVENTORY", "Press 'E' to open your inventory");
        DESCRIPTIONS.put("MINE_WOOD", "Attack a tree until a block of wood pops out");
        DESCRIPTIONS.put("BUILD_WORKBENCH", "Craft a workbench with four blocks of planks");
        DESCRIPTIONS.put("BUILD_PICKAXE", "Use planks and sticks to make a pickaxe");
        DESCRIPTIONS.put("BUILD_FURNACE", "Construct a furnace out of eight stone blocks");
        DESCRIPTIONS.put("ACQUIRE_IRON", "Smelt an iron ingot");
        DESCRIPTIONS.put("BUILD_HOE", "Use planks and sticks to make a hoe");
        DESCRIPTIONS.put("MAKE_BREAD", "Turn wheat into bread");
        DESCRIPTIONS.put("BAKE_CAKE", "Wheat, sugar, milk and eggs!");
        DESCRIPTIONS.put("BUILD_BETTER_PICKAXE", "Construct a better pickaxe");
        DESCRIPTIONS.put("COOK_FISH", "Catch and cook fish!");
        DESCRIPTIONS.put("ON_A_RAIL", "Travel by minecart at least 1 km from where you started");
        DESCRIPTIONS.put("BUILD_SWORD", "Use planks and sticks to make a sword");
        DESCRIPTIONS.put("KILL_ENEMY", "Attack and destroy a monster");
        DESCRIPTIONS.put("KILL_COW", "Harvest some leather");
        DESCRIPTIONS.put("FLY_PIG", "Fly a pig off a cliff");
        DESCRIPTIONS.put("SNIPE_SKELETON", "Kill a skeleton with an arrow from more than 50 meters");
        DESCRIPTIONS.put("GET_DIAMONDS", "Acquire diamonds with your iron tools");
        DESCRIPTIONS.put("NETHER_PORTAL", "Build a portal to the Nether");
        DESCRIPTIONS.put("GHAST_RETURN", "Destroy a Ghast with a fireball");
        DESCRIPTIONS.put("GET_BLAZE_ROD", "Relieve a Blaze of its rod");
        DESCRIPTIONS.put("BREW_POTION", "Brew a potion");
        DESCRIPTIONS.put("END_PORTAL", "Locate the End");
        DESCRIPTIONS.put("THE_END", "Defeat the Ender Dragon");
        DESCRIPTIONS.put("ENCHANTMENTS", "Construct an Enchantment table");
        DESCRIPTIONS.put("OVERKILL", "Deal nine hearts of damage in a single hit");
        DESCRIPTIONS.put("BOOKCASE", "Build some bookshelves to improve your enchantment table");
        DESCRIPTIONS.put("EXPLORE_ALL_BIOMES", "Discover all biomes");
        DESCRIPTIONS.put("SPAWN_WITHER", "Spawn the Wither");
        DESCRIPTIONS.put("KILL_WITHER", "Kill the Wither");
        DESCRIPTIONS.put("FULL_BEACON", "Create a full beacon");
        DESCRIPTIONS.put("BREED_COW", "Breed two cows with wheat");
        DESCRIPTIONS.put("DIAMONDS_TO_YOU", "Throw diamonds at another player");
        DESCRIPTIONS.put("OVERPOWERED", "Build a Notch apple");
    }

    // ---- Text ----
    private static Map<Enchantment, Integer> enchants(ItemStack it) {
        ItemMeta meta = it.getItemMeta();
        if (meta instanceof EnchantmentStorageMeta) return ((EnchantmentStorageMeta) meta).getStoredEnchants();
        return it.getEnchantments();
    }

    private static String enchantName(String n) {
        switch (n) {
            case "PROTECTION_ENVIRONMENTAL": return "protection";
            case "PROTECTION_FIRE": return "fire protection";
            case "PROTECTION_FALL": return "feather falling";
            case "PROTECTION_EXPLOSIONS": return "blast protection";
            case "PROTECTION_PROJECTILE": return "projectile protection";
            case "OXYGEN": return "respiration";
            case "WATER_WORKER": return "aqua affinity";
            case "DAMAGE_ALL": return "sharpness";
            case "DAMAGE_UNDEAD": return "smite";
            case "DAMAGE_ARTHROPODS": return "bane of arthropods";
            case "LOOT_BONUS_MOBS": return "looting";
            case "DIG_SPEED": return "efficiency";
            case "DURABILITY": return "unbreaking";
            case "LOOT_BONUS_BLOCKS": return "fortune";
            case "ARROW_DAMAGE": return "power";
            case "ARROW_KNOCKBACK": return "punch";
            case "ARROW_FIRE": return "flame";
            case "ARROW_INFINITE": return "infinity";
            case "LUCK": return "luck of the sea";
            default: return pretty(n);
        }
    }

    private static String an(String s) {
        if (s.endsWith("boots") || s.endsWith("leggings")) return s;
        return ("aeiou".indexOf(s.charAt(0)) >= 0 ? "an " : "a ") + s;
    }

    private static final String[] DISCS = {"blocks", "chirp", "far", "mall", "mellohi", "stal", "strad", "ward", "11", "wait"};
    private static final String[] SKULLS = {"Skeleton Skull", "Wither Skeleton Skull", "Zombie Head", "Head", "Creeper Head"};
    private static final String[] ROMAN = {"0", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"};

    private static String pretty(Material m) { return pretty(m.name()); }
    private static String pretty(String s) { return s.toLowerCase(Locale.ROOT).replace('_', ' '); }

    private static String titleCase(String s) {
        StringBuilder sb = new StringBuilder();
        for (String w : pretty(s).split(" ")) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return sb.toString();
    }

    private static String baseName(ItemStack it) {
        Material m = it.getType();
        if (m.isRecord()) return "Music Disc";
        if (m == Material.SKULL_ITEM) return SKULLS[Math.max(0, Math.min(it.getDurability(), 4))];
        return titleCase(m.name()).replaceFirst("^Wood ", "Wooden ").replaceFirst("^Gold ", "Golden ");
    }

    /** Ein Stueck Nachricht: Text, Farbe, optional Tooltip-Zeilen. */
    private static class Part {
        final String text;
        final ChatColor color;
        boolean italic;
        boolean tool; // " with " davor setzen
        final List<Part> hover = new ArrayList<>();
        Part(String text, ChatColor color) { this.text = text; this.color = color; }
    }

    private static Part text(String s) { return new Part(s, ChatColor.GRAY); }

    private static Part item(ItemStack it) { return item(it, enchants(it)); }

    private static Part item(ItemStack it, Map<Enchantment, Integer> ench) {
        ItemMeta meta = it.getItemMeta();
        boolean named = meta != null && meta.hasDisplayName();
        String name = named ? ChatColor.stripColor(meta.getDisplayName()) : baseName(it);
        Material m = it.getType();
        ChatColor color = m.isRecord() ? ChatColor.AQUA
                : m == Material.ENCHANTED_BOOK ? ChatColor.YELLOW
                : !ench.isEmpty() ? ChatColor.AQUA : ChatColor.WHITE;

        Part part = new Part("[" + name + "]", color);
        part.italic = named;
        Part title = new Part(name, color);
        title.italic = named;
        part.hover.add(title);
        if (m.isRecord()) {
            String n = m.name();
            String disc = n.equals("GOLD_RECORD") ? "13" : n.equals("GREEN_RECORD") ? "cat"
                    : DISCS[Integer.parseInt(n.substring("RECORD_".length())) - 3];
            part.hover.add(new Part("C418 - " + disc, ChatColor.GRAY));
        }
        for (Map.Entry<Enchantment, Integer> en : ench.entrySet()) {
            int lvl = en.getValue();
            String line = titleCase(enchantName(en.getKey().getName()));
            if (en.getKey().getMaxLevel() > 1) line += " " + (lvl >= 0 && lvl <= 10 ? ROMAN[lvl] : String.valueOf(lvl));
            part.hover.add(new Part(line, ChatColor.GRAY));
        }
        if (meta != null && meta.hasLore()) {
            for (String l : meta.getLore()) {
                Part lore = new Part(ChatColor.stripColor(l), ChatColor.DARK_PURPLE);
                lore.italic = true;
                part.hover.add(lore);
            }
        }
        return part;
    }

    /** " with [Name]" fuer benannte Werkzeuge, sonst null. */
    private static Part with(ItemStack tool) {
        if (tool == null || !tool.hasItemMeta() || !tool.getItemMeta().hasDisplayName()) return null;
        Part part = item(tool);
        part.tool = true;
        return part;
    }

    private static TextComponent component(Part p) {
        TextComponent c = new TextComponent(p.text);
        c.setColor(net.md_5.bungee.api.ChatColor.getByChar(p.color.getChar()));
        c.setItalic(p.italic);
        if (!p.hover.isEmpty()) {
            List<BaseComponent> lines = new ArrayList<>();
            for (Part line : p.hover) {
                if (!lines.isEmpty()) lines.add(new TextComponent("\n"));
                lines.add(component(line));
            }
            c.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, lines.toArray(new BaseComponent[0])));
        }
        return c;
    }

    private static JsonObject json(Part p) {
        JsonObject o = new JsonObject();
        o.addProperty("t", p.text);
        o.addProperty("c", p.color.name());
        if (p.italic) o.addProperty("i", true);
        if (!p.hover.isEmpty()) {
            JsonArray h = new JsonArray();
            for (Part line : p.hover) h.add(json(line));
            o.add("h", h);
        }
        return o;
    }

    // ---- Ausgabe ----
    private void log(String who, Part... message) {
        List<Part> parts = new ArrayList<>();
        for (Part p : message) {
            if (p == null) continue;
            if (p.tool) parts.add(text(" with "));
            parts.add(p);
        }
        StringBuilder plain = new StringBuilder();
        JsonArray partsJson = new JsonArray();
        for (Part p : parts) {
            plain.append(p.text);
            partsJson.add(json(p));
        }

        Date now = new Date();
        JsonObject o = new JsonObject();
        o.addProperty("ts", now.getTime());
        o.addProperty("time", new SimpleDateFormat("HH:mm").format(now));
        o.addProperty("type", "rare");
        o.addProperty("player", who);
        o.addProperty("text", plain.toString());
        o.add("parts", partsJson);
        events.add(o);
        Calendar midnight = Calendar.getInstance();
        midnight.set(Calendar.HOUR_OF_DAY, 0);
        midnight.set(Calendar.MINUTE, 0);
        midnight.set(Calendar.SECOND, 0);
        midnight.set(Calendar.MILLISECOND, 0);

        JsonArray trimmed = new JsonArray();
        for (int i = Math.max(0, events.size() - getConfig().getInt("keep", 50)); i < events.size(); i++) {
            if (events.get(i).getAsJsonObject().get("ts").getAsLong() >= midnight.getTimeInMillis()) {
                trimmed.add(events.get(i));
            }
        }
        events = trimmed;

        if (getConfig().getBoolean("broadcast", true)) {
            List<BaseComponent> line = new ArrayList<>();
            line.add(component(new Part("* ", ChatColor.GOLD)));
            line.add(component(new Part(who + " ", ChatColor.WHITE)));
            for (Part p : parts) line.add(component(p));
            BaseComponent[] msg = line.toArray(new BaseComponent[0]);
            for (Player pl : Bukkit.getOnlinePlayers()) pl.spigot().sendMessage(msg);
            getLogger().info(who + " " + plain);
        }

        JsonObject root = new JsonObject();
        root.add("events", events);
        Path out = Paths.get(getConfig().getString("output")).toAbsolutePath();
        Path tmp = Paths.get(out + ".tmp");
        try {
            Files.createDirectories(out.getParent());
            Files.write(tmp, root.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            getLogger().warning("konnte " + out + " nicht schreiben: " + ex);
        }
    }

    private void saveStats() {
        try { stats.save(statsFile); }
        catch (IOException ex) { getLogger().warning(ex.toString()); }
    }
}
