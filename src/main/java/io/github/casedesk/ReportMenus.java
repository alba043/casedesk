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

import static io.github.casedesk.CaseDeskPlugin.sound;

final class ReportMenus implements Listener {
    private static final int PAGE_SIZE = 28;
    private static final int PAGE_WIDTH = 7;

    private final CaseDeskPlugin plugin;
    private final ReportStore store;

    ReportMenus(CaseDeskPlugin plugin, ReportStore store) {
        this.plugin = plugin;
        this.store = store;
    }

    void openDashboard(Player player) {
        Menu menu = new Menu(3, label("dashboard.title"));
        category(menu, 11, Material.LIGHT_GRAY_DYE, Report.Status.OPEN);
        category(menu, 13, Material.YELLOW_DYE, Report.Status.CLAIMED);
        category(menu, 15, Material.LIME_DYE, Report.Status.HANDLED);
        player.openInventory(menu.inventory);
        sound(player, Sound.BLOCK_CHEST_OPEN, 1.0f);
    }

    private void category(Menu menu, int slot, Material icon, Report.Status status) {
        long count = store.reports().values().stream().filter(report -> report.status() == status).count();
        String key = "dashboard." + status.name().toLowerCase(Locale.ROOT);
        menu.button(slot, item(icon, label(key + "-name"), label("dashboard.category"), Component.empty(),
                        label(key + "-count", Map.of("count", count)), Component.empty(), label("dashboard.inspect")),
                player -> openList(player, status, 1));
    }

    private void openList(Player player, Report.Status status, int requestedPage) {
        List<Report> reports = store.reports().values().stream().filter(report -> report.status() == status).toList();
        int lastPage = Math.max(1, Math.ceilDiv(reports.size(), PAGE_SIZE));
        int page = Math.min(requestedPage, lastPage);
        int first = (page - 1) * PAGE_SIZE;
        int length = Math.min(reports.size() - first, PAGE_SIZE);
        Menu menu = new Menu(6, label("list.title", Map.of("status", statusLabel(status))));
        for (int index = 0; index < length; index++) {
            Report report = reports.get(first + index);
            long id = report.id();
            int slot = 10 + (index / PAGE_WIDTH) * 9 + index % PAGE_WIDTH;
            Map<String, ?> values = reportValues(report);
            menu.button(slot, item(Material.PAPER, label("list.ticket", values), label("divider"),
                    label("ticket.accused", values), label("list.reporter", values), label("ticket.assigned", values),
                    label("ticket.reason", values), label("divider"), label("list.manage")), viewer -> openInspect(viewer, id));
        }
        if (page > 1) {
            menu.button(45, item(Material.ARROW, label("list.previous")), viewer -> openList(viewer, status, page - 1));
        }
        if (page < lastPage) {
            menu.button(53, item(Material.ARROW, label("list.next")), viewer -> openList(viewer, status, page + 1));
        }
        menu.button(49, item(Material.BARRIER, label("list.back"), label("list.back-description")), this::openDashboard);
        open(player, menu);
    }

