package de.alintras.rarelog;

import com.google.gson.*;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.*;
import org.bukkit.block.Chest;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.block.DoubleChest;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.enchantment.EnchantItemEvent;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public class RareLog extends JavaPlugin implements Listener {
    private JsonArray events = new JsonArray();
    private File statsFile;
    private YamlConfiguration stats; // Casts seit letztem Hit pro Spieler
    private final Set<String> checkedChests = new HashSet<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getConfig().addDefault("output", "plugins/RareLog/mc-rare.json");
        getConfig().addDefault("keep", 50);
        getConfig().addDefault("broadcast", true);
        getConfig().addDefault("effects.enabled", true);
        getConfig().addDefault("effects.sound", true);
        getConfig().addDefault("effects.fireworks", true);
        getConfig().options().copyDefaults(true);
        saveConfig();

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
    public void onDisable() {
        saveStats();
    }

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
        log(p.getName(), p.getLocation(), 2, text("caught "), item(it), with(p.getItemInHand()),
                text(" after " + casts + (casts == 1 ? " catch" : " catches")));
    }

    // ---- Verzaubern ----
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEnchant(EnchantItemEvent e) {
        boolean book = e.getItem().getType() == Material.BOOK;
        boolean high = false;
        for (int lvl : e.getEnchantsToAdd().values()) if (lvl >= 4) high = true;
        if (!book && !high) return;
        ItemStack result = e.getItem().clone();
        if (book) result.setType(Material.ENCHANTED_BOOK);
        log(e.getEnchanter().getName(), e.getEnchanter().getLocation(), 1,
                text("enchanted "), item(result, e.getEnchantsToAdd()));
    }

    // ---- Seltener Kisten-Loot ----
    /*
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChestOpen(InventoryOpenEvent e) {
        if (!(e.getPlayer() instanceof Player)) return;
        Inventory inv = e.getInventory();
        InventoryHolder holder = inv.getHolder();
        Location chestLoc = null;

        if (holder instanceof Chest) {
            chestLoc = ((Chest) holder).getLocation();
        } else if (holder instanceof DoubleChest) {
            chestLoc = ((DoubleChest) holder).getLocation();
        }
        if (chestLoc == null || chestLoc.getWorld() == null) return;

        String locKey = chestLoc.getWorld().getName() + ":" + chestLoc.getBlockX() + ":" + chestLoc.getBlockY() + ":" + chestLoc.getBlockZ();
        if (!checkedChests.add(locKey)) return;

        Player p = (Player) e.getPlayer();
        List<ItemStack> rareLoot = new ArrayList<>();
        int tier = 1;

        for (ItemStack it : inv.getContents()) {
            if (it == null || it.getType() == Material.AIR) continue;
            Material m = it.getType();
            boolean isNotchApple = m == Material.GOLDEN_APPLE && it.getDurability() == 1;
            boolean isEnchantedBook = m == Material.ENCHANTED_BOOK;
            boolean isTreasure = m == Material.SADDLE || m == Material.NAME_TAG
                    || m.name().endsWith("_BARDING") || m == Material.DIAMOND || m == Material.EMERALD;
            boolean isEnchantedGear = !enchants(it).isEmpty();

            if (isNotchApple || isEnchantedBook || isTreasure || isEnchantedGear) {
                rareLoot.add(it.clone());
                if (isNotchApple || isEnchantedBook) tier = Math.max(tier, 2);
            }
        }

        if (rareLoot.isEmpty()) return;

        // Bis zu 2 Highlight-Items direkt anzeigen, weitere im Text erwähnen
        ItemStack first = rareLoot.get(0);
        if (rareLoot.size() == 1) {
            log(p.getName(), chestLoc, tier, text("found "), item(first), text(" in a chest"));
        } else {
            ItemStack second = rareLoot.get(1);
            int extra = rareLoot.size() - 2;
            if (extra > 0) {
                log(p.getName(), chestLoc, tier, text("found "), item(first), text(", "), item(second),
                        text(" and " + extra + " more rare item" + (extra == 1 ? "" : "s") + " in a chest"));
            } else {
                log(p.getName(), chestLoc, tier, text("found "), item(first), text(" and "), item(second),
                        text(" in a chest"));
            }
        }
    }
    */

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
            log(k.getName(), k.getLocation(), 3, text("slew the " + mob), with(k.getItemInHand()));
        }

        for (ItemStack it : e.getDrops()) {
            Material m = it.getType();
            if (m.isRecord()) {
                if (k == null) {
                    log(an(mob), dead.getLocation(), 2, text("dropped "), item(it));
                } else {
                    log(k.getName(), k.getLocation(), 2, text("got "), item(it),
                            text(" from " + an(mob)), with(k.getItemInHand()));
                }
            } else if (k != null && (m == Material.SKULL_ITEM || !enchants(it).isEmpty())) {
                int dropTier = (m == Material.SKULL_ITEM && it.getDurability() == 1) ? 2 : 1;
                log(k.getName(), k.getLocation(), dropTier, text("got "), item(it),
                        text(" from " + an(mob)), with(k.getItemInHand()));
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPvp(PlayerDeathEvent e) {
        Player dead = e.getEntity(), k = dead.getKiller();
        if (k == null || k.equals(dead)) return;
        log(k.getName(), null, 0, text("took down " + dead.getName()), with(k.getItemInHand()));
    }

    // ----  Spawner zerstört ----
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (e.getBlock().getType() != Material.MOB_SPAWNER) return;
        CreatureSpawner s = (CreatureSpawner) e.getBlock().getState();
        log(e.getPlayer().getName(), e.getPlayer().getLocation(), 1,
                text("cracked " + an(pretty(s.getSpawnedType().name()) + " spawner")),
                with(e.getPlayer().getItemInHand()));
    }

    // ---- Seltene Mobs (Spawn) ----
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMobSpawn(CreatureSpawnEvent e) {
        // Nur natuerliche / Spawner-Spawns, keine Befehle oder Eier
        CreatureSpawnEvent.SpawnReason r = e.getSpawnReason();
        if (r == CreatureSpawnEvent.SpawnReason.SPAWNER_EGG
                || r == CreatureSpawnEvent.SpawnReason.CUSTOM) {
            return;
        }

LivingEntity ent = e.getEntity();
        Location loc = ent.getLocation();
        String who = nearestPlayer(loc, 96, "someone");

        // 1. Pinkes Schaf
        if (ent instanceof Sheep && ((Sheep) ent).getColor() == DyeColor.PINK) {
            log(who, loc, 2, text("spotted a "), new Part("pink sheep", ChatColor.LIGHT_PURPLE));
            return;
        }

        // 2. Skelettpferd / Zombiepferd
        if (ent instanceof Horse) {
            Horse.Variant v = ((Horse) ent).getVariant();
            if (v == Horse.Variant.SKELETON_HORSE || v == Horse.Variant.UNDEAD_HORSE) {
                String name = v == Horse.Variant.SKELETON_HORSE ? "skeleton horse" : "zombie horse";
                log(who, loc, 2, text("discovered " + an(name)));
                return;
            }
        }

        // 3. Chicken Jockey
        if (ent instanceof Zombie && ((Zombie) ent).isBaby() && ent.getVehicle() instanceof Chicken) {
            log(who, loc, 2, text("found a "), new Part("chicken jockey", ChatColor.YELLOW));
            return;
        }

        // 4. Spider Jockey
        if (ent instanceof Skeleton && ent.getVehicle() instanceof Spider) {
            log(who, loc, 1, text("found a "), new Part("spider jockey", ChatColor.AQUA));
            return;
        }

        // 5. Mob mit full Diamant-Rüstung
        EntityEquipment eq = ent.getEquipment();
        if (eq != null) {
            boolean fullDiamond = isType(eq.getHelmet(), Material.DIAMOND_HELMET)
                    && isType(eq.getChestplate(), Material.DIAMOND_CHESTPLATE)
                    && isType(eq.getLeggings(), Material.DIAMOND_LEGGINGS)
                    && isType(eq.getBoots(), Material.DIAMOND_BOOTS);
            if (fullDiamond) {
                String mob = pretty(ent.getType().name());
                log(who, loc, 3, text("encountered a "),
                        new Part(mob + " in full diamond armor", ChatColor.AQUA));
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCreeperPower(CreeperPowerEvent e) {
        if (e.getCause() == CreeperPowerEvent.PowerCause.LIGHTNING) {
            Location loc = e.getEntity().getLocation();
            String who = nearestPlayer(loc, 96, "lightning");
            if (who.equals("lightning")) {
                log("lightning", loc, 2, text("created a "), new Part("charged creeper", ChatColor.AQUA));
            } else {
                log(who, loc, 2, text("witnessed a "), new Part("charged creeper", ChatColor.AQUA));
            }
        }
    }

    private static boolean isType(ItemStack it, Material m) {
        return it != null && it.getType() == m;
    }

/** Findet den nächstgelegenen Spieler in derselben Welt innerhalb von maxDist Blöcken */
    private static String nearestPlayer(Location loc, double maxDist, String fallback) {
        if (loc == null || loc.getWorld() == null) return fallback;
        double maxSq = maxDist * maxDist;
        double bestSq = maxSq;
        Player best = null;
        for (Player p : loc.getWorld().getPlayers()) {
            double dSq = p.getLocation().distanceSquared(loc);
            if (dSq <= bestSq) {
                bestSq = dSq;
                best = p;
            }
        }
        return best != null ? best.getName() : fallback;
    }

    // ---- Achievements ----
    @SuppressWarnings("deprecation")
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onAchievement(PlayerAchievementAwardedEvent e) {
        Player p = e.getPlayer();
        Achievement a = e.getAchievement();
        if (p.hasAchievement(a) || (a.hasParent() && !p.hasAchievement(a.getParent()))) return;
        String title = TITLES.get(a.name());
        if (title == null) title = titleCase(a.name());
        Part part = new Part("[" + title + "]", ChatColor.GREEN);
        part.hover.add(new Part(title, ChatColor.GREEN));
        String desc = DESCRIPTIONS.get(a.name());
        if (desc != null) part.hover.add(new Part(desc, ChatColor.GRAY));
        log(p.getName(), p.getLocation(), BIG_ACHIEVEMENTS.contains(a.name()) ? 2 : 1, text("earned "), part);
    }

    private static final Set<String> BIG_ACHIEVEMENTS = new HashSet<>(Arrays.asList(
            "GET_DIAMONDS", "NETHER_PORTAL", "END_PORTAL", "THE_END", "SPAWN_WITHER", "KILL_WITHER",
            "FULL_BEACON", "EXPLORE_ALL_BIOMES", "OVERPOWERED", "OVERKILL"));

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
        if (s == null || s.isEmpty()) return s;
        if (s.endsWith("boots") || s.endsWith("leggings")) return s;
        return ("aeiou".indexOf(Character.toLowerCase(s.charAt(0))) >= 0 ? "an " : "a ") + s;
    }

    private static final String[] DISCS = {"blocks", "chirp", "far", "mall", "mellohi", "stal", "strad", "ward", "11", "wait"};
    private static final String[] SKULLS = {"Skeleton Skull", "Wither Skeleton Skull", "Zombie Head", "Head", "Creeper Head"};
    private static final String[] ROMAN = {"0", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"};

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
        if (m == Material.GOLDEN_APPLE && it.getDurability() == 1) return "Enchanted Golden Apple";
        return titleCase(m.name()).replaceFirst("^Wood ", "Wooden ").replaceFirst("^Gold ", "Golden ");
    }

    private static class Part {
        final String text;
        final ChatColor color;
        boolean italic;
        boolean tool;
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
        boolean notch = m == Material.GOLDEN_APPLE && it.getDurability() == 1;
        ChatColor color = notch ? ChatColor.GOLD
                : m.isRecord() ? ChatColor.AQUA
                : m == Material.ENCHANTED_BOOK ? ChatColor.YELLOW
                : !ench.isEmpty() ? ChatColor.AQUA : ChatColor.WHITE;

        String label = it.getAmount() > 1 ? "[" + name + " x" + it.getAmount() + "]" : "[" + name + "]";
        Part part = new Part(label, color);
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
    private void log(String who, Location at, int tier, Part... message) {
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
        celebrate(at, tier);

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

    // ---- Effekte: Tier 1 = Sound, Tier 2 = Sound + 1-2 Raketen, Tier 3 = Boss-Show ----
    private static final Color[] COLORS = {
            Color.YELLOW, Color.ORANGE, Color.AQUA, Color.LIME, Color.FUCHSIA, Color.RED, Color.WHITE
    };

    private void celebrate(Location at, int tier) {
        if (tier <= 0 || !getConfig().getBoolean("effects.enabled", true)) return;
        ThreadLocalRandom rng = ThreadLocalRandom.current();

        if (getConfig().getBoolean("effects.sound", true)) {
            for (Player pl : Bukkit.getOnlinePlayers()) {
                if (tier == 1) {
                    pl.playSound(pl.getLocation(), Sound.NOTE_PLING, 0.7f, 1.3f + rng.nextFloat() * 0.25f);
                } else if (tier == 2) {
                    pl.playSound(pl.getLocation(), Sound.LEVEL_UP, 0.65f, 1.1f);
                } else {
                    pl.playSound(pl.getLocation(), Sound.ENDERDRAGON_GROWL, 0.55f, 1.15f);
                    pl.playSound(pl.getLocation(), Sound.AMBIENCE_THUNDER, 0.45f, 1.0f);
                }
            }
        }

        if (tier < 2 || at == null || at.getWorld() == null || !getConfig().getBoolean("effects.fireworks", true)) return;
        final Location base = at.clone().add(0.5, 0.6, 0.5);
        final boolean big = tier >= 3;
        int shots = big ? 5 : (rng.nextBoolean() ? 2 : 1);
        for (int i = 0; i < shots; i++) {
            final boolean largeBurst = big || i == 1;
            getServer().getScheduler().runTaskLater(this, () -> launch(base, largeBurst), i * 14L);
        }
    }

    private void launch(Location base, boolean largeBurst) {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        Location l = base.clone().add(r.nextDouble(-1.2, 1.2), 0.2, r.nextDouble(-1.2, 1.2));
        Firework fw = base.getWorld().spawn(l, Firework.class);
        fw.setMetadata("rarelog", new FixedMetadataValue(this, true));
        fw.setVelocity(new Vector(r.nextDouble(-0.04, 0.04), 0.42, r.nextDouble(-0.04, 0.04)));
        FireworkMeta fm = fw.getFireworkMeta();
        fm.addEffect(FireworkEffect.builder()
                .with(largeBurst ? FireworkEffect.Type.BALL_LARGE : FireworkEffect.Type.STAR)
                .withColor(COLORS[r.nextInt(COLORS.length)], COLORS[r.nextInt(COLORS.length)])
                .withFade(Color.WHITE).trail(true).flicker(true).build());
        fm.setPower(largeBurst ? 2 : 1);
        fw.setFireworkMeta(fm);
    }

    @EventHandler(ignoreCancelled = true)
    public void onFireworkDamage(EntityDamageByEntityEvent e) {
        if (e.getDamager() instanceof Firework && e.getDamager().hasMetadata("rarelog")) e.setCancelled(true);
    }

    private void saveStats() {
        try {
            stats.save(statsFile);
        } catch (IOException ex) {
            getLogger().warning(ex.toString());
        }
    }
}
