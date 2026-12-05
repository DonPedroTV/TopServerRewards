package pl.topserver.rewards;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.lang.reflect.Field;

import org.bstats.bukkit.Metrics;

import pl.topserver.rewards.commands.DynamicCommand;
import pl.topserver.rewards.commands.ReloadCommand;
import pl.topserver.rewards.commands.TSTabCompleter;
import pl.topserver.rewards.updater.ConfigUpdater;
import pl.topserver.rewards.updater.UpdateChecker;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;

public class TopServerRewards extends JavaPlugin {

    private String apiUrl;
    private String serverIp;
    private String mainCommandName;
    private Map<UUID, Long> cooldowns = new HashMap<>();
    private ReloadCommand reloadCommand;
    private UpdateChecker updateChecker;
    private static final long COOLDOWN_TIME = 5000;
    @Override
    public void onEnable() {
        saveDefaultConfig();

        new ConfigUpdater(this).update();

        loadConfigValues();

        // bStats metrics
        int pluginId = 29789;
        new Metrics(this, pluginId);

        reloadCommand = new ReloadCommand(this);

        registerCommands();

        // Sprawdzanie aktualizacji
        updateChecker = new UpdateChecker(this);
        updateChecker.start();

        getLogger().info("TopServerRewards zostal wlaczony!");
        getLogger().info("API URL: " + apiUrl);
        getLogger().info("Server IP: " + (serverIp.isEmpty() ? "NIE USTAWIONY!" : serverIp));

        if (serverIp.isEmpty()) {
            getLogger().warning("========================================");
            getLogger().warning("UWAGA: Nie ustawiono 'server-ip' w config.yml!");
            getLogger().warning("Plugin nie bedzie dzialal dopoki nie ustawisz IP serwera!");
            getLogger().warning("========================================");
        }

        if (!getConfig().getBoolean("rewards.enabled", true)) {
            getLogger().warning("Nagrody sa WYLACZONE w config.yml!");
        }
    }

    private void loadConfigValues() {
        apiUrl = getConfig().getString("api-url", "https://topserver.pl/api_rewards.php");
        serverIp = getConfig().getString("server-ip", "");
        mainCommandName = getConfig().getString("commands.main", "ts");
    }

    private void registerCommands() {
        TSTabCompleter tabCompleter = new TSTabCompleter(this);

        // Zawsze rejestruj komendę "ts" z plugin.yml (fallback / aliasy)
        PluginCommand tsCmd = getCommand("ts");
        if (tsCmd != null) {
            tsCmd.setExecutor(this);
            tsCmd.setTabCompleter(tabCompleter);
        }

        // Jeśli admin ustawił inną nazwę komendy, zarejestruj ją dynamicznie
        if (!mainCommandName.equalsIgnoreCase("ts")) {
            try {
                Field commandMapField = Bukkit.getServer().getClass().getDeclaredField("commandMap");
                commandMapField.setAccessible(true);
                CommandMap commandMap = (CommandMap) commandMapField.get(Bukkit.getServer());

                // Jeśli taka komenda już jest zarejestrowana przez inny plugin, nie nadpisujemy
                Command existing = commandMap.getCommand(mainCommandName);
                if (existing == null) {
                    DynamicCommand dynCmd = new DynamicCommand(mainCommandName, this, tabCompleter);
                    commandMap.register(getDescription().getName().toLowerCase(), dynCmd);
                    getLogger().info("Zarejestrowano dodatkowa komende: /" + mainCommandName);
                } else if (existing instanceof DynamicCommand dynExisting) {
                    // Nasza własna z poprzedniej rejestracji — zaktualizuj
                    dynExisting.setExecutor(this);
                    dynExisting.setTabCompleter(tabCompleter);
                } else {
                    getLogger().warning("Komenda /" + mainCommandName + " jest juz zajeta przez inny plugin!");
                }
            } catch (Exception e) {
                getLogger().severe("Nie udalo sie dynamicznie zarejestrowac komendy /" + mainCommandName + ": " + e.getMessage());
            }
        }
    }

