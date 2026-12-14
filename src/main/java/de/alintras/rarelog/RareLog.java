package de.alintras.rarelog;

import com.google.gson.*;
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
        log(p.getName(), "caught " + describe(it) + with(p.getItemInHand()) + " after " + casts + (casts == 1 ? " catch" : " catches"));
    }

    // ---- Verzaubern ----
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEnchant(EnchantItemEvent e) {
        boolean book = e.getItem().getType() == Material.BOOK;
        boolean high = false;
        for (int lvl : e.getEnchantsToAdd().values()) if (lvl >= 4) high = true;
        if (!book && !high) return;
        String what = an(pretty(e.getItem().getType()));
        String name = e.getItem().hasItemMeta() && e.getItem().getItemMeta().hasDisplayName()
                ? " \"" + ChatColor.stripColor(e.getItem().getItemMeta().getDisplayName()) + "\"" : "";
        log(e.getEnchanter().getName(), "enchanted " + what + name + " (" + list(e.getEnchantsToAdd()) + ")");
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
            log(k.getName(), "slew the " + mob + with(k.getItemInHand()));
        }
        for (ItemStack it : e.getDrops()) {
            Material m = it.getType();
            if (m.isRecord()) {
                // Creeper wird vom Skelett erschossen -> kein Spieler-Killer
                log(k != null ? k.getName() : an(mob), (k != null ? "got " : "dropped ") + disc(m)
                        + (k != null ? " from " + an(mob) + with(k.getItemInHand()) : ""));
            } else if (k != null && (m == Material.SKULL_ITEM || !enchants(it).isEmpty())) {
                String what = m == Material.SKULL_ITEM
                        ? (it.getDurability() == 1 ? "a wither skull" : "a mob head")
                        : describe(it);
                log(k.getName(), "got " + what + " from " + an(mob) + with(k.getItemInHand()));
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPvp(PlayerDeathEvent e) {
        Player dead = e.getEntity(), k = dead.getKiller();
        if (k == null || k.equals(dead)) return;
        log(k.getName(), "took down " + dead.getName() + with(k.getItemInHand()));
    }

    // ---- "Strukturen": Spawner geknackt ----
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (e.getBlock().getType() != Material.MOB_SPAWNER) return;
        CreatureSpawner s = (CreatureSpawner) e.getBlock().getState();
        log(e.getPlayer().getName(), "cracked " + an(pretty(s.getSpawnedType().name()) + " spawner")
                + with(e.getPlayer().getItemInHand()));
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
        log(p.getName(), "earned [" + (title != null ? title : pretty(a.name())) + "]");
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

    // ---- Text ----
    private static Map<Enchantment, Integer> enchants(ItemStack it) {
        ItemMeta meta = it.getItemMeta();
        if (meta instanceof EnchantmentStorageMeta) return ((EnchantmentStorageMeta) meta).getStoredEnchants();
        return it.getEnchantments();
    }

    @SuppressWarnings("deprecation")
    private static String list(Map<Enchantment, Integer> map) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Enchantment, Integer> en : map.entrySet()) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(enchantName(en.getKey().getName()));
            if (en.getKey().getMaxLevel() > 1) sb.append(' ').append(en.getValue());
        }
        return sb.toString();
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

    private static String disc(Material m) {
        String n = m.name();
        if (n.equals("GOLD_RECORD")) return "music disc 13";
        if (n.equals("GREEN_RECORD")) return "music disc cat";
        String[] t = {"blocks", "chirp", "far", "mall", "mellohi", "stal", "strad", "ward", "11", "wait"};
        return "music disc " + t[Integer.parseInt(n.substring("RECORD_".length())) - 3];
    }

    private static String pretty(Material m) { return pretty(m.name()); }
    private static String pretty(String s) { return s.toLowerCase(Locale.ROOT).replace('_', ' '); }

    private static String describe(ItemStack it) {
        Map<Enchantment, Integer> en = enchants(it);
        String base = pretty(it.getType());
        return en.isEmpty() ? base : base + " (" + list(en) + ")";
    }

    private static String with(ItemStack tool) {
        if (tool == null || !tool.hasItemMeta() || !tool.getItemMeta().hasDisplayName()) return "";
        return " with \"" + ChatColor.stripColor(tool.getItemMeta().getDisplayName()) + "\"";
    }

    // ---- Ausgabe ----
    private void log(String who, String text) {
        Date now = new Date();
        JsonObject o = new JsonObject();
        o.addProperty("ts", now.getTime());
        o.addProperty("time", new SimpleDateFormat("HH:mm").format(now));
        o.addProperty("type", "rare");
        o.addProperty("player", who);
        o.addProperty("text", text);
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
            Bukkit.broadcastMessage(ChatColor.GOLD + "* " + who + " " + text);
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
