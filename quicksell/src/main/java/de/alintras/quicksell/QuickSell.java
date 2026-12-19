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
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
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

    private static final double MAX_AUCTION_PRICE = 1_000_000_000.0;
    private static final double MAX_SELL_PAYOUT = 1_000_000_000.0;

    private Economy econ;
    private final Map<String, Double> worthMap = new HashMap<>();
    private final List<AuctionListing> listings = new ArrayList<>();
    private final Set<UUID> confirmedSells = new HashSet<>();
    private final Map<UUID, PendingConfirm> pendingConfirms = new HashMap<>();
    private final Map<UUID, List<ItemStack>> pendingReturns = new HashMap<>();

    private boolean sellRenamed = false;
    private boolean sellEnchanted = false;
    private int maxAuctions = 135;
    private int marketRows = 5;
    private int marketPages = 3;
    private String guiTitle = "§8Sell Items";
    private String confirmTitle = "§8Confirm Sell";
    private String marketTitle = "§8Auction Market";
    private int guiSize = 27;
    private File auctionsFile;
    private File pendingReturnsFile;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        if (!setupEconomy()) {
            getLogger().severe("Vault Economy not found! QuickSell will be disabled.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        auctionsFile = new File(getDataFolder(), "auctions.yml");
        pendingReturnsFile = new File(getDataFolder(), "pending-returns.yml");

        loadSettings();
        loadWorth();
        loadAuctions();
        loadPendingReturns();

        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("QuickSell v1.2 enabled (" + worthMap.size() + " prices, " + listings.size() + " auctions).");
    }

    @Override
    public void onDisable() {
        saveAuctions();

        for (PendingConfirm pending : pendingConfirms.values()) {
            Player p = Bukkit.getPlayer(pending.playerId);
            ItemStack[] arr = pending.items.toArray(new ItemStack[0]);
            if (p != null && p.isOnline()) {
                returnItems(p, arr);
            } else {
                queueOfflineReturns(pending.playerId, pending.items);
            }
        }
        pendingConfirms.clear();
        savePendingReturns();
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

        marketRows = Math.max(2, Math.min(6, getConfig().getInt("market.rows", 5)));
        marketPages = Math.max(1, Math.min(20, getConfig().getInt("market.pages", 3)));
        int perPage = (marketRows - 1) * 9;
        int configuredMax = getConfig().getInt("rules.max-auctions", perPage * marketPages);
        maxAuctions = Math.max(perPage, Math.min(perPage * marketPages, configuredMax));
    }

    private String truncateTitle(String title) {
        return title.length() > 32 ? title.substring(0, 32) : title;
    }

    private void loadWorth() {
        worthMap.clear();
        File worthFile = new File(getDataFolder().getParentFile(), "Essentials/worth.yml");
        if (!worthFile.exists()) {
            getLogger().warning("Essentials/worth.yml not found at: " + worthFile.getPath());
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
                    if (isValidPrice(price)) {
                        worthMap.put(normalizeKey(key) + ":" + dataKey, price);
                    }
                }
            } else {
                double price = section.getDouble(key, -1.0);
                if (isValidPrice(price)) {
                    worthMap.put(normalizeKey(key), price);
                }
            }
        }
    }

    private double parsePriceInput(String raw) {
        String s = raw.trim().replace(',', '.').toLowerCase(Locale.ROOT);
        double multiplier = 1.0;
        if (s.endsWith("k")) {
            multiplier = 1_000.0;
            s = s.substring(0, s.length() - 1);
        } else if (s.endsWith("m")) {
            multiplier = 1_000_000.0;
            s = s.substring(0, s.length() - 1);
        }
        if (s.isEmpty()) throw new NumberFormatException("Empty price");
        return Double.parseDouble(s) * multiplier;
    }

    private boolean isValidPrice(double price) {
        return !Double.isNaN(price) && !Double.isInfinite(price) && price > 0.0 && price <= MAX_AUCTION_PRICE;
    }

    private void loadAuctions() {
        listings.clear();
        if (!auctionsFile.exists()) return;
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(auctionsFile);
        List<Map<?, ?>> list = yml.getMapList("listings");
        for (Map<?, ?> raw : list) {
            Object idObj = raw.get("id");
            Object sellerObj = raw.get("seller");
            Object sellerUuidObj = raw.get("sellerUuid");
            Object priceObj = raw.get("price");
            Object itemObj = raw.get("item");
            if (!(sellerObj instanceof String) || !(priceObj instanceof Number) || !(itemObj instanceof ItemStack)) {
                continue;
            }
            ItemStack item = (ItemStack) itemObj;
            if (item.getType() == Material.AIR || item.getAmount() <= 0) continue;

            double price = ((Number) priceObj).doubleValue();
            if (!isValidPrice(price)) continue;

            UUID listingId = UUID.randomUUID();
            if (idObj instanceof String) {
                try { listingId = UUID.fromString((String) idObj); } catch (IllegalArgumentException ignored) {}
            }
            UUID sellerUuid = null;
            if (sellerUuidObj instanceof String) {
                try { sellerUuid = UUID.fromString((String) sellerUuidObj); } catch (IllegalArgumentException ignored) {}
            }
            listings.add(new AuctionListing(listingId, (String) sellerObj, sellerUuid, item.clone(), price));
        }
    }

    private void saveAuctions() {
        if (auctionsFile == null) return;
        YamlConfiguration yml = new YamlConfiguration();
        List<Map<String, Object>> out = new ArrayList<>();
        for (AuctionListing l : listings) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", l.id.toString());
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
            getLogger().warning("Could not save auctions.yml: " + ex.getMessage());
        }
    }

    private void queueOfflineReturns(UUID playerId, List<ItemStack> items) {
        if (items == null || items.isEmpty()) return;
        List<ItemStack> bucket = pendingReturns.computeIfAbsent(playerId, k -> new ArrayList<>());
        for (ItemStack it : items) {
            if (it != null && it.getType() != Material.AIR && it.getAmount() > 0) {
                bucket.add(it.clone());
            }
        }
    }

    private void loadPendingReturns() {
        pendingReturns.clear();
        if (pendingReturnsFile == null || !pendingReturnsFile.exists()) return;
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(pendingReturnsFile);
        for (String key : yml.getKeys(false)) {
            try {
                UUID uuid = UUID.fromString(key);
                List<?> rawList = yml.getList(key);
                if (rawList == null) continue;
                List<ItemStack> items = new ArrayList<>();
                for (Object o : rawList) {
                    if (o instanceof ItemStack) {
                        ItemStack it = (ItemStack) o;
                        if (it.getType() != Material.AIR && it.getAmount() > 0) items.add(it.clone());
                    }
                }
                if (!items.isEmpty()) pendingReturns.put(uuid, items);
            } catch (IllegalArgumentException ignored) {}
        }
    }

    private void savePendingReturns() {
        if (pendingReturnsFile == null) return;
        YamlConfiguration yml = new YamlConfiguration();
        for (Map.Entry<UUID, List<ItemStack>> e : pendingReturns.entrySet()) {
            if (!e.getValue().isEmpty()) {
                yml.set(e.getKey().toString(), e.getValue());
            }
        }
        try {
            yml.save(pendingReturnsFile);
        } catch (IOException ex) {
            getLogger().warning("Could not save pending-returns.yml: " + ex.getMessage());
        }
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent e) {
        List<ItemStack> queued = pendingReturns.remove(e.getPlayer().getUniqueId());
        if (queued != null && !queued.isEmpty()) {
            returnItems(e.getPlayer(), queued.toArray(new ItemStack[0]));
            e.getPlayer().sendMessage(ChatColor.GREEN + "You received items back from an earlier transaction.");
            savePendingReturns();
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
            sender.sendMessage("Players only.");
            return true;
        }
        Player p = (Player) sender;

        if (cmd.getName().equalsIgnoreCase("sell")) {
            if (args.length == 1 && args[0].equalsIgnoreCase("reload") && p.hasPermission("quicksell.admin")) {
                loadSettings();
                loadWorth();
                loadAuctions();
                p.sendMessage(ChatColor.GREEN + "QuickSell reloaded (" + worthMap.size() + " prices, " + listings.size() + " auctions).");
                return true;
            }
            p.openInventory(Bukkit.createInventory(new SellHolder(), guiSize, guiTitle));
            return true;
        }

        if (cmd.getName().equalsIgnoreCase("buy")) {
            if (args.length == 0) {
                openMarket(p, 0);
                return true;
            }
            if (args[0].equalsIgnoreCase("list")) {
                if (args.length < 2) {
                    p.sendMessage(ChatColor.YELLOW + "Usage: /buy list <price> (Item in hand)");
                    return true;
                }
                double price;
                try {
                    price = parsePriceInput(args[1]);
                } catch (NumberFormatException ex) {
                    p.sendMessage(ChatColor.RED + "Invalid price.");
                    return true;
                }
                if (!isValidPrice(price)) {
                    p.sendMessage(ChatColor.RED + "Price has to be between 0 and " + econ.format(MAX_AUCTION_PRICE));
                    return true;
                }
                if (listings.size() >= maxAuctions) {
                    p.sendMessage(ChatColor.RED + "Currently the market is full.");
                    return true;
                }
                ItemStack hand = p.getItemInHand();
                if (hand == null || hand.getType() == Material.AIR || hand.getAmount() <= 0) {
                    p.sendMessage(ChatColor.RED + "Put an item in your hand");
                    return true;
                }
                listings.add(new AuctionListing(UUID.randomUUID(), p.getName(), p.getUniqueId(), hand.clone(), price));
                p.setItemInHand(null);
                saveAuctions();
                p.sendMessage(ChatColor.GREEN + "Created an auction for " + ChatColor.GOLD + econ.format(price));
                return true;
            }

            openAuctionSearchGui(p, String.join(" ", args));
            return true;
        }
        return false;
    }

    private void openConfirmGui(Player p, List<ItemStack> sellable, List<ItemStack> overflow) {
        if (!overflow.isEmpty()) {
            returnItems(p, overflow.toArray(new ItemStack[0]));
            p.sendMessage(ChatColor.YELLOW + "Too many stacks. Some items have been returned");
        }

        int rows = Math.max(2, Math.min(6, ((sellable.size() + 8) / 9) + 1));
        int size = rows * 9;
        int itemCapacity = size - 9;

        List<ItemStack> shown = new ArrayList<>();
        double shownTotal = 0.0;
        int shownCount = 0;
        List<ItemStack> extra = new ArrayList<>();

        for (ItemStack it : sellable) {
            if (shown.size() < itemCapacity && shownTotal + (getUnitPrice(it) * it.getAmount()) <= MAX_SELL_PAYOUT) {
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
                    ChatColor.GOLD + "Payout: " + econ.format(shownTotal)
            ));
            confirm.setItemMeta(cm);
        }

        ItemStack cancel = new ItemStack(Material.REDSTONE_BLOCK);
        ItemMeta xm = cancel.getItemMeta();
        if (xm != null) {
            xm.setDisplayName(ChatColor.RED + "CANCEL");
            xm.setLore(Collections.singletonList(ChatColor.GRAY + "Items back to inventory"));
            cancel.setItemMeta(xm);
        }

        inv.setItem(size - 6, confirm);
        inv.setItem(size - 4, cancel);

        pendingConfirms.put(p.getUniqueId(), new PendingConfirm(p.getUniqueId(), shown));
        p.openInventory(inv);
    }

    private void openMarket(Player p, int page) {
        if (listings.isEmpty()) {
            p.sendMessage(ChatColor.GRAY + "Currently there are no active auctions. Use /buy list <price>.");
            return;
        }
        int perPage = (marketRows - 1) * 9;
        int totalPages = Math.max(1, Math.min(marketPages, (listings.size() + perPage - 1) / perPage));
        int safePage = Math.max(0, Math.min(page, totalPages - 1));

        int start = safePage * perPage;
        int end = Math.min(listings.size(), start + perPage);
        int size = marketRows * 9;
        int navBase = size - 9;

        List<UUID> ids = new ArrayList<>(end - start);
        Inventory inv = Bukkit.createInventory(new MarketHolder(ids, safePage, totalPages, navBase), size,
                truncateTitle(marketTitle + " §7(" + (safePage + 1) + "/" + totalPages + ")"));

        for (int i = start; i < end; i++) {
            AuctionListing l = listings.get(i);
            ids.add(l.id);
            inv.setItem(i - start, buildListingView(p, l));
        }

        if (safePage > 0) {
            inv.setItem(navBase, makeNavButton(Material.ARROW, ChatColor.YELLOW + "Previous page"));
        }
        inv.setItem(navBase + 4, makeNavButton(Material.PAPER, ChatColor.GOLD + "Page " + (safePage + 1) + " / " + totalPages));
        if (safePage + 1 < totalPages && (safePage + 1) * perPage < listings.size()) {
            inv.setItem(navBase + 8, makeNavButton(Material.ARROW, ChatColor.YELLOW + "Next page"));
        }

        p.openInventory(inv);
    }

    private ItemStack makeNavButton(Material mat, String name) {
        ItemStack stack = new ItemStack(mat);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(name);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private void openAuctionSearchGui(Player p, String query) {
        String needle = normalizeKey(query);
        List<UUID> matchedIds = new ArrayList<>();
        List<AuctionListing> matched = new ArrayList<>();

        for (AuctionListing l : listings) {
            String matNorm = normalizeKey(l.item.getType().name());
            String displayNorm = (l.item.hasItemMeta() && l.item.getItemMeta().hasDisplayName())
                    ? normalizeKey(ChatColor.stripColor(l.item.getItemMeta().getDisplayName()))
                    : "";
            if (matNorm.contains(needle) || displayNorm.contains(needle)) {
                matchedIds.add(l.id);
                matched.add(l);
                if (matched.size() >= 54) break;
            }
        }

        if (matched.isEmpty()) {
            p.sendMessage(ChatColor.RED + "Nobody is selling \"" + query + "\" right now.");
            return;
        }

        int rows = Math.max(1, Math.min(6, (matched.size() + 8) / 9));
        String title = truncateTitle(ChatColor.DARK_GRAY + "Auction: " + query);
        Inventory inv = Bukkit.createInventory(new AuctionSearchHolder(matchedIds), rows * 9, title);

        for (int slot = 0; slot < matched.size(); slot++) {
            inv.setItem(slot, buildListingView(p, matched.get(slot)));
        }
        p.openInventory(inv);
    }

    private ItemStack buildListingView(Player viewer, AuctionListing l) {
        ItemStack view = l.item.clone();
        ItemMeta meta = view.getItemMeta();
        if (meta != null) {
            List<String> lore = meta.hasLore() ? new ArrayList<>(meta.getLore()) : new ArrayList<>();
            boolean isOwn = (l.sellerUuid != null && l.sellerUuid.equals(viewer.getUniqueId()))
                    || (l.sellerUuid == null && l.seller.equalsIgnoreCase(viewer.getName()));
            lore.add(ChatColor.GRAY + "By: " + ChatColor.WHITE + l.seller);
            lore.add(ChatColor.GOLD + "Price: " + econ.format(l.price));
            lore.add(ChatColor.YELLOW + (isOwn ? "Click to reclaim" : "Click to buy"));
            meta.setLore(lore);
            view.setItemMeta(meta);
        }
        return view;
    }

    private void executeAuctionPurchase(Player buyer, UUID listingId, Runnable reopenCallback) {
        int idx = findListingIndex(listingId);
        if (idx < 0) {
            buyer.sendMessage(ChatColor.RED + "This order is not available anymore.");
            reopenCallback.run();
            return;
        }
        AuctionListing l = listings.get(idx);
        boolean isOwn = (l.sellerUuid != null && l.sellerUuid.equals(buyer.getUniqueId()))
                || (l.sellerUuid == null && l.seller.equalsIgnoreCase(buyer.getName()));
        if (isOwn) {
            listings.remove(idx);
            saveAuctions();
            returnItems(buyer, new ItemStack[]{l.item.clone()});
            buyer.playSound(buyer.getLocation(), Sound.ORB_PICKUP, 1.0f, 0.9f);
            buyer.sendMessage(ChatColor.GREEN + "Removed your auction listing and returned the item.");
            reopenCallback.run();
            return;
        }
        if (!econ.has(buyer, l.price)) {
            buyer.sendMessage(ChatColor.RED + "Not enough money. Needed: " + econ.format(l.price));
            return;
        }

        EconomyResponse withdraw = econ.withdrawPlayer(buyer, l.price);
        if (!withdraw.transactionSuccess()) {
            buyer.sendMessage(ChatColor.RED + "Payment failed: " + withdraw.errorMessage);
            return;
        }

        OfflinePlayer seller = l.sellerUuid != null
                ? Bukkit.getOfflinePlayer(l.sellerUuid)
                : Bukkit.getOfflinePlayer(l.seller);
        EconomyResponse deposit = econ.depositPlayer(seller, l.price);
        if (!deposit.transactionSuccess()) {
            econ.depositPlayer(buyer, l.price);
            buyer.sendMessage(ChatColor.RED + "Payment to seller failed. Buy aborted.");
            return;
        }

        listings.remove(idx);
        saveAuctions();

        returnItems(buyer, new ItemStack[]{l.item.clone()});
        buyer.playSound(buyer.getLocation(), Sound.ORB_PICKUP, 1.0f, 1.3f);
        buyer.sendMessage(ChatColor.GREEN + "Bought auction from " + ChatColor.WHITE + l.seller
                + ChatColor.GREEN + " for " + ChatColor.GOLD + econ.format(l.price));
        reopenCallback.run();
    }

    private int findListingIndex(UUID id) {
        for (int i = 0; i < listings.size(); i++) {
            if (listings.get(i).id.equals(id)) return i;
        }
        return -1;
    }

    @EventHandler
    public void onInventoryDrag(InventoryDragEvent e) {
        InventoryHolder holder = e.getView().getTopInventory().getHolder();
        if (holder instanceof ConfirmHolder || holder instanceof MarketHolder || holder instanceof AuctionSearchHolder) {
            for (int slot : e.getRawSlots()) {
                if (slot < e.getView().getTopInventory().getSize()) {
                    e.setCancelled(true);
                    return;
                }
            }
        }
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
                List<ItemStack> sellable = new ArrayList<>();
                List<ItemStack> returned = new ArrayList<>();

                for (ItemStack it : pending.items) {
                    if (it == null || it.getType() == Material.AIR) continue;
                    double unit = getUnitPrice(it);
                    if (!isValidPrice(unit) || isBlockedByMeta(it) || total + (unit * it.getAmount()) > MAX_SELL_PAYOUT) {
                        returned.add(it);
                    } else {
                        total += unit * it.getAmount();
                        soldCount += it.getAmount();
                        sellable.add(it);
                    }
                }
                if (total > 0.0) {
                    EconomyResponse deposit = econ.depositPlayer(p, total);
                    if (deposit.transactionSuccess()) {
                        if (!returned.isEmpty()) returnItems(p, returned.toArray(new ItemStack[0]));
                        p.playSound(p.getLocation(), Sound.ORB_PICKUP, 1.0f, 1.2f);
                        p.sendMessage(ChatColor.GREEN + "Sold: " + soldCount + " items for " + ChatColor.GOLD + econ.format(total));
                    } else {
                        returnItems(p, pending.items.toArray(new ItemStack[0]));
                        p.sendMessage(ChatColor.RED + "Payment failed. Items returned.");
                    }
                } else if (!returned.isEmpty()) {
                    returnItems(p, returned.toArray(new ItemStack[0]));
                }
            } else if (raw == size - 4) {
                pendingConfirms.remove(p.getUniqueId());
                confirmedSells.add(p.getUniqueId());
                p.closeInventory();
                returnItems(p, pending.items.toArray(new ItemStack[0]));
                p.sendMessage(ChatColor.GRAY + "Selling aborted. Items returned.");
            }
        } else if (holder instanceof MarketHolder) {
            e.setCancelled(true);
            MarketHolder mh = (MarketHolder) holder;
            int slot = e.getRawSlot();
            if (slot < 0 || slot >= top.getSize()) return;
            if (slot == mh.navBase && mh.page > 0) {
                openMarket(p, mh.page - 1);
                return;
            }
            if (slot == mh.navBase + 8 && mh.page + 1 < mh.totalPages) {
                openMarket(p, mh.page + 1);
                return;
            }
            if (slot < mh.listingIds.size()) {
                int currentPage = mh.page;
                executeAuctionPurchase(p, mh.listingIds.get(slot), () -> openMarket(p, currentPage));
            }
        } else if (holder instanceof AuctionSearchHolder) {
            e.setCancelled(true);
            AuctionSearchHolder sh = (AuctionSearchHolder) holder;
            int slot = e.getRawSlot();
            if (slot < 0 || slot >= sh.listingIds.size()) return;
            executeAuctionPurchase(p, sh.listingIds.get(slot), p::closeInventory);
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
            List<ItemStack> sellable = new ArrayList<>();
            List<ItemStack> blocked = new ArrayList<>();

            for (ItemStack it : contents) {
                if (it == null || it.getType() == Material.AIR) continue;
                double unit = getUnitPrice(it);
                if (!isValidPrice(unit) || isBlockedByMeta(it)) {
                    blocked.add(it.clone());
                } else {
                    total += unit * it.getAmount();
                    sellable.add(it.clone());
                }
            }
            e.getInventory().clear();
            if (sellable.isEmpty() || total <= 0.0) {
                if (!blocked.isEmpty()) returnItems(p, blocked.toArray(new ItemStack[0]));
                return;
            }
            Bukkit.getScheduler().runTask(this, () -> openConfirmGui(p, sellable, blocked));
        } else if (holder instanceof ConfirmHolder) {
            if (confirmedSells.remove(p.getUniqueId())) return;
            PendingConfirm pending = pendingConfirms.remove(p.getUniqueId());
            if (pending != null) {
                returnItems(p, pending.items.toArray(new ItemStack[0]));
                p.sendMessage(ChatColor.GRAY + "Confirmation closed. Items returned.");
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
        final List<UUID> listingIds;
        final int page;
        final int totalPages;
        final int navBase;
        MarketHolder(List<UUID> listingIds, int page, int totalPages, int navBase) {
            this.listingIds = listingIds;
            this.page = page;
            this.totalPages = totalPages;
            this.navBase = navBase;
        }
        @Override public Inventory getInventory() { return null; }
    }
    private static class AuctionSearchHolder implements InventoryHolder {
        final List<UUID> listingIds;
        AuctionSearchHolder(List<UUID> listingIds) { this.listingIds = listingIds; }
        @Override public Inventory getInventory() { return null; }
    }
    private static class PendingConfirm {
        final UUID playerId;
        final List<ItemStack> items;
        PendingConfirm(UUID playerId, List<ItemStack> items) {
            this.playerId = playerId;
            this.items = items;
        }
    }
    private static class AuctionListing {
        final UUID id;
        final String seller;
        final UUID sellerUuid;
        final ItemStack item;
        final double price;
        AuctionListing(UUID id, String seller, UUID sellerUuid, ItemStack item, double price) {
            this.id = id;
            this.seller = seller;
            this.sellerUuid = sellerUuid;
            this.item = item;
            this.price = price;
        }
    }
}
