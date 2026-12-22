package net.tfminecraft.geigercounters.commands;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import net.tfminecraft.geigercounters.config.GeigerConfiguration;
import net.tfminecraft.geigercounters.config.GeigerConfiguration.HuntMode;
import net.tfminecraft.geigercounters.handlers.SourceHandler;
import net.tfminecraft.geigercounters.managers.GeigerManager;
import net.tfminecraft.geigercounters.utils.Hunters;
import net.tfminecraft.geigercounters.utils.Utils;
import net.tfminecraft.tlibs.feedback.Arg;
import net.tfminecraft.tlibs.feedback.MessageType;
import net.tfminecraft.tlibs.feedback.PluginMessages;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

// ====================================
// Admin command handler:
// /geiger <locate [player]|move <player> [x z]|mode [player|global]|limits <player>|resetlimits <player>|droplist [name]|reload>
// In global mode locate and move act on the shared source: /geiger locate, /geiger move [x z]
// ====================================
public class GeigerCommand implements CommandExecutor, TabCompleter, Listener {

    private static final List<String> SUBCOMMANDS = Arrays.asList("locate", "move", "mode", "limits", "resetlimits", "droplist", "reload");

    private final GeigerManager manager;
    private final Map<UUID, String> knownNames = new LinkedHashMap<>();

    public GeigerCommand(GeigerManager manager, OfflinePlayer[] knownPlayers) {
        this.manager = manager;
        for (OfflinePlayer player : knownPlayers) {
            if (player.getName() != null && player.hasPlayedBefore()) {
                knownNames.put(player.getUniqueId(), player.getName());
            }
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        knownNames.put(player.getUniqueId(), player.getName());
    }

    private PluginMessages messages() {
        return manager.getConfiguration().getMessages();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            sendUsage(sender);
            return true;
        }

        switch (args[0].toLowerCase()) {
            case "locate":
                handleLocate(sender, args);
                return true;
            case "move":
                handleMove(sender, args);
                return true;
            case "mode":
                handleMode(sender, args);
                return true;
            // Singular spellings are aliases - both read naturally
            case "limit":
            case "limits":
                handleLimits(sender, args);
                return true;
            case "resetlimit":
            case "resetlimits":
                handleResetLimits(sender, args);
                return true;
            case "droplist":
                handleDropList(sender, args);
                return true;
            case "reload":
                handleReload(sender);
                return true;
            default:
                sendUsage(sender);
                return true;
        }
    }

    // /geiger locate          -> the sender's own source
    // /geiger locate <player> -> that player's current character's source
    private void handleLocate(CommandSender sender, String[] args) {
        if (isGlobal()) {
            locateShared(sender);
            return;
        }
        if (args.length > 2 || (args.length == 1 && !(sender instanceof Player))) {
            messages().send(sender, "admin.locate-usage", MessageType.USAGE);
            return;
        }

        Player target = args.length == 2 ? onlineTarget(sender, args[1]) : (Player) sender;
        UUID hunter = target == null ? null : hunterOf(sender, target);
        if (hunter == null) {
            return;
        }

        if (manager.getSourceHandler().isPlacing(hunter)) {
            messages().send(sender, "admin.source-relocating", MessageType.STAFF, Arg.text("player", target.getName()));
            return;
        }

        Location source = manager.getSourceHandler().getSource(hunter);
        if (source == null) {
            messages().send(sender, "admin.no-source", MessageType.STAFF, Arg.text("player", target.getName()));
            return;
        }

        messages().send(sender, "admin.source-located", MessageType.STAFF,
            Arg.text("player", target.getName()),
            Arg.text("x", source.getBlockX()),
            Arg.text("y", source.getBlockY()),
            Arg.text("z", source.getBlockZ()),
            Arg.text("world", source.getWorld().getName()));
    }

    // /geiger move <player>         -> clear it; a new one is placed near them on their next hold
    // /geiger move <player> <x> <z> -> buried under these coordinates
    private void handleMove(CommandSender sender, String[] args) {
        if (isGlobal()) {
            moveShared(sender, args);
            return;
        }
        if (args.length != 2 && args.length != 4) {
            messages().send(sender, "admin.move-usage", MessageType.USAGE);
            return;
        }

        double[] coords = args.length == 4 ? parseCoordinates(sender, args[2], args[3]) : null;
        if (args.length == 4 && coords == null) {
            return;
        }

        Player target = onlineTarget(sender, args[1]);
        UUID hunter = target == null ? null : hunterOf(sender, target);
        if (hunter == null) {
            return;
        }

        if (args.length == 2) {
            manager.getSourceHandler().clear(hunter);
            messages().send(sender, "admin.move-cleared", MessageType.STAFF, Arg.text("player", target.getName()));
            return;
        }

        String name = target.getName();
        manager.getSourceHandler().placeAt(hunter, coords[0], coords[1])
            .thenAccept(location -> sendNewLocation(sender, name, location));
    }

