package de.alintras.quicksell;

import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.*;

public class QuickSell extends JavaPlugin implements Listener {

    private Economy econ;
    private final Map<String, Double> worthMap = new HashMap<>();
    private final List<AuctionListing> listings = new ArrayList<>();
    private final Set<UUID> confirmedSells = new HashSet<>();
    private final Map<UUID, PendingConfirm> pendingConfirms = new HashMap<>();

    private boolean sellRenamed = false;
    private boolean sellEnchanted = false;
    private int maxAuctions = 27;
    private String guiTitle = "§8Sell Items";
    private String confirmTitle = "§8Confirm Sell";
    private String marketTitle = "§8Auction Market";
    private int guiSize = 27;
    private File auctionsFile;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        if (!setupEconomy()) {
            getLogger().severe("Vault Economy nicht gefunden! QuickSell wird deaktiviert.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        loadSettings();
        loadWorth();
        loadAuctions();
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("QuickSell v1.1 aktiviert (" + worthMap.size() + " Preise, " + listings.size() + " Auktionen).");
    }

    @Override
    public void onDisable() {
        saveAuctions();
        for (PendingConfirm pending : pendingConfirms.values()) {
            Player p = Bukkit.getPlayer(pending.playerId);
            if (p != null && p.isOnline()) {
                returnItems(p, pending.items.toArray(new ItemStack[0]));
            }
        }
        pendingConfirms.clear();
    }

    private boolean setupEconomy() {
        if (getServer().getPluginManager().getPlugin("Vault") == null) return false;
        RegisteredServiceProvider<Economy> rsp = getServer().getServicesManager().getRegistration(Economy.class);
        if (rsp == null) return false;
        econ = rsp.getProvider();
        return econ != null;
    }

    private void loadSettings() {
        reloadConfig();
        guiTitle = truncateTitle(ChatColor.translateAlternateColorCodes('&', getConfig().getString("gui.title", "&8Sell Items")));
        confirmTitle = truncateTitle(ChatColor.translateAlternateColorCodes('&', getConfig().getString("gui.confirm-title", "&8Confirm Sell")));
        marketTitle = truncateTitle(ChatColor.translateAlternateColorCodes('&', getConfig().getString("gui.market-title", "&8Auction Market")));
        int rows = Math.max(1, Math.min(6, getConfig().getInt("gui.rows", 3)));
        guiSize = rows * 9;
        sellRenamed = getConfig().getBoolean("rules.sell-renamed", false);
        sellEnchanted = getConfig().getBoolean("rules.sell-enchanted", false);
        maxAuctions = Math.max(9, Math.min(54, getConfig().getInt("rules.max-auctions", 27)));
    }

    private String truncateTitle(String title) {
        return title.length() > 32 ? title.substring(0, 32) : title;
    }

    private void loadWorth() {
        worthMap.clear();
        File worthFile = new File(getDataFolder().getParentFile(), "Essentials/worth.yml");
        if (!worthFile.exists()) {
            getLogger().warning("Essentials/worth.yml nicht gefunden unter: " + worthFile.getPath());
            return;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(worthFile);
        ConfigurationSection section = yaml.getConfigurationSection("worth");
        if (section == null) return;

        for (String key : section.getKeys(false)) {
            if (section.isConfigurationSection(key)) {
                ConfigurationSection sub = section.getConfigurationSection(key);
                if (sub == null) continue;
                for (String dataKey : sub.getKeys(false)) {
                    double price = sub.getDouble(dataKey, -1.0);
                    if (price > 0) {
                        worthMap.put(normalizeKey(key) + ":" + dataKey, price);
                    }
                }
            } else {
                double price = section.getDouble(key, -1.0);
                if (price > 0) {
                    worthMap.put(normalizeKey(key), price);
                }
            }
        }
    }

    private void loadAuctions() {
        listings.clear();
        auctionsFile = new File(getDataFolder(), "auctions.yml");
        if (!auctionsFile.exists()) return;
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(auctionsFile);
        List<Map<?, ?>> list = yml.getMapList("listings");
        for (Map<?, ?> raw : list) {
            Object sellerObj = raw.get("seller");
            Object sellerUuidObj = raw.get("sellerUuid");
            Object priceObj = raw.get("price");
            Object itemObj = raw.get("item");
            if (sellerObj instanceof String && priceObj instanceof Number && itemObj instanceof ItemStack) {
                UUID sellerUuid = null;
                if (sellerUuidObj instanceof String) {
                    try {
                        sellerUuid = UUID.fromString((String) sellerUuidObj);
                    } catch (IllegalArgumentException ignored) {
                    }
                }
                double price = ((Number) priceObj).doubleValue();
                if (price > 0) {
                    listings.add(new AuctionListing((String) sellerObj, sellerUuid, (ItemStack) itemObj, price));
                }
            }
        }
    }

    private void saveAuctions() {
        if (auctionsFile == null) return;
        YamlConfiguration yml = new YamlConfiguration();
        List<Map<String, Object>> out = new ArrayList<>();
        for (AuctionListing l : listings) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("seller", l.seller);
            if (l.sellerUuid != null) m.put("sellerUuid", l.sellerUuid.toString());
            m.put("price", l.price);
            m.put("item", l.item);
            out.add(m);
        }
        yml.set("listings", out);
        try {
            yml.save(auctionsFile);
        } catch (IOException ex) {
            getLogger().warning("Konnte auctions.yml nicht speichern: " + ex.getMessage());
        }
    }

    private String normalizeKey(String key) {
        return key.toLowerCase(Locale.ROOT).replace("_", "").replace(" ", "");
    }

    private double getUnitPrice(ItemStack item) {
        if (item == null || item.getType() == Material.AIR) return 0.0;
        String base = normalizeKey(item.getType().name());
        short data = item.getDurability();

        String withData = base + ":" + data;
        if (worthMap.containsKey(withData)) return worthMap.get(withData);
        String wildcard = base + ":*";
        if (worthMap.containsKey(wildcard)) return worthMap.get(wildcard);
        if (worthMap.containsKey(base)) return worthMap.get(base);
        return 0.0;
    }

    private boolean isBlockedByMeta(ItemStack item) {
        if (!item.hasItemMeta()) return false;
        ItemMeta meta = item.getItemMeta();
        if (!sellRenamed && meta.hasDisplayName()) return true;
        if (!sellEnchanted) {
            if (meta.hasEnchants()) return true;
            if (meta instanceof EnchantmentStorageMeta && ((EnchantmentStorageMeta) meta).hasStoredEnchants()) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("Nur fuer Spieler.");
            return true;
        }
        Player p = (Player) sender;

        if (cmd.getName().equalsIgnoreCase("sell")) {
            if (args.length == 1 && args[0].equalsIgnoreCase("reload") && p.hasPermission("quicksell.admin")) {
                loadSettings();
                loadWorth();
                p.sendMessage(ChatColor.GREEN + "QuickSell neu geladen (" + worthMap.size() + " Preise).");
                return true;
            }
            Inventory inv = Bukkit.createInventory(new SellHolder(), guiSize, guiTitle);
            p.openInventory(inv);
            return true;
        }

        if (cmd.getName().equalsIgnoreCase("buy")) {
            if (args.length == 0) {
                openMarket(p);
                return true;
            }
            if (args[0].equalsIgnoreCase("list")) {
                if (args.length < 2) {
                    p.sendMessage(ChatColor.YELLOW + "Nutzung: /buy list <preis> (Item in der Hand)");
                    return true;
                }
                double price;
                try {
                    price = Double.parseDouble(args[1].replace(',', '.'));
                } catch (NumberFormatException ex) {
                    p.sendMessage(ChatColor.RED + "Ungueltiger Preis.");
                    return true;
                }
                if (Double.isNaN(price) || Double.isInfinite(price) || price <= 0.0) {
                    p.sendMessage(ChatColor.RED + "Preis muss groesser als 0 sein.");
                    return true;
                }
                if (listings.size() >= maxAuctions) {
                    p.sendMessage(ChatColor.RED + "Der Markt ist aktuell voll.");
                    return true;
                }
                ItemStack hand = p.getItemInHand();
                if (hand == null || hand.getType() == Material.AIR || hand.getAmount() <= 0) {
                    p.sendMessage(ChatColor.RED + "Nimm ein Item in die Hand.");
                    return true;
                }
                listings.add(new AuctionListing(p.getName(), p.getUniqueId(), hand.clone(), price));
                p.setItemInHand(null);
                saveAuctions();
                p.sendMessage(ChatColor.GREEN + "Auktion eingestellt fuer " + ChatColor.GOLD + econ.format(price));
                return true;
            }

            String query = String.join(" ", args);
            openAuctionSearchGui(p, query);
            return true;
        }
        return false;
    }

    private void openConfirmGui(Player p, List<ItemStack> sellable, List<ItemStack> overflow, double total, int soldCount) {
        if (!overflow.isEmpty()) {
            returnItems(p, overflow.toArray(new ItemStack[0]));
            p.sendMessage(ChatColor.YELLOW + "Zu viele Stacks – ueberschuessige Items wurden zurueckgegeben.");
        }

        int rows = Math.max(2, Math.min(6, ((sellable.size() + 8) / 9) + 1));
        int size = rows * 9;
        int itemCapacity = size - 9;

        List<ItemStack> shown = new ArrayList<>();
        double shownTotal = 0.0;
        int shownCount = 0;
        List<ItemStack> extra = new ArrayList<>();

        for (ItemStack it : sellable) {
            if (shown.size() < itemCapacity) {
                shown.add(it);
                shownTotal += getUnitPrice(it) * it.getAmount();
                shownCount += it.getAmount();
            } else {
                extra.add(it);
            }
        }
        if (!extra.isEmpty()) {
            returnItems(p, extra.toArray(new ItemStack[0]));
        }

        Inventory inv = Bukkit.createInventory(new ConfirmHolder(), size, confirmTitle);
        for (int i = 0; i < shown.size(); i++) {
            inv.setItem(i, shown.get(i).clone());
        }

        ItemStack confirm = new ItemStack(Material.EMERALD_BLOCK);
        ItemMeta cm = confirm.getItemMeta();
        if (cm != null) {
            cm.setDisplayName(ChatColor.GREEN + "CONFIRM SELL");
            cm.setLore(Arrays.asList(
                    ChatColor.GRAY + "Items: " + ChatColor.WHITE + shownCount,
                    ChatColor.GOLD + "Auszahlung: " + econ.format(shownTotal)
            ));
            confirm.setItemMeta(cm);
        }

        ItemStack cancel = new ItemStack(Material.REDSTONE_BLOCK);
        ItemMeta xm = cancel.getItemMeta();
        if (xm != null) {
            xm.setDisplayName(ChatColor.RED + "CANCEL");
            xm.setLore(Collections.singletonList(ChatColor.GRAY + "Items zurueck ins Inventar"));
            cancel.setItemMeta(xm);
        }

        inv.setItem(size - 6, confirm);
        inv.setItem(size - 4, cancel);

        pendingConfirms.put(p.getUniqueId(), new PendingConfirm(p.getUniqueId(), shown, shownTotal, shownCount));
        p.openInventory(inv);
    }

    private void openMarket(Player p) {
        if (listings.isEmpty()) {
            p.sendMessage(ChatColor.GRAY + "Aktuell sind keine Auktionen aktiv. Nutze /buy list <preis>.");
            return;
        }
        int visible = Math.min(listings.size(), 54);
        int rows = Math.max(1, Math.min(6, (visible + 8) / 9));
        Inventory inv = Bukkit.createInventory(new MarketHolder(), rows * 9, marketTitle);

        for (int i = 0; i < visible; i++) {
            inv.setItem(i, buildListingView(listings.get(i)));
        }
        p.openInventory(inv);
    }

    private void openAuctionSearchGui(Player p, String query) {
        String needle = normalizeKey(query);
        List<Integer> matchedIndices = new ArrayList<>();

        for (int i = 0; i < listings.size(); i++) {
            AuctionListing l = listings.get(i);
            String matNorm = normalizeKey(l.item.getType().name());
            String displayNorm = (l.item.hasItemMeta() && l.item.getItemMeta().hasDisplayName())
                    ? normalizeKey(ChatColor.stripColor(l.item.getItemMeta().getDisplayName()))
                    : "";
            if (matNorm.contains(needle) || displayNorm.contains(needle)) {
                matchedIndices.add(i);
                if (matchedIndices.size() >= 54) break;
            }
        }

        if (matchedIndices.isEmpty()) {
            p.sendMessage(ChatColor.RED + "Keine Auktion fuer \"" + query + "\" gefunden.");
            return;
        }

        int rows = Math.max(1, Math.min(6, (matchedIndices.size() + 8) / 9));
        String title = truncateTitle(ChatColor.DARK_GRAY + "Auktion: " + query);
        Inventory inv = Bukkit.createInventory(new AuctionSearchHolder(matchedIndices), rows * 9, title);

        for (int slot = 0; slot < matchedIndices.size(); slot++) {
            AuctionListing l = listings.get(matchedIndices.get(slot));
            inv.setItem(slot, buildListingView(l));
        }
        p.openInventory(inv);
    }

    private ItemStack buildListingView(AuctionListing l) {
        ItemStack view = l.item.clone();
        ItemMeta meta = view.getItemMeta();
        if (meta != null) {
            List<String> lore = meta.hasLore() ? new ArrayList<>(meta.getLore()) : new ArrayList<>();
            lore.add(ChatColor.GRAY + "Verkaeufer: " + ChatColor.WHITE + l.seller);
            lore.add(ChatColor.GOLD + "Preis: " + econ.format(l.price));
            lore.add(ChatColor.YELLOW + "Klick zum Kaufen");
            meta.setLore(lore);
            view.setItemMeta(meta);
        }
        return view;
    }

    private void executeAuctionPurchase(Player buyer, int listingIndex, Runnable reopenCallback) {
        if (listingIndex < 0 || listingIndex >= listings.size()) {
            buyer.sendMessage(ChatColor.RED + "Dieses Angebot ist nicht mehr verfuegbar.");
            reopenCallback.run();
            return;
        }
        AuctionListing l = listings.get(listingIndex);
        if (!econ.has(buyer, l.price)) {
            buyer.sendMessage(ChatColor.RED + "Zu wenig Geld. Benoetigt: " + econ.format(l.price));
            return;
        }

        EconomyResponse withdraw = econ.withdrawPlayer(buyer, l.price);
        if (!withdraw.transactionSuccess()) {
            buyer.sendMessage(ChatColor.RED + "Zahlung fehlgeschlagen: " + withdraw.errorMessage);
            return;
        }

        listings.remove(listingIndex);
        saveAuctions();

        OfflinePlayer seller = l.sellerUuid != null
                ? Bukkit.getOfflinePlayer(l.sellerUuid)
                : Bukkit.getOfflinePlayer(l.seller);
        econ.depositPlayer(seller, l.price);

        returnItems(buyer, new ItemStack[]{l.item.clone()});
        buyer.playSound(buyer.getLocation(), Sound.ORB_PICKUP, 1.0f, 1.3f);
        buyer.sendMessage(ChatColor.GREEN + "Auktion gekauft von " + ChatColor.WHITE + l.seller
                + ChatColor.GREEN + " fuer " + ChatColor.GOLD + econ.format(l.price));
        reopenCallback.run();
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player)) return;
        Player p = (Player) e.getWhoClicked();
        Inventory top = e.getView().getTopInventory();
        InventoryHolder holder = top.getHolder();

