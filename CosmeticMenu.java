package ru.sundbit;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** Метка меню косметики, по ней отличаем наше меню от чужих. */
public final class CosmeticMenu implements InventoryHolder {
    private Inventory inventory;

    public void setInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
