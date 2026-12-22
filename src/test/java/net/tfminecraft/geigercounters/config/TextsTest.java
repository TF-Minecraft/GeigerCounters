package net.tfminecraft.geigercounters.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.tfminecraft.geigercounters.geiger_counter;
import net.tfminecraft.tlibs.feedback.Arg;
import net.tfminecraft.tlibs.feedback.Channel;
import net.tfminecraft.tlibs.feedback.Message;
import net.tfminecraft.tlibs.feedback.MessageType;
import net.tfminecraft.tlibs.feedback.PluginMessages;
import net.tfminecraft.tlibs.feedback.SentMessages;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TextsTest {
  static final Set<String> SETTINGS =
      Set.of("text", "subtitle", "type", "theme", "prefix", "channel", "sound");
  static final String OLD_FILE = "/messages-before-2.7.0.yml";

  // The detector's look as 2.6.0 showed it with the wording and colours the servers use
  static final List<List<String>> GEIGER_LOOK =
      List.of(
          List.of("player.found-source", "&#AA00FFYou found the arcane source!"),
          List.of("player.dead-geiger", "&7&oYour detector is spent."),
          List.of("player.signal-bar", "&#AA00FFArcane Signal"),
          List.of("player.signal-bar-close", "&#AA00FFArcane Signal &7- dig close by"),
          List.of("player.cache-title", "&#AA00FFArcane Cache"));

  static final Arg[] VALUES = {
    Arg.text("player", "Some_Hunter"), Arg.text("x", -12), Arg.text("y", 64), Arg.text("z", 30),
    Arg.text("world", "world"), Arg.text("mode", "player"), Arg.text("remaining", 1),
    Arg.text("max", 2), Arg.text("window", "23h 30m"), Arg.text("time", "5h"),
    Arg.text("list", "act_1"), Arg.text("lists", "act_1, act_2"), Arg.text("count", 1)
  };

  @TempDir Path folder;

  PluginMessages load(String live) throws IOException {
    Files.writeString(folder.resolve("messages.yml"), live);
    Plugin plugin = mock(Plugin.class);
    when(plugin.getName()).thenReturn("geiger_counter");
    when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
    when(plugin.getDataFolder()).thenReturn(folder.toFile());
    when(plugin.getResource(anyString()))
        .thenAnswer(call -> getClass().getResourceAsStream("/" + call.getArgument(0)));
    return PluginMessages.load(plugin);
  }

  static String resource(String name) throws IOException {
    try (var stream = TextsTest.class.getResourceAsStream(name)) {
      return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  static YamlConfiguration yaml(String name) {
    return YamlConfiguration.loadConfiguration(
        new InputStreamReader(TextsTest.class.getResourceAsStream(name), StandardCharsets.UTF_8));
  }

  static boolean isText(YamlConfiguration yaml, String key) {
    ConfigurationSection section = yaml.getConfigurationSection(key);
    return section == null || section.isSet("text");
  }

  static Set<String> keys(YamlConfiguration yaml) {
    Set<String> keys = new TreeSet<>();
    for (String group : yaml.getKeys(false)) {
      for (String name : yaml.getConfigurationSection(group).getKeys(false)) {
        assertTrue(isText(yaml, group + "." + name), group + "." + name);
        keys.add(group + "." + name);
      }
    }
    return keys;
  }

  @Test
  void everyKeyInCodeExistsAndEveryKeyInTheFileIsUsed() throws IOException {
    Pattern quoted = Pattern.compile("\"((?:player|admin)\\.[a-z-]+)\"");
    Set<String> used = new TreeSet<>();
    try (var files = Files.walk(Path.of("src/main/java"))) {
      for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
        Matcher matcher = quoted.matcher(Files.readString(file));
        while (matcher.find()) {
          used.add(matcher.group(1));
        }
      }
    }
    assertEquals(keys(yaml("/messages.yml")), used);
  }

  @Test
  void noTextIsNamedLikeASettingAndTheFilesHaveNoProblems() throws IOException {
    for (String key : keys(yaml("/messages.yml"))) {
      assertFalse(SETTINGS.contains(key.substring(key.indexOf('.') + 1)), key);
    }
    assertEquals(List.of(), load("").problems());
  }

  @Test
  void theDetectorLooksTheSameAsBefore() throws IOException {
    PluginMessages shipped = load("");
    PluginMessages withOldFile = load(resource(OLD_FILE));
    for (List<String> text : GEIGER_LOOK) {
      String key = text.get(0);
      List<Looks.Run> before = Looks.before(text.get(1));
      Message now = shipped.get(key, MessageType.INFO);
      assertEquals(before, Looks.runs(now.component()), key);
      assertEquals(before, Looks.runs(withOldFile.get(key, MessageType.INFO).component()), key);
      assertEquals("geiger", now.theme().id(), key);
      assertEquals(Set.of(Channel.CHAT), now.channels(), key);
    }
  }

  // The full file 2.6.0 left on the servers, with every line they recoloured
  @Test
  void aFullOldFileShowsEveryTextExactlyAsBefore() throws IOException {
    PluginMessages messages = load(resource(OLD_FILE));
    assertEquals(List.of(), messages.problems());
    YamlConfiguration old = yaml(OLD_FILE);
    Set<String> oldKeys = keys(old);
    Set<String> added = keys(yaml("/messages.yml"));
    added.removeAll(oldKeys);
    assertEquals(Set.of("admin.reload-problems"), added);
    for (String key : oldKeys) {
      String before =
          old.getString(key)
              .replace("%player%", "Some_Hunter").replace("%x%", "-12").replace("%y%", "64")
              .replace("%z%", "30").replace("%world%", "world").replace("%mode%", "player")
              .replace("%remaining%", "1").replace("%max%", "2").replace("%window%", "23h 30m")
              .replace("%time%", "5h").replace("%list%", "act_1").replace("%lists%", "act_1, act_2");
      for (MessageType type : List.of(MessageType.STAFF, MessageType.INFO)) {
        assertEquals(
            Looks.before(before), Looks.runs(messages.get(key, type, VALUES).component()), key);
      }
    }
    assertEquals(resource(OLD_FILE), Files.readString(folder.resolve("messages.yml")));
  }

  @Test
  void aMissingKeyUsesTheShippedTextAndABlankOneSendsNothing() throws IOException {
    PluginMessages messages = load("player:\n  cache-protected: ''\n  limit-reached: '&cWait %time%'\n");
    Player player = mock(Player.class);
    try (SentMessages sent = SentMessages.record()) {
      messages.send(player, "player.cache-protected", MessageType.INFO);
      sent.assertNothingSent();
      messages.send(player, "player.limit-reached", MessageType.ERROR, VALUES);
      sent.assertSent(player, MessageType.ERROR, "Wait 5h");
      messages.send(player, "player.limit-on-equip", MessageType.WARNING, VALUES);
      sent.assertSent(
          player,
          MessageType.WARNING,
          "You can't open another Arcane Cache for 5h. The detector will still lead you to it.");
    }
  }

  @Test
  void everyShippedTextFillsItsPlaceholdersAndShowsCommandsInFull() {
    PluginMessages messages = PluginMessages.bundled(geiger_counter.class);
    for (String key : keys(yaml("/messages.yml"))) {
      String plain = messages.get(key, MessageType.STAFF, VALUES).plain();
      assertFalse(plain.contains("{") || plain.contains("%") || plain.contains("</"), key + ": " + plain);
    }
    assertEquals(
        "Usage: /geiger <locate [player]|move <player> [x z]|mode [player|global]|limits <player>"
            + "|resetlimits <player>|droplist [name]|reload>",
        messages.get("admin.usage", MessageType.USAGE).plain());
  }

  // 2.6.0 played no sound with any text, and an error plays one unless told not to
  @Test
  void errorsStaySilent() throws IOException {
    YamlConfiguration yaml = yaml("/messages.yml");
    Pattern error = Pattern.compile("\"((?:player|admin)\\.[a-z-]+)\", MessageType\\.ERROR");
    int found = 0;
    try (var files = Files.walk(Path.of("src/main/java"))) {
      for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
        Matcher matcher = error.matcher(Files.readString(file));
        while (matcher.find()) {
          assertEquals("none", yaml.getString(matcher.group(1) + ".sound"), matcher.group(1));
          found++;
        }
      }
    }
    assertTrue(found >= 7, "found " + found);
  }
}