    /**
     * Przeładowuje konfigurację pluginu.
     * Wywoływane przez ReloadCommand.
     */
    public void reloadPluginConfig() {
        reloadConfig();
        loadConfigValues();
        registerCommands();
        getLogger().info("Konfiguracja zostala przeladowana.");
    }

    @Override
    public void onDisable() {
        if (updateChecker != null) {
            updateChecker.stop();
        }
        getLogger().info("TopServerRewards zostal wylaczony!");
    }

    private String msg(String path) {
        String raw = getConfig().getString(path, "");
        if (raw == null || raw.isEmpty() || raw.equalsIgnoreCase("false"))
            return null;
        return ChatColor.translateAlternateColorCodes('&', raw);
    }

    private void send(Player player, String path) {
        String m = msg(path);
        if (m != null)
            player.sendMessage(m);
    }

    private void send(Player player, String path, String... replacements) {
        String m = msg(path);
        if (m == null)
            return;
        for (int i = 0; i + 1 < replacements.length; i += 2)
            m = m.replace(replacements[i], replacements[i + 1]);
        player.sendMessage(m);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        // Executor jest rejestrowany tylko dla naszych komend, więc nie filtrujemy po nazwie.

        if (args.length > 0 && args[0].equalsIgnoreCase("reload")) {
            reloadCommand.execute(sender);
            return true;
        }

        if (!(sender instanceof Player)) {
            sender.sendMessage(ChatColor.RED + "Ta komenda moze byc uzyta tylko przez gracza!");
            return true;
        }

        Player player = (Player) sender;

        if (args.length == 0) {
            showHelp(player);
            return true;
        }

        String claimSub = getConfig().getString("commands.claim-sub", "odbierz");
        if (args[0].equalsIgnoreCase(claimSub)) {
            claimReward(player);
        } else {
            showHelp(player);
        }
        return true;
    }

    private void showHelp(Player player) {
        String mainCmd = getConfig().getString("commands.main", "ts");
        String claimSub = getConfig().getString("commands.claim-sub", "odbierz");

        send(player, "messages.help.line-top");
        send(player, "messages.help.title");
        send(player, "messages.help.line-separator");
        send(player, "messages.help.usage", "{command}", "/" + mainCmd + " " + claimSub);
        send(player, "messages.help.vote-url");
        send(player, "messages.help.line-bottom");
    }