    // The X and Z typed, or null after telling the sender they are not numbers
    private double[] parseCoordinates(CommandSender sender, String rawX, String rawZ) {
        try {
            double x = Double.parseDouble(rawX);
            double z = Double.parseDouble(rawZ);
            if (!Double.isFinite(x) || !Double.isFinite(z)) {
                throw new NumberFormatException("Coordinates must be finite");
            }
            return new double[] {x, z};
        } catch (NumberFormatException e) {
            messages().send(sender, "admin.move-invalid-coords", MessageType.ERROR);
            return null;
        }
    }

    private boolean isGlobal() {
        return manager.getConfiguration().getHuntMode() == HuntMode.GLOBAL;
    }

    // /geiger locate in global mode -> the shared source, whoever asks
    private void locateShared(CommandSender sender) {
        SourceHandler sources = manager.getSourceHandler();
        if (sources.isPlacing(SourceHandler.SHARED)) {
            messages().send(sender, "admin.shared-source-relocating", MessageType.STAFF);
            return;
        }

        Location source = sources.getSource(SourceHandler.SHARED);
        if (source == null) {
            messages().send(sender, "admin.shared-no-source", MessageType.STAFF);
            return;
        }

        messages().send(sender, "admin.shared-source-located", MessageType.STAFF,
            Arg.text("x", source.getBlockX()),
            Arg.text("y", source.getBlockY()),
            Arg.text("z", source.getBlockZ()),
            Arg.text("world", source.getWorld().getName()));
    }

    // /geiger move       -> clear the shared source; a new one is buried on the next hold
    // /geiger move <x z> -> bury it under these coordinates
    private void moveShared(CommandSender sender, String[] args) {
        if (args.length != 1 && args.length != 3) {
            messages().send(sender, "admin.shared-move-usage", MessageType.USAGE);
            return;
        }

        if (args.length == 1) {
            manager.getSourceHandler().clear(SourceHandler.SHARED);
            messages().send(sender, "admin.shared-move-cleared", MessageType.STAFF);
            return;
        }

        double[] coords = parseCoordinates(sender, args[1], args[2]);
        if (coords == null) {
            return;
        }
        manager.getSourceHandler().placeAt(SourceHandler.SHARED, coords[0], coords[1])
            .thenAccept(location -> sendSharedLocation(sender, location));
    }

    private void sendSharedLocation(CommandSender sender, Location source) {
        if (source == null) {
            messages().send(sender, "admin.move-failed", MessageType.ERROR);
            return;
        }

        messages().send(sender, "admin.shared-move-success", MessageType.STAFF,
            Arg.text("x", source.getBlockX()),
            Arg.text("y", source.getBlockY()),
            Arg.text("z", source.getBlockZ()));
    }

    // /geiger mode        -> which mode is in use
    // /geiger mode <mode> -> switch to it, saved to config.yml. Each mode keeps
    //                        its own sources, so switching back resumes them.
    private void handleMode(CommandSender sender, String[] args) {
        if (args.length == 1) {
            messages().send(sender, "admin.mode-current", MessageType.STAFF,
                Arg.text("mode", manager.getConfiguration().getHuntMode().key()));
            return;
        }

        HuntMode mode = args.length == 2 ? HuntMode.parse(args[1]) : null;
        if (mode == null) {
            messages().send(sender, "admin.mode-usage", MessageType.USAGE);
            return;
        }

        manager.getPlugin().getConfig().set("source.mode", mode.key());
        manager.getPlugin().saveConfig();
        manager.reload();

        messages().send(sender, "admin.mode-changed", MessageType.STAFF, Arg.text("mode", mode.key()));
        warnAboutMessageFiles(sender);
    }

    // Sources belong to characters, so the target has to be online to know which one
    private Player onlineTarget(CommandSender sender, String name) {
        Player target = Bukkit.getPlayerExact(name);
        if (target == null) {
            messages().send(sender, "admin.player-offline", MessageType.ERROR, Arg.text("player", name));
        }
        return target;
    }

