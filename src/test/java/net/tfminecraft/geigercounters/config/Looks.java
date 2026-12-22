package net.tfminecraft.geigercounters.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.md_5.bungee.api.ChatColor;

/** Compares what a player sees: the visible text with its colours and decorations, however it was built. */
public final class Looks {
  private static final Pattern HEX = Pattern.compile("&?(#[a-fA-F0-9]{6})");
  private static final LegacyComponentSerializer LEGACY =
      LegacyComponentSerializer.builder()
          .character(LegacyComponentSerializer.SECTION_CHAR)
          .hexColors()
          .useUnusualXRepeatedCharacterHexFormat()
          .build();

  /** A stretch of text in one style. */
  public record Run(String text, String colour, Set<TextDecoration> decorations) {}

  private Looks() {}

  /** Colour codes the way 2.6.0 translated them before sending a text. */
  @SuppressWarnings("deprecation")
  public static String colorize(String raw) {
    Matcher match = HEX.matcher(raw);
    StringBuilder colored = new StringBuilder();
    while (match.find()) {
      match.appendReplacement(
          colored, Matcher.quoteReplacement(String.valueOf(ChatColor.of(match.group(1)))));
    }
    match.appendTail(colored);
    return ChatColor.translateAlternateColorCodes('&', colored.toString());
  }

  /** A text as 2.6.0 showed it. */
  public static List<Run> before(String raw) {
    return runs(LEGACY.deserialize(colorize(raw)));
  }

  public static List<Run> runs(Component component) {
    List<Run> runs = new ArrayList<>();
    collect(component, Style.empty(), runs);
    return runs;
  }

  private static void collect(Component component, Style around, List<Run> runs) {
    Style style = component.style().merge(around, Style.Merge.Strategy.IF_ABSENT_ON_TARGET);
    String text = ((TextComponent) component).content();
    if (!text.isEmpty()) {
      TextColor colour = style.color();
      Set<TextDecoration> decorations = new TreeSet<>();
      for (TextDecoration decoration : TextDecoration.values()) {
        if (style.hasDecoration(decoration)) {
          decorations.add(decoration);
        }
      }
      Run run = new Run(text, colour == null ? "none" : colour.asHexString(), decorations);
      Run last = runs.isEmpty() ? null : runs.get(runs.size() - 1);
      if (last != null && last.colour().equals(run.colour()) && last.decorations().equals(decorations)) {
        runs.set(runs.size() - 1, new Run(last.text() + text, last.colour(), decorations));
      } else {
        runs.add(run);
      }
    }
    for (Component child : component.children()) {
      collect(child, style, runs);
    }
  }
}