    private void claimReward(Player player) {
        if (!player.hasPermission("topserver.claim")) {
            send(player, "messages.no-permission");
            return;
        }

        UUID playerId = player.getUniqueId();
        long currentTime = System.currentTimeMillis();

        if (cooldowns.containsKey(playerId)) {
            long lastUse = cooldowns.get(playerId);
            if (currentTime - lastUse < COOLDOWN_TIME) {
                long timeLeft = (COOLDOWN_TIME - (currentTime - lastUse)) / 1000;
                send(player, "messages.cooldown", "{seconds}", String.valueOf(timeLeft));
                return;
            }
        }

        cooldowns.put(playerId, currentTime);

        if (serverIp.isEmpty()) {
            send(player, "messages.config-error");
            send(player, "messages.config-error-hint");
            return;
        }

        send(player, "messages.checking");

        String playerName = player.getName();
        String server = serverIp;

        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            try {
                JSONObject response = checkVote(playerName, server);
                Bukkit.getScheduler().runTask(this, () -> acceptVote(player, server, response));
            } catch (Exception e) {
                getLogger().severe("Blad sprawdzania glosu gracza " + playerName + ": " + e);
                Bukkit.getScheduler().runTask(this, () -> {
                    send(player, "messages.api-error");
                    send(player, "messages.api-error-hint");
                });
            }
        });
    }

    private void acceptVote(Player player, String server, JSONObject response) {
        if (!player.isOnline())
            return;

        if (!(response.get("voted") instanceof Boolean voted)) {
            getLogger().severe("Nieoczekiwana odpowiedz API: " + response);
            send(player, "messages.api-error");
            return;
        }
        if (!voted) {
            send(player, "messages.no-vote");
            return;
        }
        if (!(response.get("vote_id") instanceof Long voteId)) {
            getLogger().severe("Nieoczekiwana odpowiedz API: " + response);
            send(player, "messages.api-error");
            return;
        }
        if (!getConfig().getBoolean("rewards.enabled", true)) {
            send(player, "messages.rewards-disabled");
            return;
        }

        try {
            if (Boolean.TRUE.equals(response.get("previously_claimed"))
                    || !saveReceipt(server, player.getName(), voteId)) {
                send(player, "messages.already-claimed");
                return;
            }
        } catch (IOException | NumberFormatException e) {
            getLogger().severe("Blad zapisu odbioru nagrody gracza " + player.getName() + ": " + e);
            send(player, "messages.unexpected-error");
            return;
        }

        giveRewards(player);

        send(player, "messages.claimed.line-top");
        send(player, "messages.claimed.success");
        send(player, "messages.claimed.server", "{server}", server);
        send(player, "messages.claimed.thanks");
        send(player, "messages.claimed.line-bottom");

        if (getConfig().getBoolean("rewards.broadcast", true)) {
            String broadcastMsg = msg("messages.broadcast");
            if (broadcastMsg != null)
                Bukkit.broadcastMessage(broadcastMsg.replace("{player}", player.getName()));
        }
    }

    private boolean saveReceipt(String server, String playerName, long voteId) throws IOException {
        String id = (server + "/" + playerName).toLowerCase(Locale.ROOT);
        Path directory = getDataFolder().toPath().resolve("receipts");
        Path receipt = directory.resolve(UUID.nameUUIDFromBytes(id.getBytes(StandardCharsets.UTF_8)).toString());

        if (Files.exists(receipt) && Long.parseLong(Files.readString(receipt)) >= voteId)
            return false;

        Files.createDirectories(directory);
        Path temp = receipt.resolveSibling(receipt.getFileName() + ".tmp");
        Files.writeString(temp, Long.toString(voteId));
        Files.move(temp, receipt, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        return true;
    }

    private void giveRewards(Player player) {
        if (getConfig().getBoolean("rewards.items.enabled", true)) {
            for (String itemString : getConfig().getStringList("rewards.items.list")) {
                try {
                    String[] parts = itemString.split(":");
                    Material material = Material.valueOf(parts[0]);
                    int amount = parts.length > 1 ? Integer.parseInt(parts[1]) : 1;
                    player.getInventory().addItem(new ItemStack(material, amount)).values()
                            .forEach(rest -> player.getWorld().dropItem(player.getLocation(), rest));
                } catch (Exception e) {
                    getLogger().warning("Nieprawidlowy item: " + itemString);
                }
            }
        }

        if (getConfig().getBoolean("rewards.commands.enabled", false)) {
            for (String cmd : getConfig().getStringList("rewards.commands.list"))
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd.replace("{player}", player.getName()));
        }

        if (getConfig().getBoolean("rewards.money.enabled", false)) {
            double amount = getConfig().getDouble("rewards.money.amount", 100.0);
            send(player, "messages.money-received", "{amount}", String.valueOf(amount));
        }
    }

    private JSONObject checkVote(String playerName, String server) throws Exception {
        URL url = new URL(apiUrl + "?action=check&nick=" + URLEncoder.encode(playerName, StandardCharsets.UTF_8)
                + "&server_ip=" + URLEncoder.encode(server, StandardCharsets.UTF_8));
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(20000);
        conn.setRequestProperty("User-Agent", "TopServerRewards/" + getDescription().getVersion());

        if (conn.getResponseCode() != 200)
            throw new IOException("HTTP " + conn.getResponseCode());

        try (BufferedReader in = new BufferedReader(
                new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            return (JSONObject) new JSONParser().parse(in);
        }
    }
}