    private UUID hunterOf(CommandSender sender, Player target) {
        Optional<UUID> hunter = Hunters.of(target);
        if (hunter.isEmpty()) {
            messages().send(sender, "admin.no-character", MessageType.ERROR, Arg.text("player", target.getName()));
            return null;
        }
        return hunter.get();
    }

    // Called once the chunk load behind the move has resolved
    private void sendNewLocation(CommandSender sender, String name, Location source) {
        if (source == null) {
            messages().send(sender, "admin.move-failed", MessageType.ERROR);
            return;
        }

        messages().send(sender, "admin.move-success", MessageType.STAFF,
            Arg.text("player", name),
            Arg.text("x", source.getBlockX()),
            Arg.text("y", source.getBlockY()),
            Arg.text("z", source.getBlockZ()));
    }

    // /geiger limits <player> -> how many collections that player has left
    private void handleLimits(CommandSender sender, String[] args) {
        if (args.length != 2) {
            messages().send(sender, "admin.limits-usage", MessageType.USAGE);
            return;
        }

        if (!manager.getConfiguration().isLimitEnabled()) {
            messages().send(sender, "admin.limits-disabled", MessageType.STAFF);
            return;
        }

        OfflinePlayer target = resolvePlayer(sender, args[1]);
        if (target == null) {
            return;
        }

        int remaining = manager.getDropLimitManager().getRemaining(target.getUniqueId());
        int max = manager.getConfiguration().getLimitDrops();
        String window = Utils.formatDuration(manager.getConfiguration().getLimitWindowMillis());

        messages().send(sender, "admin.limits-status", MessageType.STAFF,
            Arg.text("player", args[1]),
            Arg.text("remaining", remaining),
            Arg.text("max", max),
            Arg.text("window", window));

        if (remaining == 0) {
            long wait = manager.getDropLimitManager().getMillisUntilNextDrop(target.getUniqueId());
            messages().send(sender, "admin.limits-next-drop", MessageType.STAFF,
                Arg.text("time", Utils.formatDuration(wait)));
        }
    }

    // /geiger resetlimits <player> -> clear that player's collection history
    private void handleResetLimits(CommandSender sender, String[] args) {
        if (args.length != 2) {
            messages().send(sender, "admin.resetlimits-usage", MessageType.USAGE);
            return;
        }

        OfflinePlayer target = resolvePlayer(sender, args[1]);
        if (target == null) {
            return;
        }

        manager.getDropLimitManager().reset(target.getUniqueId());
        messages().send(sender, "admin.resetlimits-success", MessageType.STAFF, Arg.text("player", args[1]));
    }

    // Offline lookup so limits can be inspected while the player is away
    @SuppressWarnings("deprecation")
    private OfflinePlayer resolvePlayer(CommandSender sender, String name) {
        OfflinePlayer target = Bukkit.getOfflinePlayer(name);
        if (!target.hasPlayedBefore() && !target.isOnline()) {
            messages().send(sender, "admin.unknown-player", MessageType.ERROR, Arg.text("player", name));
            return null;
        }
        return target;
    }

    // /geiger droplist        -> which list is active, and which exist
    // /geiger droplist <name> -> switch to that list, saved to config.yml
    private void handleDropList(CommandSender sender, String[] args) {
        GeigerConfiguration config = manager.getConfiguration();
        String available = String.join(", ", config.getDropListNames());

        if (args.length == 1) {
            messages().send(sender, "admin.droplist-current", MessageType.STAFF,
                Arg.text("list", config.getActiveDropList()),
                Arg.text("lists", available));
            return;
        }

        if (args.length != 2) {
            messages().send(sender, "admin.droplist-usage", MessageType.USAGE);
            return;
        }

        String name = args[1];
        if (!config.getDropListNames().contains(name)) {
            messages().send(sender, "admin.droplist-unknown", MessageType.ERROR,
                Arg.text("list", name),
                Arg.text("lists", available));
            return;
        }

        manager.getPlugin().getConfig().set("drops.active-list", name);
        manager.getPlugin().saveConfig();
        manager.reload();

        messages().send(sender, "admin.droplist-changed", MessageType.STAFF, Arg.text("list", name));
        warnAboutMessageFiles(sender);
    }