        if (holder instanceof ConfirmHolder) {
            e.setCancelled(true);
            int size = top.getSize();
            int raw = e.getRawSlot();
            PendingConfirm pending = pendingConfirms.get(p.getUniqueId());
            if (pending == null) return;

            if (raw == size - 6) {
                pendingConfirms.remove(p.getUniqueId());
                confirmedSells.add(p.getUniqueId());
                p.closeInventory();

                double total = 0.0;
                int soldCount = 0;
                List<ItemStack> returned = new ArrayList<>();
                for (ItemStack it : pending.items) {
                    if (it == null || it.getType() == Material.AIR) continue;
                    double unit = getUnitPrice(it);
                    if (unit <= 0.0 || isBlockedByMeta(it)) {
                        returned.add(it);
                    } else {
                        total += unit * it.getAmount();
                        soldCount += it.getAmount();
                    }
                }
                if (!returned.isEmpty()) returnItems(p, returned.toArray(new ItemStack[0]));
                if (total > 0.0) {
                    EconomyResponse deposit = econ.depositPlayer(p, total);
                    if (deposit.transactionSuccess()) {
                        p.playSound(p.getLocation(), Sound.ORB_PICKUP, 1.0f, 1.2f);
                        p.sendMessage(ChatColor.GREEN + "Verkauft: " + soldCount + "x fuer " + ChatColor.GOLD + econ.format(total));
                    } else {
                        returnItems(p, pending.items.toArray(new ItemStack[0]));
                        p.sendMessage(ChatColor.RED + "Auszahlung fehlgeschlagen – Items zurueck.");
                    }
                }
            } else if (raw == size - 4) {
                pendingConfirms.remove(p.getUniqueId());
                confirmedSells.add(p.getUniqueId());
                p.closeInventory();
                returnItems(p, pending.items.toArray(new ItemStack[0]));
                p.sendMessage(ChatColor.GRAY + "Verkauf abgebrochen – Items zurueck.");
            }
        } else if (holder instanceof MarketHolder) {
            e.setCancelled(true);
            int slot = e.getRawSlot();
            if (slot < 0 || slot >= listings.size()) return;
            executeAuctionPurchase(p, slot, () -> openMarket(p));
        } else if (holder instanceof AuctionSearchHolder) {
            e.setCancelled(true);
            AuctionSearchHolder searchHolder = (AuctionSearchHolder) holder;
            int slot = e.getRawSlot();
            if (slot < 0 || slot >= searchHolder.indices.size()) return;
            int listingIndex = searchHolder.indices.get(slot);
            executeAuctionPurchase(p, listingIndex, p::closeInventory);
        }
    }

    @EventHandler
    public void onInventoryClose(InventoryCloseEvent e) {
        if (!(e.getPlayer() instanceof Player)) return;
        Player p = (Player) e.getPlayer();
        InventoryHolder holder = e.getInventory().getHolder();

        if (holder instanceof SellHolder) {
            ItemStack[] contents = e.getInventory().getContents();
            double total = 0.0;
            int soldCount = 0;
            List<ItemStack> sellable = new ArrayList<>();
            List<ItemStack> blocked = new ArrayList<>();

            for (ItemStack it : contents) {
                if (it == null || it.getType() == Material.AIR) continue;
                double unit = getUnitPrice(it);
                if (unit <= 0.0 || isBlockedByMeta(it)) {
                    blocked.add(it.clone());
                } else {
                    total += unit * it.getAmount();
                    soldCount += it.getAmount();
                    sellable.add(it.clone());
                }
            }
            e.getInventory().clear();
            if (sellable.isEmpty() || total <= 0.0) {
                if (!blocked.isEmpty()) returnItems(p, blocked.toArray(new ItemStack[0]));
                return;
            }

            final List<ItemStack> toConfirm = sellable;
            final List<ItemStack> toReturn = blocked;
            final double finalTotal = total;
            final int finalCount = soldCount;
            Bukkit.getScheduler().runTask(this, () -> openConfirmGui(p, toConfirm, toReturn, finalTotal, finalCount));
        } else if (holder instanceof ConfirmHolder) {
            if (confirmedSells.remove(p.getUniqueId())) return;
            PendingConfirm pending = pendingConfirms.remove(p.getUniqueId());
            if (pending != null) {
                returnItems(p, pending.items.toArray(new ItemStack[0]));
                p.sendMessage(ChatColor.GRAY + "Bestaetigung geschlossen – Items zurueck.");
            }
        }
    }

    private void returnItems(Player p, ItemStack[] items) {
        for (ItemStack it : items) {
            if (it == null || it.getType() == Material.AIR) continue;
            Map<Integer, ItemStack> left = p.getInventory().addItem(it);
            for (ItemStack drop : left.values()) {
                p.getWorld().dropItemNaturally(p.getLocation(), drop);
            }
        }
    }

    private static class SellHolder implements InventoryHolder {
        @Override public Inventory getInventory() { return null; }
    }
    private static class ConfirmHolder implements InventoryHolder {
        @Override public Inventory getInventory() { return null; }
    }
    private static class MarketHolder implements InventoryHolder {
        @Override public Inventory getInventory() { return null; }
    }
    private static class AuctionSearchHolder implements InventoryHolder {
        final List<Integer> indices;
        AuctionSearchHolder(List<Integer> indices) {
            this.indices = indices;
        }
        @Override public Inventory getInventory() { return null; }
    }
    private static class PendingConfirm {
        final UUID playerId;
        final List<ItemStack> items;
        final double total;
        final int count;
        PendingConfirm(UUID playerId, List<ItemStack> items, double total, int count) {
            this.playerId = playerId;
            this.items = items;
            this.total = total;
            this.count = count;
        }
    }
    private static class AuctionListing {
        final String seller;
        final UUID sellerUuid;
        final ItemStack item;
        final double price;
        AuctionListing(String seller, UUID sellerUuid, ItemStack item, double price) {
            this.seller = seller;
            this.sellerUuid = sellerUuid;
            this.item = item;
            this.price = price;
        }
    }
}