    private void openInspect(Player player, long id) {
        Report report = currentReport(player, id);
        if (report == null) {
            return;
        }

        Map<String, ?> values = reportValues(report);
        Menu menu = new Menu(4, label("ticket.title", values));
        menu.inventory.setItem(4, item(Material.BOOK, label("ticket.book", values), label("divider"),
                label("ticket.status", values), label("ticket.accused", values), label("ticket.reporter", values),
                label("ticket.assigned", values), label("ticket.reason", values), label("divider")));
        ItemStack claim = report.status() == Report.Status.CLAIMED
                ? item(Material.ORANGE_DYE, label("ticket.already-claimed"), label("ticket.assigned-to", values),
                        label("ticket.reassign-description"))
                : item(Material.YELLOW_DYE, label("ticket.claim"), label("ticket.claim-description"));
        menu.button(20, claim, viewer -> assign(viewer, id, Report.Status.CLAIMED));
        menu.button(22, item(Material.LIME_DYE, label("ticket.handle"), label("ticket.handle-description")),
                viewer -> assign(viewer, id, Report.Status.HANDLED));
        menu.button(24, item(Material.RED_DYE, label("ticket.delete"), label("ticket.delete-description")),
                viewer -> delete(viewer, id));
        menu.button(31, item(Material.COMPASS, label("ticket.teleport"), label("ticket.teleport-description-first"),
                label("ticket.teleport-description-second"), Component.empty(), label("ticket.teleport-hint")),
                viewer -> openTeleport(viewer, id));
        menu.button(27, item(Material.BARRIER, label("ticket.back"), label("ticket.back-description")), viewer -> {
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
            plugin.notifyStaff(plugin.message("claimed", Map.of("staff", player.getName(), "id", id)), false);
            openInspect(player, id);
        } else {
            sound(player, Sound.ENTITY_PLAYER_LEVELUP, 1.8f);
            plugin.notifyStaff(plugin.message("handled", Map.of("staff", player.getName(), "id", id)), false);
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
        player.sendMessage(plugin.message("deleted", Map.of("id", id)));
        openDashboard(player);
    }

    private void openTeleport(Player player, long id) {
        Report report = currentReport(player, id);
        if (report == null) {
            return;
        }

        Menu menu = new Menu(3, label("teleport.title", Map.of("id", id)));
        teleportButton(menu, player, id, 11, "accused", report.accused(), report.accusedId());
        teleportButton(menu, player, id, 15, "reporter", report.reporter(), report.reporterId());
        menu.button(22, item(Material.BARRIER, label("teleport.back"), label("teleport.back-description")), viewer -> openInspect(viewer, id));
        open(player, menu);
    }

    private void teleportButton(Menu menu, Player player, long reportId, int slot, String role, String name, UUID id) {
        Component status = label(visiblePlayer(player, id) == null ? "teleport.offline" : "teleport.online");
        menu.button(slot, item(Material.PLAYER_HEAD, label("teleport." + role), label("divider"),
                label("teleport." + role + "-player", Map.of("player", name)),
                label("teleport.status", Map.of("status", status)), label("divider"), label("teleport.hint")), viewer -> {
            if (currentReport(viewer, reportId) == null) {
                return;
            }
            Player destination = visiblePlayer(viewer, id);
            if (destination == null) {
                plugin.error(viewer, role + "-unavailable", Map.of("player", name));
            } else if (viewer.teleport(destination)) {
                sound(viewer, Sound.ENTITY_ENDERMAN_TELEPORT, 1.0f);
                viewer.sendMessage(plugin.message("teleported-to-" + role, Map.of("player", destination.getName())));
                viewer.closeInventory();
            } else {
                plugin.error(viewer, "teleport-error", Map.of("player", destination.getName()));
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
            plugin.error(player, "ticket-unavailable", Map.of("id", id));
            openDashboard(player);
        }
        return report;
    }

    private Map<String, ?> reportValues(Report report) {
        Object assigned = report.assigned() == null ? label("none") : report.assigned();
        return Map.of("id", report.id(), "accused", report.accused(), "reporter", report.reporter(),
                "status", statusLabel(report.status()), "assigned", assigned, "reason", report.reason());
    }

    private Component statusLabel(Report.Status status) {
        return label("status." + status.name().toLowerCase(Locale.ROOT));
    }

    private Component label(String key) {
        return label(key, Map.of());
    }

    private Component label(String key, Map<String, ?> placeholders) {
        return plugin.menuText(key, placeholders);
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

    private static ItemStack item(Material type, Component name, Component... lore) {
        ItemStack item = new ItemStack(type);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(name.decoration(TextDecoration.ITALIC, false));
        meta.lore(Arrays.stream(lore).map(line -> line.decoration(TextDecoration.ITALIC, false)).toList());
        item.setItemMeta(meta);
        return item;
    }

    private static final class Menu implements InventoryHolder {
        private final Inventory inventory;
        private final Map<Integer, Consumer<Player>> actions = new HashMap<>();

        Menu(int rows, Component title) {
            inventory = Bukkit.createInventory(this, rows * 9, title);
            ItemStack filler = item(Material.GRAY_STAINED_GLASS_PANE, Component.space());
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
