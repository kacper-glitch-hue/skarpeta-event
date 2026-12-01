package pl.skypvp.skarpeta;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class SkarpetaManager {

    private static final LegacyComponentSerializer SERIALIZER =
            LegacyComponentSerializer.builder().character('&').hexColors().build();

    private final SkarpetaPlugin plugin;
    private final NamespacedKey key;
    private final Map<UUID, Long> cooldowns = new HashMap<>();
    private final Map<UUID, Long> active = new HashMap<>();

    private int cooldownSeconds;
    private int durationSeconds;
    private boolean consumable;
    private List<PotionEffect> userEffects = new ArrayList<>();
    private List<PotionEffect> hitEffects = new ArrayList<>();
    private Set<String> blockedRegions = new HashSet<>();
    private RegionChecker regionChecker;

    public SkarpetaManager(SkarpetaPlugin plugin) {
        this.plugin = plugin;
        this.key = new NamespacedKey(plugin, "skarpeta");
    }

    public void reload() {
        var cfg = plugin.getConfig();
        cooldownSeconds = Math.max(0, cfg.getInt("cooldown-seconds", 30));
        durationSeconds = Math.max(1, cfg.getInt("duration-seconds", 5));
        consumable = cfg.getBoolean("consumable", false);
        userEffects = readEffects(cfg.getConfigurationSection("user-effects"));
        hitEffects = readEffects(cfg.getConfigurationSection("hit-effects"));
        loadRegions();
    }

    private void loadRegions() {
        var cfg = plugin.getConfig();
        Set<String> set = new HashSet<>();
        for (String s : cfg.getStringList("blocked-regions")) {
            set.add(s.toLowerCase(Locale.ROOT));
        }
        if (cfg.getBoolean("use-eventowki-blocked-regions", true)) {
            Plugin core = Bukkit.getPluginManager().getPlugin("skypvp-core");
            if (core != null) {
                File file = new File(core.getDataFolder(), "eventowki/config.yml");
                if (file.exists()) {
                    YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
                    for (String s : yaml.getStringList("blocked-regions")) {
                        set.add(s.toLowerCase(Locale.ROOT));
                    }
                }
            }
        }
        blockedRegions = set;

        Plugin wg = Bukkit.getPluginManager().getPlugin("WorldGuard");
        if (wg != null && wg.isEnabled()) {
            regionChecker = new WorldGuardHook();
        } else {
            regionChecker = null;
            if (!set.isEmpty()) {
                plugin.getLogger().warning("Nie wykryto WorldGuard - blokada regionów jest nieaktywna.");
            }
        }
    }

    private boolean inBlockedRegion(Player player) {
        if (regionChecker == null || blockedRegions.isEmpty()) {
            return false;
        }
        try {
            return regionChecker.isBlocked(player.getLocation(), blockedRegions);
        } catch (Throwable t) {
            return false;
        }
    }

    public void give(CommandSender sender, Player target, int amount) {
        ItemStack item = createItem();
        item.setAmount(Math.max(1, Math.min(64, amount)));
        var leftover = target.getInventory().addItem(item);
        for (ItemStack rest : leftover.values()) {
            target.getWorld().dropItemNaturally(target.getLocation(), rest);
        }
        sender.sendMessage(message("given-sender").replaceText(
                b -> b.matchLiteral("%player%").replacement(target.getName())));
        target.sendMessage(message("given-target"));
        target.playSound(target.getLocation(), Sound.ENTITY_ITEM_PICKUP, 1f, 1f);
    }

    private List<PotionEffect> readEffects(ConfigurationSection section) {
        List<PotionEffect> list = new ArrayList<>();
        if (section == null) {
            return list;
        }
        for (String name : section.getKeys(false)) {
            ConfigurationSection e = section.getConfigurationSection(name);
            if (e == null) {
                continue;
            }
            PotionEffectType type = PotionEffectType.getByKey(
                    NamespacedKey.minecraft(name.toLowerCase(Locale.ROOT)));
            if (type == null) {
                plugin.getLogger().warning("Nieznany efekt w configu: " + name);
                continue;
            }
            int ticks = Math.max(1, (int) Math.round(e.getDouble("duration-seconds", 5) * 20));
            int amplifier = Math.max(0, e.getInt("amplifier", 0));
            list.add(new PotionEffect(type, ticks, amplifier, false, true, true));
        }
        return list;
    }

    public Component color(String text) {
        return SERIALIZER.deserialize(text == null ? "" : text)
                .decoration(TextDecoration.ITALIC, false);
    }

    public Component message(String path) {
        return SERIALIZER.deserialize(plugin.getConfig().getString("messages." + path, ""));
    }

    public ItemStack createItem() {
        var cfg = plugin.getConfig();
        Material material = Material.matchMaterial(cfg.getString("item.material", "LEATHER_BOOTS"));
        if (material == null || material.isAir()) {
            material = Material.LEATHER_BOOTS;
        }
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(color(cfg.getString("item.name", "&cSkarpeta")));
        List<Component> lore = new ArrayList<>();
        for (String line : cfg.getStringList("item.lore")) {
            lore.add(color(line));
        }
        meta.lore(lore);
        int cmd = cfg.getInt("item.custom-model-data", 0);
        if (cmd > 0) {
            meta.setCustomModelData(cmd);
        }
        if (cfg.getBoolean("item.glow", false)) {
            meta.setEnchantmentGlintOverride(true);
        }
        meta.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 1);
        stack.setItemMeta(meta);
        return stack;
    }

    public boolean isSkarpeta(ItemStack item) {
        if (item == null || !item.hasItemMeta()) {
            return false;
        }
        return item.getItemMeta().getPersistentDataContainer().has(key, PersistentDataType.BYTE);
    }

    public void use(Player player, EquipmentSlot hand) {
        if (inBlockedRegion(player)) {
            player.sendMessage(message("blocked-region"));
            return;
        }
        long now = System.currentTimeMillis();
        Long until = cooldowns.get(player.getUniqueId());
        if (until != null && until > now) {
            long seconds = (until - now + 999) / 1000;
            Component msg = message("cooldown").replaceText(
                    b -> b.matchLiteral("%time%").replacement(String.valueOf(seconds)));
            player.sendActionBar(msg);
            return;
        }

        for (PotionEffect effect : userEffects) {
            player.addPotionEffect(effect);
        }
        active.put(player.getUniqueId(), now + durationSeconds * 1000L);
        if (cooldownSeconds > 0) {
            cooldowns.put(player.getUniqueId(), now + cooldownSeconds * 1000L);
        }
        player.sendMessage(message("used"));

        if (consumable) {
            ItemStack stack = player.getInventory().getItem(hand);
            if (stack != null) {
                if (stack.getAmount() <= 1) {
                    player.getInventory().setItem(hand, null);
                } else {
                    stack.setAmount(stack.getAmount() - 1);
                }
            }
        }
    }

    public void onHit(Player damager, Player victim) {
        if (damager.getUniqueId().equals(victim.getUniqueId())) {
            return;
        }
        Long until = active.get(damager.getUniqueId());
        if (until == null || until < System.currentTimeMillis()) {
            return;
        }
        if (inBlockedRegion(damager) || inBlockedRegion(victim)) {
            return;
        }
        for (PotionEffect effect : hitEffects) {
            victim.addPotionEffect(effect);
        }
    }

    public void forget(UUID uuid) {
        cooldowns.remove(uuid);
        active.remove(uuid);
    }
}
