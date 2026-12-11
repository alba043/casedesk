package io.github.casedesk;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static io.github.casedesk.CaseDeskPlugin.error;
import static io.github.casedesk.CaseDeskPlugin.sound;
import static io.github.casedesk.CaseDeskPlugin.text;
import static io.github.casedesk.CaseDeskPlugin.withReason;

final class ReportMenus implements Listener {
    private static final int PAGE_SIZE = 28;
    private static final int PAGE_WIDTH = 7;
    private static final String DIVIDER = "&8───────────────";

    private final CaseDeskPlugin plugin;
    private final ReportStore store;

    ReportMenus(CaseDeskPlugin plugin, ReportStore store) {
        this.plugin = plugin;
        this.store = store;
    }

    void openDashboard(Player player) {
        Menu menu = new Menu(3, "&8&lReport Center");
        category(menu, 11, Material.LIGHT_GRAY_DYE, "&7&lOPEN REPORTS", "Pending tickets", Report.Status.OPEN);
        category(menu, 13, Material.YELLOW_DYE, "&e&lCLAIMED REPORTS", "In progress", Report.Status.CLAIMED);
        category(menu, 15, Material.LIME_DYE, "&a&lHANDLED REPORTS", "Resolved tickets", Report.Status.HANDLED);
        player.openInventory(menu.inventory);
        sound(player, Sound.BLOCK_CHEST_OPEN, 1.0f);
    }

    private void category(Menu menu, int slot, Material icon, String name, String label, Report.Status status) {
        long count = store.reports().values().stream().filter(report -> report.status() == status).count();
        menu.button(slot, item(icon, name, "&8Category", "", "&f" + label + ": &b" + count, "", "&7Click to inspect"),
                player -> openList(player, status, 1));
    }

    private void openList(Player player, Report.Status status, int requestedPage) {
        List<Report> reports = store.reports().values().stream().filter(report -> report.status() == status).toList();
        int lastPage = Math.max(1, Math.ceilDiv(reports.size(), PAGE_SIZE));
        int page = Math.min(requestedPage, lastPage);
        int first = (page - 1) * PAGE_SIZE;
        int length = Math.min(reports.size() - first, PAGE_SIZE);
        Menu menu = new Menu(6, "&8&lReports - " + status);
        for (int index = 0; index < length; index++) {
            Report report = reports.get(first + index);
            long id = report.id();
            int slot = 10 + (index / PAGE_WIDTH) * 9 + index % PAGE_WIDTH;
            menu.button(slot, item(Material.PAPER, "&c&lTicket #" + id + " &8| &f" + report.accused(), List.of(
                    text(DIVIDER), text("&fAccused: &c" + report.accused()), text("&fReporter: &b" + report.reporter()),
                    text("&fAssigned: " + assignment(report)), withReason("&fReason: &7", report.reason()),
                    text(DIVIDER), text("&7Click to manage ticket"))), viewer -> openInspect(viewer, id));
        }
        if (page > 1) {
            menu.button(45, item(Material.ARROW, "&ePrevious page"), viewer -> openList(viewer, status, page - 1));
        }
        if (page < lastPage) {
            menu.button(53, item(Material.ARROW, "&eNext page"), viewer -> openList(viewer, status, page + 1));
        }
        menu.button(49, item(Material.BARRIER, "&c&lBack to Menu", "&7Return to the main category overview."), this::openDashboard);
        open(player, menu);
    }

    private void openInspect(Player player, long id) {
        Report report = currentReport(player, id);
        if (report == null) {
            return;
        }

        Menu menu = new Menu(4, "&8&lInspect Report #" + id);
        menu.inventory.setItem(4, item(Material.BOOK, "&6&l⚑ Report #" + id, List.of(
                text(DIVIDER), text("&fStatus: &e" + report.status()), text("&fAccused: &c" + report.accused()),
                text("&fFiled by: &b" + report.reporter()), text("&fAssigned: " + assignment(report)),
                withReason("&fReason: &7", report.reason()), text(DIVIDER))));
        ItemStack claim = report.status() == Report.Status.CLAIMED
                ? item(Material.ORANGE_DYE, "&6&lAlready Claimed", "&fAssigned to: " + assignment(report), "&7Click to assign it to yourself.")
                : item(Material.YELLOW_DYE, "&e&lClaim Report", "&7Assign this report to your name.");
        menu.button(20, claim, viewer -> assign(viewer, id, Report.Status.CLAIMED));
        menu.button(22, item(Material.LIME_DYE, "&a&lMark Handled", "&7Move this ticket to resolved."),
                viewer -> assign(viewer, id, Report.Status.HANDLED));
        menu.button(24, item(Material.RED_DYE, "&c&lDelete Report", "&7Permanently delete this ticket."),
                viewer -> delete(viewer, id));
        menu.button(31, item(Material.COMPASS, "&b&lTeleport Options", "&7Teleport to the accused player",
                "&7or to the reporter.", "", "&7Click to open"), viewer -> openTeleport(viewer, id));
        menu.button(27, item(Material.BARRIER, "&c&lBack", "&7Return to the report list."), viewer -> {
            Report current = currentReport(viewer, id);
            if (current != null) {
                openList(viewer, current.status(), 1);
            }
        });
        open(player, menu);
    }