    private void handleReload(CommandSender sender) {
        manager.reload();
        messages().send(sender, "admin.reloaded", MessageType.STAFF);
        warnAboutMessageFiles(sender);
    }

    // A message file that is broken still counts as reloaded, so say so
    private void warnAboutMessageFiles(CommandSender sender) {
        int problems = messages().problems().size();
        if (problems > 0) {
            messages().send(sender, "admin.reload-problems", MessageType.STAFF, Arg.text("count", problems));
        }
    }

    private void sendUsage(CommandSender sender) {
        messages().send(sender, "admin.usage", MessageType.USAGE);
    }

    // ====================================
    // Suggest coordinates worth typing: where the sender is standing, and the
    // corners of the configured search area, on the X axis or the Z.
    // ====================================
    private List<String> completeCoordinate(CommandSender sender, String[] args, boolean isX) {
        String typed = args[args.length - 1];

        List<String> suggestions = new ArrayList<>();

        if (sender instanceof Player) {
            Location location = ((Player) sender).getLocation();
            suggestions.add(String.valueOf(isX ? location.getBlockX() : location.getBlockZ()));
        }

        GeigerConfiguration config = manager.getConfiguration();
        suggestions.add(formatCoordinate(isX ? config.getMinX() : config.getMinZ()));
        suggestions.add(formatCoordinate(isX ? config.getMaxX() : config.getMaxZ()));

        List<String> matches = new ArrayList<>();
        for (String suggestion : suggestions) {
            if (suggestion.startsWith(typed) && !matches.contains(suggestion)) {
                matches.add(suggestion);
            }
        }
        return matches;
    }

    // Whole blocks read better in a command than 1000.0
    private static String formatCoordinate(double value) {
        return String.valueOf((long) Math.floor(value));
    }

    private static boolean takesPlayer(String argument) {
        return argument.equalsIgnoreCase("locate") || argument.equalsIgnoreCase("move")
            || argument.equalsIgnoreCase("limit") || argument.equalsIgnoreCase("limits")
            || argument.equalsIgnoreCase("resetlimit") || argument.equalsIgnoreCase("resetlimits");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 0) return List.of();
        if (args.length == 1) {
            List<String> matches = new ArrayList<>();
            for (String sub : SUBCOMMANDS) {
                if (sub.startsWith(args[0].toLowerCase())) {
                    matches.add(sub);
                }
            }
            return matches;
        }

        // Coordinates for /geiger move <player> <x> <z>, or /geiger move <x> <z> in global mode
        if (args[0].equalsIgnoreCase("move")) {
            int first = isGlobal() ? 2 : 3;
            if (args.length == first || args.length == first + 1) {
                return completeCoordinate(sender, args, args.length == first);
            }
            if (isGlobal()) {
                return new ArrayList<>();
            }
        }

        // /geiger mode <player|global>
        if (args.length == 2 && args[0].equalsIgnoreCase("mode")) {
            List<String> matches = new ArrayList<>();
            for (HuntMode mode : HuntMode.values()) {
                if (mode.key().startsWith(args[1].toLowerCase(Locale.ROOT))) {
                    matches.add(mode.key());
                }
            }
            return matches;
        }

        // Drop list names for /geiger droplist <name>
        if (args.length == 2 && args[0].equalsIgnoreCase("droplist")) {
            List<String> matches = new ArrayList<>();
            for (String name : manager.getConfiguration().getDropListNames()) {
                if (name.toLowerCase().startsWith(args[1].toLowerCase())) {
                    matches.add(name);
                }
            }
            return matches;
        }

        // locate, move and both limit subcommands (either spelling) take a player name;
        // in global mode locate takes none
        boolean sharedLocate = isGlobal() && args[0].equalsIgnoreCase("locate");
        if (args.length == 2 && takesPlayer(args[0]) && !sharedLocate) {
            Map<UUID, String> names = new LinkedHashMap<>();
            if (args[0].equalsIgnoreCase("limit") || args[0].equalsIgnoreCase("limits")
                    || args[0].equalsIgnoreCase("resetlimit") || args[0].equalsIgnoreCase("resetlimits")) {
                names.putAll(knownNames);
            }
            for (Player player : Bukkit.getOnlinePlayers()) {
                names.put(player.getUniqueId(), player.getName());
            }
            return new LinkedHashSet<>(names.values()).stream()
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT)))
                    .toList();
        }

        return new ArrayList<>();
    }
}
