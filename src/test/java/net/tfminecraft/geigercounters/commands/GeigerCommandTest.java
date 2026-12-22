package net.tfminecraft.geigercounters.commands;

import static net.tfminecraft.tlibs.feedback.MessageType.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;
import net.tfminecraft.geigercounters.config.*;
import net.tfminecraft.geigercounters.geiger_counter;
import net.tfminecraft.geigercounters.handlers.SourceHandler;
import net.tfminecraft.geigercounters.managers.*;
import net.tfminecraft.geigercounters.utils.Hunters;
import net.tfminecraft.tlibs.feedback.PluginMessages;
import net.tfminecraft.tlibs.feedback.SentMessages;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GeigerCommandTest {
  GeigerManager manager;
  GeigerConfiguration config;
  SourceHandler source;
  DropLimitManager limits;
  JavaPlugin plugin;
  CommandSender sender;
  GeigerCommand command;
  World world;
  PluginMessages messages;
  SentMessages sent;

  @BeforeEach
  void setUp() {
    manager = mock(GeigerManager.class);
    config = mock(GeigerConfiguration.class);
    source = mock(SourceHandler.class);
    limits = mock(DropLimitManager.class);
    plugin = mock(JavaPlugin.class);
    sender = mock(CommandSender.class);
    world = mock(World.class);
    messages = PluginMessages.bundled(geiger_counter.class);
    sent = SentMessages.record();
    when(manager.getConfiguration()).thenReturn(config);
    when(manager.getSourceHandler()).thenReturn(source);
    when(manager.getDropLimitManager()).thenReturn(limits);
    when(manager.getPlugin()).thenReturn(plugin);
    when(config.getMessages()).thenReturn(messages);
    when(config.getDropListNames()).thenReturn(List.of("default", "Hunt"));
    when(config.getActiveDropList()).thenReturn("default");
    when(config.isLimitEnabled()).thenReturn(true);
    when(plugin.getConfig()).thenReturn(new YamlConfiguration());
    when(world.getName()).thenReturn("world");
    command = new GeigerCommand(manager, new OfflinePlayer[0]);
  }

  @AfterEach
  void stopRecording() {
    sent.close();
  }

  // The texts <to> got since the last call, oldest first, and nothing else
  void said(CommandSender to, Object... typesAndTexts) {
    List<Object> all = new ArrayList<>();
    for (SentMessages.Sent one : sent.all()) {
      assertSame(to, one.to());
      all.add(one.message().type());
      all.add(one.message().plain());
    }
    assertEquals(List.of(typesAndTexts), all);
    sent.clear();
  }

  void run(String... args) {
    assertTrue(command.onCommand(sender, mock(Command.class), "geiger", args));
  }

  List<String> complete(CommandSender actor, String... args) {
    return command.onTabComplete(actor, mock(Command.class), "geiger", args);
  }

  @Test
  void manifestRestrictsCommandToAdministrators() throws Exception {
    try (var stream = getClass().getResourceAsStream("/plugin.yml")) {
      assertNotNull(stream);
      var yaml =
          YamlConfiguration.loadConfiguration(
              new InputStreamReader(stream, StandardCharsets.UTF_8));
      assertEquals("geiger.admin", yaml.getString("commands.geiger.permission"));
      assertEquals("op", yaml.getString("permissions.geiger.admin.default"));
    }
  }

  @Test
  void missingOrUnknownSubcommandShowsUsageAndReloadWorksCaseInsensitively() {
    run();
    run("unknown");
    String usage =
        "Usage: /geiger <locate [player]|move <player> [x z]|mode [player|global]|limits <player>"
            + "|resetlimits <player>|droplist [name]|reload>";
    said(sender, USAGE, usage, USAGE, usage);
    run("RELOAD");
    verify(manager).reload();
    said(sender, STAFF, "Configuration reloaded.");
  }

  @Test
  void everyReloadTellsStaffAboutABrokenMessageFile(@TempDir Path folder) throws Exception {
    Files.writeString(folder.resolve("messages.yml"), "admin: [\n");
    when(plugin.getName()).thenReturn("geiger_counter");
    when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
    when(plugin.getDataFolder()).thenReturn(folder.toFile());
    when(plugin.getResource(anyString()))
        .thenAnswer(call -> getClass().getResourceAsStream("/" + call.getArgument(0)));
    messages = PluginMessages.load(plugin);
    when(config.getMessages()).thenReturn(messages);
    String problem =
        "The message files have 1 problem(s), so some texts may not show as written. See the console.";
    run("reload");
    said(sender, STAFF, "Configuration reloaded.", STAFF, problem);
    run("mode", "global");
    said(sender, STAFF, "Hunt mode switched to global.", STAFF, problem);
    run("droplist", "Hunt");
    said(sender, STAFF, "Drop list switched to Hunt.", STAFF, problem);
  }

  Player online(String name) {
    Player target = mock(Player.class);
    when(target.getName()).thenReturn(name);
    when(target.getLocation()).thenReturn(new Location(world, 1, 64, 2));
    return target;
  }

  // Runs with Hunter online as <target> playing <hunter>
  void runAs(Player target, Optional<UUID> hunter, String... args) {
    try (var bukkit = mockStatic(Bukkit.class);
        var hunters = mockStatic(Hunters.class)) {
      bukkit.when(() -> Bukkit.getPlayerExact("Hunter")).thenReturn(target);
      hunters.when(() -> Hunters.of(target)).thenReturn(hunter);
      run(args);
    }
  }

  @Test
  void locateValidatesUsageOnlineTargetAndCharacter() {
    run("locate");
    run("locate", "a", "b");
    said(sender, USAGE, "Usage: /geiger locate <player>", USAGE, "Usage: /geiger locate <player>");
    runAs(null, Optional.empty(), "locate", "Hunter");
    said(sender, ERROR, "Hunter is not online.");
    runAs(online("Hunter"), Optional.empty(), "locate", "Hunter");
    said(sender, ERROR, "Hunter is not playing a character right now.");
    verifyNoInteractions(source);
  }

  @Test
  void locateReportsPlacingMissingOrCurrentSourceIncludingOwn() {
    UUID hunter = UUID.randomUUID();
    Player target = online("Hunter");
    when(source.isPlacing(hunter)).thenReturn(true, false);
    runAs(target, Optional.of(hunter), "locate", "Hunter");
    said(sender, STAFF, "Hunter's source is being placed right now.");
    runAs(target, Optional.of(hunter), "locate", "Hunter");
    said(
        sender,
        STAFF,
        "Hunter has no source. One is placed near them when they hold a live detector.");
    when(source.getSource(hunter)).thenReturn(new Location(world, -0.5, 72, 43.2));
    try (var hunters = mockStatic(Hunters.class)) {
      hunters.when(() -> Hunters.of(target)).thenReturn(Optional.of(hunter));
      assertTrue(command.onCommand(target, mock(Command.class), "geiger", new String[] {"locate"}));
    }
    said(target, STAFF, "Hunter's cache is buried at X = -1 Y = 72 Z = 43 (world: world)");
  }

  @Test
  void moveWithoutCoordinatesClearsTheSource() {
    UUID hunter = UUID.randomUUID();
    runAs(online("Hunter"), Optional.of(hunter), "move", "Hunter");
    verify(source).clear(hunter);
    said(
        sender,
        STAFF,
        "Hunter's source cleared. A new one is placed near them when they next hold a detector.");
  }

  @Test
  void moveToCoordinatesReportsSuccessOrFailureOnCompletion() {
    UUID hunter = UUID.randomUUID();
    CompletableFuture<Location> pending = new CompletableFuture<>();
    when(source.placeAt(hunter, -0.5, 12.25)).thenReturn(pending);
    runAs(online("Hunter"), Optional.of(hunter), "move", "Hunter", "-0.5", "12.25");
    said(sender);
    pending.complete(new Location(world, -0.5, 70, 12.25));
    said(sender, STAFF, "Hunter's cache buried at X = -1 Y = 70 Z = 12");
    when(source.placeAt(hunter, 1, 2)).thenReturn(CompletableFuture.completedFuture(null));
    runAs(online("Hunter"), Optional.of(hunter), "move", "Hunter", "1", "2");
    said(sender, ERROR, "The source could not be moved.");
  }

  @Test
  void moveValidatesArityNumbersAndTarget() {
    run("move");
    run("move", "Hunter", "1");
    run("move", "Hunter", "bad", "1");
    run("move", "Hunter", "1", "bad");
    String usage = "Usage: /geiger move <player> [x z]";
    String numbers = "Coordinates must be numbers. " + usage;
    said(sender, USAGE, usage, USAGE, usage, ERROR, numbers, ERROR, numbers);
    runAs(null, Optional.empty(), "move", "Hunter");
    said(sender, ERROR, "Hunter is not online.");
    runAs(online("Hunter"), Optional.empty(), "move", "Hunter", "1", "2");
    said(sender, ERROR, "Hunter is not playing a character right now.");
    verifyNoInteractions(source);
  }

  @Test
  void moveRejectsNonFiniteCoordinatesWithoutLoadingChunks() {
    for (String invalid : List.of("NaN", "Infinity", "-Infinity", "1e999")) {
      run("move", "Hunter", invalid, "1");
      run("move", "Hunter", "1", invalid);
    }
    verifyNoInteractions(source);
    assertEquals(8, sent.all().size());
    sent.assertSent(
        sender,
        ERROR,
        "Coordinates must be numbers. Usage: /geiger move <player> [x z]");
  }

  @Test
  void limitsHandleUsageDisabledAndUnknownPlayers() {
    run("limits");
    said(sender, USAGE, "Usage: /geiger limits <player>");
    when(config.isLimitEnabled()).thenReturn(false);
    run("limits", "Hunter");
    said(sender, STAFF, "Drop limits are disabled in the config.");
    when(config.isLimitEnabled()).thenReturn(true);
    OfflinePlayer unknown = mock(OfflinePlayer.class);
    try (var bukkit = mockStatic(Bukkit.class)) {
      bukkit.when(() -> Bukkit.getOfflinePlayer("Unknown")).thenReturn(unknown);
      run("limits", "Unknown");
      run("resetlimits", "Unknown");
    }
    said(sender, ERROR, "Unknown player: Unknown", ERROR, "Unknown player: Unknown");
    verifyNoInteractions(limits);
  }

  @Test
  void limitsSupportOfflinePlayersNewOnlinePlayersAliasesAndNextSlotMessage() {
    OfflinePlayer target = mock(OfflinePlayer.class);
    UUID id = UUID.randomUUID();
    when(target.getUniqueId()).thenReturn(id);
    when(target.hasPlayedBefore()).thenReturn(true);
    when(limits.getRemaining(id)).thenReturn(2, 0);
    when(config.getLimitDrops()).thenReturn(3);
    when(config.getLimitWindowMillis()).thenReturn(60000L);
    when(limits.getMillisUntilNextDrop(id)).thenReturn(30000L);
    try (var bukkit = mockStatic(Bukkit.class)) {
      bukkit.when(() -> Bukkit.getOfflinePlayer("Hunter")).thenReturn(target);
      run("limit", "Hunter");
      when(target.hasPlayedBefore()).thenReturn(false);
      when(target.isOnline()).thenReturn(true);
      run("limits", "Hunter");
      run("resetlimit", "Hunter");
      run("resetlimits", "Hunter");
    }
    said(
        sender,
        STAFF, "Hunter has 2/3 drops left per 1m.",
        STAFF, "Hunter has 0/3 drops left per 1m.",
        STAFF, "Next drop available in 30s.",
        STAFF, "Drop limit reset for Hunter.",
        STAFF, "Drop limit reset for Hunter.");
    verify(limits, times(2)).reset(id);
    run("resetlimits");
    said(sender, USAGE, "Usage: /geiger resetlimits <player>");
  }

  @Test
  void droplistShowsStatusValidatesInputAndPersistsSelection() {
    run("droplist");
    run("droplist", "a", "b");
    run("droplist", "missing");
    said(
        sender,
        STAFF, "Active drop list: default (available: default, Hunt)",
        USAGE, "Usage: /geiger droplist [name]",
        ERROR, "No drop list named 'missing'. Available: default, Hunt");
    run("droplist", "Hunt");
    assertEquals("Hunt", plugin.getConfig().getString("drops.active-list"));
    verify(plugin).saveConfig();
    verify(manager).reload();
    said(sender, STAFF, "Drop list switched to Hunt.");
  }

  @Test
  void modeShowsTheCurrentModeValidatesInputAndPersistsTheSwitch() {
    when(config.getHuntMode()).thenReturn(GeigerConfiguration.HuntMode.PLAYER);
    run("mode");
    said(
        sender,
        STAFF,
        "Hunt mode: player (player = a source per character, global = one shared source)");
    run("mode", "everyone");
    run("mode", "global", "now");
    String usage = "Usage: /geiger mode [player|global]";
    said(sender, USAGE, usage, USAGE, usage);
    verify(manager, never()).reload();
    run("mode", "GLOBAL");
    assertEquals("global", plugin.getConfig().getString("source.mode"));
    verify(plugin).saveConfig();
    verify(manager).reload();
    said(sender, STAFF, "Hunt mode switched to global.");
  }

  @Test
  void globalLocateReportsTheSharedSourceToAnyone() {
    when(config.getHuntMode()).thenReturn(GeigerConfiguration.HuntMode.GLOBAL);
    when(source.isPlacing(SourceHandler.SHARED)).thenReturn(true, false);
    run("locate");
    said(sender, STAFF, "The shared source is being placed right now.");
    run("locate", "Hunter");
    said(
        sender,
        STAFF,
        "There is no shared source yet. One is buried when someone holds a live detector.");
    when(source.getSource(SourceHandler.SHARED)).thenReturn(new Location(world, 5, 40, -7));
    run("locate");
    said(sender, STAFF, "The shared cache is buried at X = 5 Y = 40 Z = -7 (world: world)");
  }

  @Test
  void globalMoveClearsOrBuriesTheSharedSource() {
    when(config.getHuntMode()).thenReturn(GeigerConfiguration.HuntMode.GLOBAL);
    run("move", "Hunter");
    run("move", "Hunter", "1", "2");
    String usage = "Usage: /geiger move [x z] (global mode)";
    said(sender, USAGE, usage, USAGE, usage);
    run("move", "bad", "2");
    said(
        sender,
        ERROR,
        "Coordinates must be numbers. Usage: /geiger move <player> [x z]");
    verifyNoInteractions(source);
    run("move");
    verify(source).clear(SourceHandler.SHARED);
    said(
        sender,
        STAFF,
        "Shared source cleared. A new one is buried when someone next holds a detector.");
    CompletableFuture<Location> pending = new CompletableFuture<>();
    when(source.placeAt(SourceHandler.SHARED, 3, -4)).thenReturn(pending);
    run("move", "3", "-4");
    said(sender);
    pending.complete(new Location(world, 3, 50, -4));
    said(sender, STAFF, "Shared cache buried at X = 3 Y = 50 Z = -4");
    when(source.placeAt(SourceHandler.SHARED, 1, 2)).thenReturn(CompletableFuture.completedFuture(null));
    run("move", "1", "2");
    said(sender, ERROR, "The source could not be moved.");
  }

  @Test
  void globalCompletionSkipsPlayersForLocateAndMoveAndOffersModes() {
    when(config.getHuntMode()).thenReturn(GeigerConfiguration.HuntMode.GLOBAL);
    when(config.getMinX()).thenReturn(-5.0);
    when(config.getMaxX()).thenReturn(5.0);
    when(config.getMinZ()).thenReturn(-9.0);
    when(config.getMaxZ()).thenReturn(9.0);
    Player online = mock(Player.class);
    when(online.getName()).thenReturn("Hunter");
    when(online.getUniqueId()).thenReturn(UUID.randomUUID());
    try (var bukkit = mockStatic(Bukkit.class)) {
      bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(online));
      assertTrue(complete(sender, "locate", "").isEmpty());
      assertEquals(List.of("-5", "5"), complete(sender, "move", ""));
      assertEquals(List.of("-9", "9"), complete(sender, "move", "1", ""));
      assertTrue(complete(sender, "move", "1", "2", "").isEmpty());
      assertEquals(List.of("Hunter"), complete(sender, "limits", "h"));
    }
    assertEquals(List.of("player", "global"), complete(sender, "mode", ""));
    assertEquals(List.of("global"), complete(sender, "mode", "G"));
    assertTrue(complete(sender, "mode", "global", "").isEmpty());
  }

  @Test
  void completionFiltersSubcommandsAndDroplistsAndIgnoresExtraArguments() {
    assertEquals(List.of("locate"), complete(sender, "LO"));
    assertEquals(7, complete(sender, "").size());
    assertEquals(List.of("Hunt"), complete(sender, "droplist", "h"));
    assertTrue(complete(sender, "unknown", "").isEmpty());
    assertTrue(complete(sender, "move", "Hunter", "1", "2", "").isEmpty());
    assertTrue(complete(sender, "droplist", "Hunt", "").isEmpty());
  }

  @Test
  void coordinateCompletionFloorsNegativeNumbersDeduplicatesAndUsesCorrectAxis() {
    when(config.getMinX()).thenReturn(-0.5);
    when(config.getMaxX()).thenReturn(10.8);
    when(config.getMinZ()).thenReturn(-20.3);
    when(config.getMaxZ()).thenReturn(40.2);
    Player actor = mock(Player.class);
    when(actor.getLocation()).thenReturn(new Location(world, -0.5, 64, 30.9));
    assertEquals(List.of("-1", "10"), complete(actor, "move", "Hunter", ""));
    assertEquals(List.of("30", "-21", "40"), complete(actor, "move", "Hunter", "0", ""));
    assertEquals(List.of("-21"), complete(sender, "move", "Hunter", "0", "-"));
    assertEquals(List.of("10"), complete(sender, "move", "Hunter", "1"));
  }

  @Test
  void playerArgumentsCompleteOnlinePlayerNamesCaseInsensitively() {
    Player first = mock(Player.class), second = mock(Player.class);
    when(first.getName()).thenReturn("Hunter");
    when(first.getUniqueId()).thenReturn(UUID.randomUUID());
    when(second.getName()).thenReturn("Other");
    when(second.getUniqueId()).thenReturn(UUID.randomUUID());
    try (var bukkit = mockStatic(Bukkit.class)) {
      bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(first, second));
      for (String alias : List.of("locate", "move", "limit", "limits", "resetlimit", "resetlimits")) {
        assertEquals(List.of("Hunter"), complete(sender, alias, "HU"));
      }
    }
  }

  @Test
  void limitCompletionUsesKnownOfflineNamesAndJoinUpdatesWithoutProfileLookups() {
    UUID knownId = UUID.randomUUID();
    OfflinePlayer known = mock(OfflinePlayer.class), unnamed = mock(OfflinePlayer.class),
        unknown = mock(OfflinePlayer.class);
    when(known.getUniqueId()).thenReturn(knownId);
    when(known.getName()).thenReturn("OldName");
    when(known.hasPlayedBefore()).thenReturn(true);
    when(unknown.getName()).thenReturn("NeverPlayed");
    command = new GeigerCommand(manager, new OfflinePlayer[] {known, unnamed, unknown});
    Player joined = mock(Player.class), online = mock(Player.class);
    when(joined.getUniqueId()).thenReturn(knownId);
    when(joined.getName()).thenReturn("RenamedHunter");
    when(online.getUniqueId()).thenReturn(UUID.randomUUID());
    when(online.getName()).thenReturn("Online");
    var join = mock(org.bukkit.event.player.PlayerJoinEvent.class);
    when(join.getPlayer()).thenReturn(joined);
    try (var bukkit = mockStatic(Bukkit.class)) {
      bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(online));
      for (String action : List.of("limit", "limits", "resetlimit", "resetlimits")) {
        assertEquals(List.of("OldName", "Online"), complete(sender, action, ""));
        assertEquals(List.of("OldName"), complete(sender, action.toUpperCase(java.util.Locale.ROOT), "oLD"));
        assertTrue(complete(sender, action, "absent").isEmpty());
        assertTrue(complete(sender, action, "OldName", "").isEmpty());
      }
      for (String action : List.of("locate", "move")) {
        assertEquals(List.of("Online"), complete(sender, action, ""));
        assertTrue(complete(sender, action, "Old").isEmpty());
      }
      command.onJoin(join);
      assertEquals(List.of("RenamedHunter"), complete(sender, "limits", "rEN"));
      assertTrue(complete(sender, "resetlimits", "Old").isEmpty());
      bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(joined, online));
      assertEquals(List.of("RenamedHunter", "Online"), complete(sender, "limits", ""));
      assertTrue(complete(sender).isEmpty());
      bukkit.verify(Bukkit::getOfflinePlayers, never());
      bukkit.verify(() -> Bukkit.getOfflinePlayer(anyString()), never());
    }
  }
}