    private void assign(Player player, long id, Report.Status status) {
        Report report = currentReport(player, id);
        if (report == null) {
            return;
        }
        try {
            store.saveReport(report.assign(status, player.getName()));
        } catch (IOException exception) {
            plugin.saveError(player, exception);
            return;
        }

        if (status == Report.Status.CLAIMED) {
            sound(player, Sound.BLOCK_NOTE_BLOCK_CHIME, 1.5f);
            plugin.notifyStaff("&b" + player.getName() + " &fclaimed ticket &b#" + id + "&f.");
            openInspect(player, id);
        } else {
            sound(player, Sound.ENTITY_PLAYER_LEVELUP, 1.8f);
            plugin.notifyStaff("&b" + player.getName() + " &fmarked ticket &b#" + id + " &fas handled.");
            openDashboard(player);
        }
    }

    private void delete(Player player, long id) {
        if (currentReport(player, id) == null) {
            return;
        }
        try {
            store.delete(id);
        } catch (IOException exception) {
            plugin.saveError(player, exception);
            return;
        }

        sound(player, Sound.BLOCK_ANVIL_DESTROY, 1.0f);
        player.sendMessage(text("&a✔ &fTicket &b#" + id + " &fpermanently deleted."));
        openDashboard(player);
    }

    private void openTeleport(Player player, long id) {
        Report report = currentReport(player, id);
        if (report == null) {
            return;
        }

        Menu menu = new Menu(3, "&8&lTeleport - Ticket #" + id);
        teleportButton(menu, player, id, 11, "&c&lTeleport to Accused", "Accused player", "&c", report.accused(), report.accusedId());
        teleportButton(menu, player, id, 15, "&b&lTeleport to Reporter", "Reporter", "&b", report.reporter(), report.reporterId());
        menu.button(22, item(Material.BARRIER, "&c&lBack", "&7Return to the report."), viewer -> openInspect(viewer, id));
        open(player, menu);
    }

    private void teleportButton(Menu menu, Player player, long reportId, int slot, String title, String role,
                                String color, String name, UUID id) {
        String status = visiblePlayer(player, id) == null ? "&cOffline" : "&aOnline";
        menu.button(slot, item(Material.PLAYER_HEAD, title, DIVIDER, "&fPlayer: " + color + name,
                "&fStatus: " + status, DIVIDER, "&7Click to teleport"), viewer -> {
            if (currentReport(viewer, reportId) == null) {
                return;
            }
            Player destination = visiblePlayer(viewer, id);
            if (destination == null) {
                error(viewer, role + " &b" + name + " &fis not available.");
            } else if (viewer.teleport(destination)) {
                sound(viewer, Sound.ENTITY_ENDERMAN_TELEPORT, 1.0f);
                viewer.sendMessage(text("&a✔ &fTeleported to " + role.toLowerCase(Locale.ROOT)
                        + " &b" + destination.getName() + "&f."));
                viewer.closeInventory();
            } else {
                error(viewer, "Could not teleport to &b" + destination.getName() + "&f.");
            }
        });
    }

    private static Player visiblePlayer(Player viewer, UUID id) {
        Player player = Bukkit.getPlayer(id);
        return player != null && viewer.canSee(player) ? player : null;
    }

    private Report currentReport(Player player, long id) {
        Report report = store.reports().get(id);
        if (report == null) {
            error(player, "Ticket &b#" + id + " &fis no longer available.");
            openDashboard(player);
        }
        return report;
    }

    private static String assignment(Report report) {
        return report.assigned() == null ? "&7None" : "&e" + report.assigned();
    }

    private static void open(Player player, Menu menu) {
        player.openInventory(menu.inventory);
        sound(player, Sound.UI_BUTTON_CLICK, 1.2f);
    }

    @EventHandler(ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof Menu menu)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() != top || event.getClick() != ClickType.LEFT
                || !(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Consumer<Player> action = menu.actions.get(event.getRawSlot());
        if (action == null) {
            return;
        }

        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!player.isOnline() || player.getOpenInventory().getTopInventory().getHolder() != menu) {
                return;
            }
            if (player.hasPermission(CaseDeskPlugin.STAFF_PERMISSION)) {
                action.accept(player);
            } else {
                player.closeInventory();
            }
        });
    }

    @EventHandler(ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Menu) {
            event.setCancelled(true);
        }
    }

    void closeAll() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof Menu) {
                player.closeInventory();
            }
        }
    }

    private static ItemStack item(Material type, String name, String... lore) {
        return item(type, name, Arrays.stream(lore).map(CaseDeskPlugin::text).toList());
    }

    private static ItemStack item(Material type, String name, List<Component> lore) {
        ItemStack item = new ItemStack(type);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(text(name).decoration(TextDecoration.ITALIC, false));
        meta.lore(lore.stream().map(line -> line.decoration(TextDecoration.ITALIC, false)).toList());
        item.setItemMeta(meta);
        return item;
    }

    private static final class Menu implements InventoryHolder {
        private final Inventory inventory;
        private final Map<Integer, Consumer<Player>> actions = new HashMap<>();

        Menu(int rows, String title) {
            inventory = Bukkit.createInventory(this, rows * 9, text(title));
            ItemStack filler = item(Material.GRAY_STAINED_GLASS_PANE, " ");
            for (int slot = 0; slot < inventory.getSize(); slot++) {
                inventory.setItem(slot, filler);
            }
        }

        void button(int slot, ItemStack icon, Consumer<Player> action) {
            inventory.setItem(slot, icon);
            actions.put(slot, action);
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
