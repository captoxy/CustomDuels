package it.tuonome.duels;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.*;

public class CustomDuels extends JavaPlugin implements CommandExecutor, Listener {

    // --- STRUTTURE DATI ---
    private final Map<String, Arena> arenas = new HashMap<>();
    private final Map<String, Kit> kits = new HashMap<>();
    private final List<UUID> queue1v1 = new ArrayList<>();
    private final List<UUID> queue2v2 = new ArrayList<>();
    private final Map<UUID, PendingMatch> pendingMatches = new HashMap<>();
    private final List<MatchSession> activeMatches = new ArrayList<>();

    // Backup inventari per quando si usano i Kit predisposti
    private final Map<UUID, ItemStack[]> invBackups = new HashMap<>();
    private final Map<UUID, ItemStack[]> armorBackups = new HashMap<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        loadData();
        Bukkit.getPluginManager().registerEvents(this, this);
        
        Objects.requireNonNull(getCommand("duels1v1")).setExecutor(this);
        Objects.requireNonNull(getCommand("duels2v2")).setExecutor(this);
        Objects.requireNonNull(getCommand("rtpqueue1v1")).setExecutor(this);
        Objects.requireNonNull(getCommand("rtpqueue2v2")).setExecutor(this);
        Objects.requireNonNull(getCommand("da")).setExecutor(this);
    }

    @Override
    public void onDisable() {
        for (MatchSession session : new ArrayList<>(activeMatches)) {
            endMatch(session, null);
        }
    }

    // --- GESTIONE DEI COMANDI ---
    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("§cSolo i giocatori possono usare questo plugin.");
            return true;
        }
        Player player = (Player) sender;

        // Code casuali automatiche (RTP)
        if (cmd.getName().equalsIgnoreCase("rtpqueue1v1")) {
            if (queue1v1.contains(player.getUniqueId())) {
                player.sendMessage("§cSei già nella coda 1v1.");
                return true;
            }
            queue1v1.add(player.getUniqueId());
            player.sendMessage("§aSei entrato nella coda §b1v1§a!");
            checkQueue1v1();
            return true;
        }

        if (cmd.getName().equalsIgnoreCase("rtpqueue2v2")) {
            if (queue2v2.contains(player.getUniqueId())) {
                player.sendMessage("§cSei già nella coda 2v2.");
                return true;
            }
            queue2v2.add(player.getUniqueId());
            player.sendMessage("§aSei entrato nella coda §e2v2§a!");
            checkQueue2v2();
            return true;
        }

        // Richiesta Duello 1v1 diretto
        if (cmd.getName().equalsIgnoreCase("duels1v1")) {
            if (args.length < 1) {
                player.sendMessage("§cUso: /duels1v1 <giocatore>");
                return true;
            }
            Player target = Bukkit.getPlayer(args[0]);
            if (target == null || !target.isOnline()) {
                player.sendMessage("§cGiocatore non trovato.");
                return true;
            }
            PendingMatch pm = new PendingMatch(player, List.of(player), List.of(target), false);
            pendingMatches.put(player.getUniqueId(), pm);
            openKitGUI(player);
            return true;
        }

        // Richiesta Duello 2v2 diretto
        if (cmd.getName().equalsIgnoreCase("duels2v2")) {
            if (args.length < 3) {
                player.sendMessage("§cUso: /duels2v2 <alleato> <nemico1> <nemico2>");
                return true;
            }
            Player ally = Bukkit.getPlayer(args[0]);
            Player e1 = Bukkit.getPlayer(args[1]);
            Player e2 = Bukkit.getPlayer(args[2]);

            if (ally == null || e1 == null || e2 == null) {
                player.sendMessage("§cUno o più giocatori non sono online.");
                return true;
            }
            PendingMatch pm = new PendingMatch(player, List.of(player, ally), List.of(e1, e2), true);
            pendingMatches.put(player.getUniqueId(), pm);
            openKitGUI(player);
            return true;
        }

        // Comandi Admin
        if (cmd.getName().equalsIgnoreCase("da")) {
            if (!player.hasPermission("duels.admin")) {
                player.sendMessage("§cNon hai i permessi.");
                return true;
            }
            if (args.length == 0) {
                player.sendMessage("§e--- COMANDI ADMIN DUELS ---");
                player.sendMessage("§b/da create <nome> <mondo> §7- Crea arena");
                player.sendMessage("§b/da setspawn1 <nome> §7- Imposta spawn Team 1");
                player.sendMessage("§b/da setspawn2 <nome> §7- Imposta spawn Team 2");
                player.sendMessage("§b/da createkit <nome> §7- Salva il tuo inventario come Kit");
                return true;
            }

            String sub = args[0].toLowerCase();
            if (sub.equals("create") && args.length >= 3) {
                String name = args[1];
                String world = args[2];
                arenas.put(name, new Arena(name, world));
                getConfig().set("arenas." + name + ".world", world);
                saveConfig();
                player.sendMessage("§aArena " + name + " registrata sul mondo " + world);
                return true;
            }
            if (sub.equals("createkit") && args.length >= 2) {
                String kitName = args[1];
                ItemStack[] items = player.getInventory().getContents();
                ItemStack[] armor = player.getInventory().getArmorContents();
                kits.put(kitName, new Kit(kitName, items, armor));
                
                // Salvataggio su config
                getConfig().set("kits." + kitName + ".items", items);
                getConfig().set("kits." + kitName + ".armor", armor);
                saveConfig();
                player.sendMessage("§aKit §e" + kitName + "§a salvato con il tuo inventario attuale!");
                return true;
            }

            if (args.length < 2) return true;
            Arena arena = arenas.get(args[1]);
            if (arena == null) {
                player.sendMessage("§cArena non trovata.");
                return true;
            }

            if (sub.equals("setspawn1")) {
                arena.spawn1 = player.getLocation();
                getConfig().set("arenas." + arena.name + ".spawn1", player.getLocation());
                saveConfig();
                player.sendMessage("§aSpawn 1 impostato!");
            } else if (sub.equals("setspawn2")) {
                arena.spawn2 = player.getLocation();
                getConfig().set("arenas." + arena.name + ".spawn2", player.getLocation());
                saveConfig();
                player.sendMessage("§aSpawn 2 impostato!");
            }
            return true;
        }

        return false;
    }

    // --- CODA AUTOMATICA ---
    private void checkQueue1v1() {
        if (queue1v1.size() >= 2) {
            Player p1 = Bukkit.getPlayer(queue1v1.remove(0));
            Player p2 = Bukkit.getPlayer(queue1v1.remove(0));
            Arena arena = findFreeArena();
            if (p1 != null && p2 != null && arena != null) {
                startMatch(arena, List.of(p1), List.of(p2), "PROPRIO_INVENTARIO");
            } else {
                if (p1 != null) queue1v1.add(p1.getUniqueId());
                if (p2 != null) queue1v1.add(p2.getUniqueId());
            }
        }
    }

    private void checkQueue2v2() {
        if (queue2v2.size() >= 4) {
            Arena arena = findFreeArena();
            if (arena == null) return;
            List<Player> t1 = new ArrayList<>();
            List<Player> t2 = new ArrayList<>();
            while (t1.size() < 2 && !queue2v2.isEmpty()) {
                Player p = Bukkit.getPlayer(queue2v2.remove(0));
                if (p != null) t1.add(p);
            }
            while (t2.size() < 2 && !queue2v2.isEmpty()) {
                Player p = Bukkit.getPlayer(queue2v2.remove(0));
                if (p != null) t2.add(p);
            }
            if (t1.size() == 2 && t2.size() == 2) {
                startMatch(arena, t1, t2, "PROPRIO_INVENTARIO");
            }
        }
    }

    private Arena findFreeArena() {
        for (Arena a : arenas.values()) {
            if (!a.active && !a.regenerating && a.spawn1 != null && a.spawn2 != null) return a;
        }
        return null;
    }

    // --- SISTEMA DELLE BELLISSIME GUI (INTERFACCE) ---
    private void openKitGUI(Player player) {
        Inventory gui = Bukkit.createInventory(null, 27, "§8Seleziona un Kit");
        
        // Sfondo decorativo in vetro grigio
        ItemStack glass = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta metaG = glass.getItemMeta();
        if (metaG != null) metaG.setDisplayName(" ");
        glass.setItemMeta(metaG);
        for (int i = 0; i < 27; i++) gui.setItem(i, glass);

        // Opzione Inventario Proprio
        ItemStack ownInv = new ItemStack(Material.CHEST);
        ItemMeta ownMeta = ownInv.getItemMeta();
        if (ownMeta != null) {
            ownMeta.setDisplayName("§e§lTuo Inventario");
            ownMeta.setLore(List.of("§7Combatti usando gli oggetti", "§7che hai attualmente addosso."));
            ownInv.setItemMeta(ownMeta);
        }
        gui.setItem(11, ownInv);

        // Opzioni Kit Predisposti
        ItemStack kitItem = new ItemStack(Material.NETHERITE_SWORD);
        ItemMeta kitMeta = kitItem.getItemMeta();
        if (kitMeta != null) {
            kitMeta.setDisplayName("§a§lKit Salvati");
            kitMeta.setLore(List.of("§7Scegli tra uno dei kit", "§7creati dagli amministratori."));
            kitItem.setItemMeta(kitMeta);
        }
        gui.setItem(15, kitItem);

        player.openInventory(gui);
    }

    private void openKitListGUI(Player player) {
        Inventory gui = Bukkit.createInventory(null, 45, "§8Scegli quale Kit usare");
        for (Kit kit : kits.values()) {
            ItemStack icon = new ItemStack(Material.SHULKER_BOX);
            ItemMeta m = icon.getItemMeta();
            if (m != null) {
                m.setDisplayName("§bKit: " + kit.name);
                m.setLore(List.of("§7Clicca per selezionare questo kit"));
                icon.setItemMeta(m);
            }
            gui.addItem(icon);
        }
        player.openInventory(gui);
    }

    private void openArenaGUI(Player player) {
        Inventory gui = Bukkit.createInventory(null, 27, "§8Seleziona l'Arena");
        for (Arena a : arenas.values()) {
            ItemStack item;
            String status;
            if (a.regenerating) {
                item = new ItemStack(Material.RED_TERRACOTTA);
                status = "§cIn Rigenerazione... (Lag-Free)";
            } else if (a.active) {
                item = new ItemStack(Material.YELLOW_TERRACOTTA);
                status = "§eIn Uso";
            } else {
                item = new ItemStack(Material.GREEN_TERRACOTTA);
                status = "§aDisponibile! Clicca per giocare";
            }

            ItemMeta m = item.getItemMeta();
            if (m != null) {
                m.setDisplayName("§6§l" + a.name);
                m.setLore(List.of("§7Mondo: " + a.worldName, "§7Stato: " + status));
                item.setItemMeta(m);
            }
            gui.addItem(item);
        }
        player.openInventory(gui);
    }

    @EventHandler
    public void onGuiClick(InventoryClickEvent e) {
        if (e.getView().getTitle().equals("§8Seleziona un Kit")) {
            e.setCancelled(true);
            Player p = (Player) e.getWhoClicked();
            PendingMatch pm = pendingMatches.get(p.getUniqueId());
            if (pm == null || e.getCurrentItem() == null) return;

            if (e.getSlot() == 11) {
                pm.selectedKit = "PROPRIO_INVENTARIO";
                openArenaGUI(p);
            } else if (e.getSlot() == 15) {
                openKitListGUI(p);
            }
        }
        else if (e.getView().getTitle().equals("§8Scegli quale Kit usare")) {
            e.setCancelled(true);
            Player p = (Player) e.getWhoClicked();
            PendingMatch pm = pendingMatches.get(p.getUniqueId());
            if (pm == null || e.getCurrentItem() == null) return;

            String kitName = e.getCurrentItem().getItemMeta().getDisplayName().replace("§bKit: ", "");
            pm.selectedKit = kitName;
            openArenaGUI(p);
        }
        else if (e.getView().getTitle().equals("§8Seleziona l'Arena")) {
            e.setCancelled(true);
            Player p = (Player) e.getWhoClicked();
            PendingMatch pm = pendingMatches.get(p.getUniqueId());
            if (pm == null || e.getCurrentItem() == null || e.getCurrentItem().getItemMeta() == null) return;

            String arenaName = e.getCurrentItem().getItemMeta().getDisplayName().substring(4); // Rimuove i colori grezzi
            Arena arena = arenas.get(arenaName);
            
            if (arena == null || arena.active || arena.regenerating) {
                p.sendMessage("§cArena non disponibile o in fase di caricamento.");
                return;
            }

            pendingMatches.remove(p.getUniqueId());
            p.closeInventory();
            startMatch(arena, pm.team1, pm.team2, pm.selectedKit);
        }
    }

    // --- LOGICA DI GIOCO (START E RESET ANTI-LAG) ---
    private void startMatch(Arena arena, List<Player> t1, List<Player> t2, String kitName) {
        arena.active = true;
        MatchSession session = new MatchSession(arena, t1, t2, kitName);
        activeMatches.add(session);

        // Distribuzione spawn e kit
        for (Player p : t1) {
            p.teleport(arena.spawn1);
            p.sendMessage("§aDuello iniziato nell'arena " + arena.name + "!");
            applyKitSetup(p, kitName);
        }
        for (Player p : t2) {
            p.teleport(arena.spawn2);
            p.sendMessage("§aDuello iniziato nell'arena " + arena.name + "!");
            applyKitSetup(p, kitName);
        }
    }

    private void applyKitSetup(Player p, String kitName) {
        if (!kitName.equals("PROPRIO_INVENTARIO") && kits.containsKey(kitName)) {
            // Backup inventario reale prima del match
            invBackups.put(p.getUniqueId(), p.getInventory().getContents());
            armorBackups.put(p.getUniqueId(), p.getInventory().getArmorContents());

            p.getInventory().clear();
            Kit kit = kits.get(kitName);
            p.getInventory().setContents(kit.items);
            p.getInventory().setArmorContents(kit.armor);
            p.sendMessage("§7Ti è stato equipaggiato il kit predisposto: §e" + kitName);
        }
    }

    private void endMatch(MatchSession session, List<Player> winners) {
        if (winners != null && !winners.isEmpty()) {
            Bukkit.broadcastMessage("§6[Duels] §e" + winners.get(0).getName() + " §aha vinto il duello!");
        }

        World spawnWorld = Bukkit.getWorld(getConfig().getString("spawn-world", "SpawnSMP"));
        Location fallback = (spawnWorld != null) ? spawnWorld.getSpawnLocation() : Bukkit.getWorlds().get(0).getSpawnLocation();

        // Ripristino inventari e teleport allo SpawnSMP
        List<Player> all = new ArrayList<>();
        all.addAll(session.team1);
        all.addAll(session.team2);

        for (Player p : all) {
            if (p.isOnline()) {
                p.teleport(fallback);
                if (invBackups.containsKey(p.getUniqueId())) {
                    p.getInventory().setContents(invBackups.remove(p.getUniqueId()));
                    p.getInventory().setArmorContents(armorBackups.remove(p.getUniqueId()));
                }
                p.sendMessage("§aSei stato riportato al mondo SpawnSMP.");
            }
        }

        activeMatches.remove(session);
        resetArenaWorld(session.arena);
    }

    // IL SEGRETO ANTI-LAG PER CPVP: Scarica la ram senza salvare su disco
    private void resetArenaWorld(Arena arena) {
        arena.regenerating = true;
        arena.active = false;

        World world = Bukkit.getWorld(arena.worldName);
        if (world != null) {
            // Espelle tutti i player rimasti prima del drop della mappa
            World spawnWorld = Bukkit.getWorld(getConfig().getString("spawn-world", "SpawnSMP"));
            Location fallback = (spawnWorld != null) ? spawnWorld.getSpawnLocation() : Bukkit.getWorlds().get(0).getSpawnLocation();
            for (Player p : world.getPlayers()) p.teleport(fallback);

            // Scarica esplicitamente SENZA SALVARE (false). Le modifiche in ram svaniscono
            Bukkit.unloadWorld(world, false);
        }

        // Ricarica il mondo pulito originario in asincrono differito di 1 secondo
        Bukkit.getScheduler().runTaskLater(this, () -> {
            Bukkit.createWorld(new WorldCreator(arena.worldName));
            arena.regenerating = false;
            getLogger().info("Arena " + arena.name + " rigenerata istantaneamente senza lag!");
        }, 20L);
    }

    // --- EVENTI DI MORTE E DISCONNESSIONE ---
    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        Player victim = e.getEntity();
        MatchSession session = getSessionOfPlayer(victim);
        if (session != null) {
            e.getDrops().clear(); // Evita loop o drop infiniti di kit nel mondo arena
            List<Player> winners = session.team1.contains(victim) ? session.team2 : session.team1;
            endMatch(session, winners);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Player leaver = e.getPlayer();
        queue1v1.remove(leaver.getUniqueId());
        queue2v2.remove(leaver.getUniqueId());
        MatchSession session = getSessionOfPlayer(leaver);
        if (session != null) {
            List<Player> winners = session.team1.contains(leaver) ? session.team2 : session.team1;
            endMatch(session, winners);
        }
    }

    private MatchSession getSessionOfPlayer(Player p) {
        for (MatchSession s : activeMatches) {
            if (s.team1.contains(p) || s.team2.contains(p)) return s;
        }
        return null;
    }

    // --- CARICAMENTO DATI ---
    private void loadData() {
        ConfigurationSection aSec = getConfig().getConfigurationSection("arenas");
        if (aSec != null) {
            for (String key : aSec.getKeys(false)) {
                Arena a = new Arena(key, getConfig().getString("arenas." + key + ".world"));
                a.spawn1 = (Location) getConfig().get("arenas." + key + ".spawn1");
                a.spawn2 = (Location) getConfig().get("arenas." + key + ".spawn2");
                arenas.put(key, a);
            }
        }
        ConfigurationSection kSec = getConfig().getConfigurationSection("kits");
        if (kSec != null) {
            for (String key : kSec.getKeys(false)) {
                List<?> itemsRaw = getConfig().getList("kits." + key + ".items");
                List<?> armorRaw = getConfig().getList("kits." + key + ".armor");
                ItemStack[] items = itemsRaw != null ? itemsRaw.toArray(new ItemStack[0]) : new ItemStack[0];
                ItemStack[] armor = armorRaw != null ? armorRaw.toArray(new ItemStack[0]) : new ItemStack[0];
                kits.put(key, new Kit(key, items, armor));
            }
        }
    }

    // --- CLASSI INTERNE ---
    private static class Arena {
        String name, worldName;
        Location spawn1, spawn2;
        boolean active = false;
        boolean regenerating = false;
        Arena(String name, String worldName) { this.name = name; this.worldName = worldName; }
    }

    private static class Kit {
        String name;
        ItemStack[] items;
        ItemStack[] armor;
        Kit(String name, ItemStack[] items, ItemStack[] armor) { this.name = name; this.items = items; this.armor = armor; }
    }

    private static class PendingMatch {
        List<Player> team1, team2;
        String selectedKit = "PROPRIO_INVENTARIO";
        PendingMatch(Player challenger, List<Player> t1, List<Player> t2, boolean is2v2) { this.team1 = t1; this.team2 = t2; }
    }

    private static class MatchSession {
        Arena arena;
        List<Player> team1, team2;
        String kitName;
        MatchSession(Arena arena, List<Player> t1, List<Player> t2, String kitName) { this.arena = arena; this.team1 = t1; this.team2 = t2; this.kitName = kitName; }
    }
}

