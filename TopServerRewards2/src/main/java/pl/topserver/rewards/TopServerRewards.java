package pl.topserver.rewards;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerListPingEvent;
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
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;

public class TopServerRewards extends JavaPlugin implements Listener {

    private String apiUrl;
    private String serverIp;
    private String mainCommandName;
    private Map<UUID, Long> cooldowns = new HashMap<>();
    private ReloadCommand reloadCommand;
    private UpdateChecker updateChecker;
    private static final long COOLDOWN_TIME = 5000;
    private static final String API_URL = "https://topserver.pl/api_rewards.php";
    private static final long PROOF_TIME_NANOS = 180_000_000_000L;
    private volatile String apiKey;
    private volatile String proof;
    private volatile long proofUntil;
    private String pendingKey;
    private boolean activating;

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
        Bukkit.getPluginManager().registerEvents(this, this);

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

        if (apiKey.isEmpty()) {
            getLogger().warning("Brak klucza API! Wpisz /ts klucz, aby go wygenerowac.");
        }

        if (!getConfig().getBoolean("rewards.enabled", true)) {
            getLogger().warning("Nagrody sa WYLACZONE w config.yml!");
        }
    }

    private void loadConfigValues() {
        apiUrl = getConfig().getString("api-url", API_URL);
        apiKey = getConfig().getString("api-key");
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

    @EventHandler
    public void onPing(ServerListPingEvent event) {
        String code = proof;
        if (code != null && System.nanoTime() < proofUntil)
            event.setMotd(code);
    }

    private void generateKey(CommandSender sender) {
        if (pendingKey == null) {
            byte[] bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
            pendingKey = HexFormat.of().formatHex(bytes);
        }
        activateKey(sender, pendingKey);
    }

    private void activateKey(CommandSender sender, String key) {
        if (activating) {
            sender.sendMessage(ChatColor.RED + "Aktywacja juz trwa.");
            return;
        }
        if (serverIp.isEmpty() || !key.matches("[a-f0-9]{64}")) {
            sender.sendMessage(ChatColor.RED + "Ustaw server-ip w config.yml i wpisz /ts klucz.");
            return;
        }

        activating = true;
        sender.sendMessage(ChatColor.YELLOW + "Sprawdzam serwer. Kod TS zastapi MOTD na maksymalnie 3 minuty.");

        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            String error = requestActivation(key);
            Bukkit.getScheduler().runTask(this, () -> {
                activating = false;
                if (error != null) {
                    sender.sendMessage(ChatColor.RED + "Aktywacja nieudana: " + error + " Ponow za chwile.");
                    return;
                }
                proof = null;
                pendingKey = null;
                reloadConfig();
                getConfig().set("api-key", key);
                saveConfig();
                loadConfigValues();
                sender.sendMessage(ChatColor.GREEN + "Klucz aktywny i zapisany w config.yml.");
            });
        });
    }

    private String requestActivation(String key) {
        try {
            JSONObject challenge = makeApiRequest("challenge", "Admin", null, key);
            if (challenge == null)
                return "Brak odpowiedzi API.";
            if (!(challenge.get("proof") instanceof String code) || !code.matches("TS-[a-f0-9]{32}"))
                return String.valueOf(challenge.get("error"));

            proofUntil = System.nanoTime() + PROOF_TIME_NANOS;
            proof = code;

            JSONObject activation = makeApiRequest("activate", "Admin", null, key);
            if (activation == null)
                return "Brak odpowiedzi API.";
            if (!Boolean.TRUE.equals(activation.get("active")))
                return String.valueOf(activation.get("error"));
            return null;
        } catch (Exception e) {
            getLogger().severe("Blad aktywacji klucza: " + e.getMessage());
            return "Blad polaczenia.";
        }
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

        if (args.length > 0 && (args[0].equalsIgnoreCase("klucz") || args[0].equalsIgnoreCase("aktywuj"))) {
            if (!sender.isOp()) {
                sender.sendMessage(ChatColor.RED + "Komenda tylko dla operatora.");
                return true;
            }
            if (args[0].equalsIgnoreCase("klucz")) {
                generateKey(sender);
            } else {
                reloadConfig();
                loadConfigValues();
                activateKey(sender, apiKey);
            }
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

        if (apiKey.isEmpty()) {
            send(player, "messages.no-api-key");
            return;
        }

        send(player, "messages.checking");

        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            try {
                String playerName = player.getName();

                JSONObject checkResponse = makeApiRequest("check", playerName, null, apiKey);
                if (checkResponse == null) {
                    send(player, "messages.api-error");
                    send(player, "messages.api-error-hint");
                    return;
                }

                boolean success = (boolean) checkResponse.get("success");
                if (!success) {
                    String error = (String) checkResponse.getOrDefault("error", "Nieznany blad");
                    send(player, "messages.api-fail", "{error}", error);
                    return;
                }

                boolean hasReward = (boolean) checkResponse.getOrDefault("has_reward", false);
                if (!hasReward) {
                    String apiMessage = (String) checkResponse.getOrDefault("message", "");
                    String noRewardMsg = msg("messages.no-reward");
                    if (noRewardMsg != null)
                        player.sendMessage(noRewardMsg.replace("{api_message}", apiMessage));
                    send(player, "messages.no-reward-hint");
                    return;
                }

                long voteId = ((Number) checkResponse.get("vote_id")).longValue();
                String serverName = (String) checkResponse.get("server_name");

                JSONObject claimResponse = makeApiRequest("claim", playerName, voteId, apiKey);
                if (claimResponse == null) {
                    send(player, "messages.claim-error");
                    return;
                }

                boolean claimSuccess = (boolean) claimResponse.get("success");

                if (claimSuccess) {
                    Bukkit.getScheduler().runTask(this, () -> {
                        giveRewards(player);

                        send(player, "messages.claimed.line-top");
                        send(player, "messages.claimed.success");
                        send(player, "messages.claimed.server", "{server}", serverName);
                        send(player, "messages.claimed.thanks");
                        send(player, "messages.claimed.line-bottom");

                        if (getConfig().getBoolean("rewards.broadcast", true)) {
                            String broadcastMsg = msg("messages.broadcast");
                            if (broadcastMsg != null)
                                Bukkit.broadcastMessage(broadcastMsg.replace("{player}", player.getName()));
                        }
                    });
                } else {
                    String error = (String) claimResponse.getOrDefault("error", "Nieznany blad");
                    send(player, "messages.claim-fail", "{error}", error);
                }

            } catch (Exception e) {
                send(player, "messages.unexpected-error");
                getLogger().severe("Blad podczas odbierania nagrody dla " + player.getName() + ": " + e.getMessage());
                e.printStackTrace();
            }
        });
    }

    private void giveRewards(Player player) {
        if (!getConfig().getBoolean("rewards.enabled", true)) {
            send(player, "messages.rewards-disabled");
            return;
        }

        if (getConfig().getBoolean("rewards.items.enabled", true)) {
            for (String itemString : getConfig().getStringList("rewards.items.list")) {
                try {
                    String[] parts = itemString.split(":");
                    Material material = Material.valueOf(parts[0]);
                    int amount = parts.length > 1 ? Integer.parseInt(parts[1]) : 1;
                    player.getInventory().addItem(new ItemStack(material, amount));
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

    private JSONObject makeApiRequest(String action, String playerName, Long voteId, String key) throws Exception {
        if (!apiUrl.equals(API_URL))
            throw new IllegalStateException("Niepoprawny api-url, ustaw " + API_URL);

        StringBuilder urlBuilder = new StringBuilder(apiUrl);
        urlBuilder.append("?action=").append(action);
        urlBuilder.append("&nick=").append(URLEncoder.encode(playerName, StandardCharsets.UTF_8.toString()));
        urlBuilder.append("&server_ip=").append(URLEncoder.encode(serverIp, StandardCharsets.UTF_8.toString()));
        if (voteId != null)
            urlBuilder.append("&vote_id=").append(voteId);

        URL url = new URL(urlBuilder.toString());
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setRequestMethod(action.equals("check") ? "GET" : "POST");
        conn.setRequestProperty("X-TopServer-Key", key);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(5000);
        conn.setRequestProperty("User-Agent", "TopServerRewards/" + getDescription().getVersion());

        if (conn.getResponseCode() == 200) {
            BufferedReader in = new BufferedReader(new InputStreamReader(conn.getInputStream()));
            StringBuilder response = new StringBuilder();
            String line;
            while ((line = in.readLine()) != null)
                response.append(line);
            in.close();
            return (JSONObject) new JSONParser().parse(response.toString());
        }

        return null;
    }
}