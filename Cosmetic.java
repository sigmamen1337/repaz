package ru.sundbit;

import java.util.List;
import org.bukkit.Particle;

/** Одна косметика из config.yml (раздел cosmetics). */
public record Cosmetic(String id, String name, int model, String permission,
                       Particle particle, int slot, List<String> lore) {
}
