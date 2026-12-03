package pl.topserver.rewards.commands;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;

import java.util.Collections;
import java.util.List;

public class DynamicCommand extends Command {

    private CommandExecutor executor;
    private TabCompleter tabCompleter;

    public DynamicCommand(String name, CommandExecutor executor, TabCompleter tabCompleter) {
        super(name);
        this.executor = executor;
        this.tabCompleter = tabCompleter;
    }

    public void setExecutor(CommandExecutor executor) {
        this.executor = executor;
    }

    public void setTabCompleter(TabCompleter tabCompleter) {
        this.tabCompleter = tabCompleter;
    }

    @Override
    public boolean execute(CommandSender sender, String commandLabel, String[] args) {
        return executor.onCommand(sender, this, commandLabel, args);
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String alias, String[] args) {
        if (tabCompleter != null) {
            List<String> result = tabCompleter.onTabComplete(sender, this, alias, args);
            if (result != null) return result;
        }
        return Collections.emptyList();
    }
}
