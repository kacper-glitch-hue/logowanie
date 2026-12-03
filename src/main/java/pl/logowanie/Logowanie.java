package pl.logowanie;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.*;

public final class Logowanie extends JavaPlugin implements Listener {

    private static final class Stan {
        int sekundy;
        int proby;
        boolean zajety; // trwa liczenie hasha
    }

    private record Sesja(String ip, long doKiedy) {}

    /** Gracze, ktorzy jeszcze sie nie zalogowali. */
    private final Map<UUID, Stan> czekaja = new HashMap<>();
    private final Map<String, Sesja> sesje = new HashMap<>();
    private File plik;
    private YamlConfiguration dane;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        plik = new File(getDataFolder(), "konta.yml");
        dane = new YamlConfiguration();
        if (plik.exists()) {
            try {
                dane.load(plik);
            } catch (Exception e) {
                // uszkodzona baza: nie nadpisuj jej i nie wpuszczaj nikogo
                getLogger().severe("Nie mozna wczytac konta.yml! Zatrzymuje serwer. " + e.getMessage());
                Bukkit.shutdown();
                return;
            }
        }
        getServer().getPluginManager().registerEvents(this, this);
        Bukkit.getScheduler().runTaskTimer(this, this::tick, 20L, 20L);
        Bukkit.getOnlinePlayers().forEach(this::zablokuj);
    }

    // ---------------------------------------------------------------- dane

    private static String klucz(String nick) {
        return nick.toLowerCase(Locale.ROOT);
    }

    private String sciezka(Player p) {
        return "konta." + klucz(p.getName());
    }

    private static String ip(Player p) {
        return p.getAddress() == null ? "?" : p.getAddress().getAddress().getHostAddress();
    }

    /** UUID w wersji 4 = konto zweryfikowane przez Mojang (offline-mode daje wersje 3). */
    private static boolean zweryfikowany(Player p) {
        return p.getUniqueId().version() == 4;
    }

    private void zapisz() {
        try {
            dane.save(plik);
            List<String> premium = new ArrayList<>();
            var konta = dane.getConfigurationSection("konta");
            if (konta != null) {
                for (String n : konta.getKeys(false)) {
                    if (konta.getBoolean(n + ".premium")) premium.add(n);
                }
            }
            Files.write(new File(getDataFolder(), "premium.txt").toPath(), premium, StandardCharsets.UTF_8);
        } catch (IOException e) {
            getLogger().severe("Blad zapisu: " + e.getMessage());
        }
    }

    // ---------------------------------------------------------------- stan gracza

    private static Component c(String s) {
        return LegacyComponentSerializer.legacyAmpersand().deserialize(s);
    }

    private static void msg(CommandSender s, String tekst) {
        s.sendMessage(c("&8[&bLogowanie&8] &7" + tekst));
    }

    private boolean czeka(Player p) {
        return czekaja.containsKey(p.getUniqueId());
    }

    private void zablokuj(Player p) {
        czekaja.put(p.getUniqueId(), new Stan());
        p.closeInventory();
        if (getConfig().getBoolean("slepota")) {
            p.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, PotionEffect.INFINITE_DURATION, 0, false, false));
        }
        przypomnij(p);
    }

    private void wpusc(Player p, String info) {
        czekaja.remove(p.getUniqueId());
        if (getConfig().getBoolean("slepota")) p.removePotionEffect(PotionEffectType.BLINDNESS);
        p.clearTitle();
        msg(p, info);
    }

    private void przypomnij(Player p) {
        boolean ma = dane.contains(sciezka(p));
        String komenda = ma ? "/login <haslo>" : "/register <haslo> <haslo>";
        p.showTitle(Title.title(c(ma ? "&b&lZaloguj sie" : "&a&lZarejestruj sie"), c("&f" + komenda),
                Title.Times.times(Duration.ZERO, Duration.ofSeconds(3), Duration.ZERO)));
        int zostalo = getConfig().getInt("czas-na-logowanie") - czekaja.get(p.getUniqueId()).sekundy;
        p.sendActionBar(c("&7Wpisz &f" + komenda + " &8(&e" + zostalo + "s&8)"));
    }

    private void tick() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            Stan s = czekaja.get(p.getUniqueId());
            if (s == null) continue;
            if (++s.sekundy >= getConfig().getInt("czas-na-logowanie")) {
                p.kick(c("&cMinal czas na logowanie."));
            } else {
                przypomnij(p);
            }
        }
    }

    // ---------------------------------------------------------------- wejscie / wyjscie

    @EventHandler
    public void onPreLogin(AsyncPlayerPreLoginEvent e) {
        String nick = e.getName();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getName().equalsIgnoreCase(nick)) {
                e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, c("&cTen nick jest juz na serwerze."));
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        String zapisany = dane.getString(sciezka(p) + ".nick");
        if (zapisany != null && !zapisany.equals(p.getName())) {
            p.kick(c("&cWejdz z nickiem: &f" + zapisany));
            return;
        }
        czekaja.put(p.getUniqueId(), new Stan());
        if (dane.getBoolean(sciezka(p) + ".premium") && zweryfikowany(p)) {
            wpusc(p, "&aKonto premium - zalogowano automatycznie.");
            return;
        }
        Sesja s = sesje.get(klucz(p.getName()));
        if (s != null && s.ip().equals(ip(p)) && s.doKiedy() > System.currentTimeMillis()) {
            wpusc(p, "&aSesja przywrocona.");
            return;
        }
        zablokuj(p);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        int min = getConfig().getInt("sesja-minuty");
        if (czekaja.remove(p.getUniqueId()) == null && min > 0 && dane.contains(sciezka(p))) {
            sesje.put(klucz(p.getName()), new Sesja(ip(p), System.currentTimeMillis() + min * 60_000L));
        }
        p.removePotionEffect(PotionEffectType.BLINDNESS);
    }

    // ---------------------------------------------------------------- komendy

    /**
     * Komendy z haslem obslugujemy tutaj i anulujemy event,
     * dzieki temu serwer nie zapisuje hasel w logach.
     */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onCommandPre(PlayerCommandPreprocessEvent e) {
        String[] cz = e.getMessage().substring(1).trim().split("\\s+");
        String cmd = cz[0].toLowerCase(Locale.ROOT).replace("logowanie:", "");
        String[] a = Arrays.copyOfRange(cz, 1, cz.length);
        Player p = e.getPlayer();
        switch (cmd) {
            case "login", "l" -> login(p, a);
            case "register", "reg" -> register(p, a);
            case "premium" -> premium(p, a);
            case "changepassword", "zmienhaslo" -> zmienHaslo(p, a);
            case "logout" -> logout(p);
            default -> {
                if (czeka(p)) {
                    e.setCancelled(true);
                    msg(p, "&cNajpierw sie zaloguj.");
                }
                return;
            }
        }
        e.setCancelled(true);
    }

    /** Liczy hash poza watkiem glownym, wynik wraca na watek glowny. */
    private <T> void wTle(Player p, Stan s, java.util.function.Supplier<T> praca, java.util.function.Consumer<T> potem) {
        s.zajety = true;
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            T wynik = praca.get();
            Bukkit.getScheduler().runTask(this, () -> {
                s.zajety = false;
                if (p.isOnline() && czekaja.get(p.getUniqueId()) == s) potem.accept(wynik);
            });
        });
    }

    private void login(Player p, String[] a) {
        Stan s = czekaja.get(p.getUniqueId());
        if (s == null) { msg(p, "Jestes juz zalogowany."); return; }
        if (s.zajety) return;
        String hash = dane.getString(sciezka(p) + ".haslo");
        if (hash == null) { msg(p, "Najpierw: &f/register <haslo> <haslo>"); return; }
        if (a.length != 1) { msg(p, "Uzycie: &f/login <haslo>"); return; }
        wTle(p, s, () -> Hasla.sprawdz(a[0], hash), ok -> {
            if (ok) {
                wpusc(p, "&aZalogowano!");
            } else if (++s.proby >= getConfig().getInt("max-prob")) {
                p.kick(c("&cZa duzo blednych hasel."));
            } else {
                msg(p, "&cZle haslo!");
            }
        });
    }

    private boolean slabe(Player p, String haslo) {
        int min = getConfig().getInt("min-dlugosc-hasla");
        if (haslo.length() < min || haslo.length() > 64) {
            msg(p, "&cHaslo musi miec od " + min + " do 64 znakow.");
            return true;
        }
        if (haslo.equalsIgnoreCase(p.getName())) {
            msg(p, "&cHaslo nie moze byc nickiem.");
            return true;
        }
        return false;
    }

    private void register(Player p, String[] a) {
        Stan s = czekaja.get(p.getUniqueId());
        if (s == null || dane.contains(sciezka(p))) { msg(p, "Masz juz konto."); return; }
        if (s.zajety) return;
        if (a.length != 2) { msg(p, "Uzycie: &f/register <haslo> <haslo>"); return; }
        if (!a[0].equals(a[1])) { msg(p, "&cHasla sie roznia."); return; }
        if (slabe(p, a[0])) return;

        int limit = getConfig().getInt("max-kont-na-ip");
        var konta = dane.getConfigurationSection("konta");
        if (limit > 0 && konta != null) {
            long ile = konta.getKeys(false).stream().filter(n -> ip(p).equals(konta.getString(n + ".ip"))).count();
            if (ile >= limit) { msg(p, "&cZa duzo kont z tego IP."); return; }
        }
        wTle(p, s, () -> Hasla.hash(a[0]), hash -> {
            dane.set(sciezka(p) + ".nick", p.getName());
            dane.set(sciezka(p) + ".haslo", hash);
            dane.set(sciezka(p) + ".ip", ip(p));
            zapisz();
            wpusc(p, "&aZarejestrowano i zalogowano!");
        });
    }

    private void zmienHaslo(Player p, String[] a) {
        if (czeka(p)) { msg(p, "&cNajpierw sie zaloguj."); return; }
        String hash = dane.getString(sciezka(p) + ".haslo");
        if (hash == null || a.length != 2) { msg(p, "Uzycie: &f/changepassword <stare> <nowe>"); return; }
        if (slabe(p, a[1])) return;
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            String nowy = Hasla.sprawdz(a[0], hash) ? Hasla.hash(a[1]) : null;
            Bukkit.getScheduler().runTask(this, () -> {
                if (nowy == null) { msg(p, "&cStare haslo jest zle."); return; }
                dane.set(sciezka(p) + ".haslo", nowy);
                sesje.remove(klucz(p.getName()));
                zapisz();
                msg(p, "&aHaslo zmienione.");
            });
        });
    }

    private void premium(Player p, String[] a) {
        if (czeka(p)) { msg(p, "&cNajpierw sie zaloguj."); return; }
        String hash = dane.getString(sciezka(p) + ".haslo");
        if (hash == null) { msg(p, "&cNie masz konta."); return; }
        if (a.length != 1) {
            msg(p, "Uzycie: &f/premium <haslo>");
            msg(p, "&cWlaczaj TYLKO jesli masz kupione Minecraft, inaczej nie wejdziesz na serwer!");
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            boolean ok = Hasla.sprawdz(a[0], hash);
            Bukkit.getScheduler().runTask(this, () -> {
                if (!ok) { msg(p, "&cZle haslo."); return; }
                boolean wlacz = !dane.getBoolean(sciezka(p) + ".premium");
                dane.set(sciezka(p) + ".premium", wlacz);
                zapisz();
                msg(p, wlacz ? "&aPremium wlaczone. Dziala od nastepnego wejscia." : "&ePremium wylaczone.");
            });
        });
    }

    private void logout(Player p) {
        if (czeka(p)) return;
        sesje.remove(klucz(p.getName()));
        zablokuj(p);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!command.getName().equals("alogin")) return true;
        if (args.length != 2 || !dane.contains("konta." + klucz(args[1]))) {
            msg(sender, "/alogin <usun|premiumoff> <nick> (konto musi istniec)");
            return true;
        }
        String nick = klucz(args[1]);
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "usun" -> dane.set("konta." + nick, null);
            case "premiumoff" -> dane.set("konta." + nick + ".premium", false);
            default -> { msg(sender, "Nieznana opcja."); return true; }
        }
        zapisz();
        Player online = Bukkit.getPlayerExact(args[1]);
        if (online != null) online.kick(c("&eTwoje konto zostalo zmienione przez admina."));
        sesje.remove(nick); // po kicku, bo wyjscie tworzy sesje
        msg(sender, "&aGotowe.");
        return true;
    }

    // ---------------------------------------------------------------- blokady

    private void blokuj(Player p, Cancellable e) {
        if (czeka(p)) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        if (!czeka(e.getPlayer())) return;
        Location z = e.getFrom();
        Location na = e.getTo();
        // mozna sie rozgladac i spadac, nie mozna chodzic ani skakac
        if (z.getX() != na.getX() || z.getZ() != na.getZ() || na.getY() > z.getY()) {
            Location stop = z.clone();
            stop.setYaw(na.getYaw());
            stop.setPitch(na.getPitch());
            e.setTo(stop);
        }
    }

    @EventHandler public void onChat(AsyncChatEvent e) {
        if (czeka(e.getPlayer())) {
            e.setCancelled(true);
            msg(e.getPlayer(), "&cNajpierw sie zaloguj.");
        }
    }
    @EventHandler public void onBreak(BlockBreakEvent e) { blokuj(e.getPlayer(), e); }
    @EventHandler public void onPlace(BlockPlaceEvent e) { blokuj(e.getPlayer(), e); }
    @EventHandler public void onInteract(PlayerInteractEvent e) { if (czeka(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void onInteractEntity(PlayerInteractEntityEvent e) { blokuj(e.getPlayer(), e); }
    @EventHandler public void onInteractAtEntity(PlayerInteractAtEntityEvent e) { blokuj(e.getPlayer(), e); }
    @EventHandler public void onDrop(PlayerDropItemEvent e) { blokuj(e.getPlayer(), e); }
    @EventHandler public void onSwap(PlayerSwapHandItemsEvent e) { blokuj(e.getPlayer(), e); }
    @EventHandler public void onPortal(PlayerPortalEvent e) { blokuj(e.getPlayer(), e); }
    @EventHandler public void onClick(InventoryClickEvent e) { if (e.getWhoClicked() instanceof Player p) blokuj(p, e); }
    @EventHandler public void onOpen(InventoryOpenEvent e) { if (e.getPlayer() instanceof Player p) blokuj(p, e); }
    @EventHandler public void onPickup(EntityPickupItemEvent e) { if (e.getEntity() instanceof Player p) blokuj(p, e); }
    @EventHandler public void onDamage(EntityDamageEvent e) { if (e.getEntity() instanceof Player p) blokuj(p, e); }
    @EventHandler public void onAttack(EntityDamageByEntityEvent e) { if (e.getDamager() instanceof Player p) blokuj(p, e); }
    @EventHandler public void onFood(FoodLevelChangeEvent e) { if (e.getEntity() instanceof Player p) blokuj(p, e); }
    @EventHandler public void onTarget(EntityTargetEvent e) { if (e.getTarget() instanceof Player p) blokuj(p, e); }
}
