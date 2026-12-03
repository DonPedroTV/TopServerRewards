package pl.topserver.rewards.commands;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.util.StringUtil;
import pl.topserver.rewards.TopServerRewards;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class TSTabCompleter implements TabCompleter {

    private final TopServerRewards plugin;

    public TSTabCompleter(TopServerRewards plugin) {
        this.plugin = plugin;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> completions = new ArrayList<>();
        String claimSub = plugin.getConfig().getString("commands.claim-sub", "odbierz");
        completions.add(claimSub);

        if (sender.hasPermission("topserver.admin")) {
            completions.add("reload");
        }

        if (sender.isOp()) {
            completions.add("klucz");
            completions.add("aktywuj");
        }

        if (args.length == 0) {
            return completions;
        }

        if (args.length == 1) {
            String input = args[0];
            List<String> filtered = new ArrayList<>();
            StringUtil.copyPartialMatches(input, completions, filtered);
            Collections.sort(filtered);
            return filtered;
        }

        return Collections.emptyList();
    }
}
