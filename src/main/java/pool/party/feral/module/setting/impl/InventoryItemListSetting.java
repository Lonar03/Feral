package pool.party.feral.module.setting.impl;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class InventoryItemListSetting extends ItemListSetting {
    private static final int DEFAULT_ASSIGNED_SLOT = 1;
    private final Map<String, Integer> assignedSlots;
    private final boolean priorityOrdered;

    public InventoryItemListSetting(String name) {
        this(null, name, false);
    }

    public InventoryItemListSetting(String name, String... legacyProfileKeys) {
        this(null, name, false, legacyProfileKeys);
    }

    public InventoryItemListSetting(GroupSetting group, String name) {
        this(group, name, false);
    }

    public InventoryItemListSetting(GroupSetting group, String name, String... legacyProfileKeys) {
        this(group, name, false, legacyProfileKeys);
    }

    public InventoryItemListSetting(
            GroupSetting group, String name, boolean priorityOrdered, String... legacyProfileKeys) {
        super(group, name, legacyProfileKeys);
        this.priorityOrdered = priorityOrdered;
        this.assignedSlots = priorityOrdered ? Collections.emptyMap() : new HashMap<>();
    }

    public boolean isPriorityOrdered() {
        return this.priorityOrdered;
    }

    @Override
    public void addItem(String storageId) {
        if (storageId != null && !storageId.isEmpty() && !this.containsItem(storageId)) {
            super.addItem(storageId);
            if (!this.priorityOrdered) this.assignedSlots.put(storageId, DEFAULT_ASSIGNED_SLOT);
        }
    }

    @Override
    public void removeItem(String storageId) {
        super.removeItem(storageId);
        if (!this.priorityOrdered) this.assignedSlots.remove(storageId);
    }

    public Integer getAssignedSlot(String storageId) {
        if (storageId != null && this.getItems().contains(storageId)) {
            Integer slot = this.assignedSlots.get(storageId);
            return slot != null ? slot : DEFAULT_ASSIGNED_SLOT;
        } else {
            return null;
        }
    }

    public void setAssignedSlot(String storageId, Integer slot) {
        if (!this.priorityOrdered && storageId != null && this.getItems().contains(storageId)) {
            this.assignedSlots.put(storageId, slot != null && slot >= 1 && slot <= 9 ? slot : DEFAULT_ASSIGNED_SLOT);
        }
    }

    public void moveItem(String storageId, int toIndex) {
        List<String> items = this.getItems();
        int fromIndex = items.indexOf(storageId);
        if (fromIndex >= 0) {
            int clampedIndex = Math.max(0, Math.min(toIndex, items.size() - 1));
            if (fromIndex != clampedIndex) {
                items.remove(fromIndex);
                if (clampedIndex > items.size()) {
                    clampedIndex = items.size();
                }

                items.add(clampedIndex, storageId);
            }
        }
    }

    @Override
    public void loadProfile(JsonObject data) {
        String key = null;
        if (data.has(this.getProfileKey())) {
            key = this.getProfileKey();
        } else if (data.has(this.getName())) {
            key = this.getName();
        } else {
            for (String legacyProfileKey : this.getLegacyProfileKeys()) {
                if (data.has(legacyProfileKey)) {
                    key = legacyProfileKey;
                    break;
                }
            }
        }

        if (key != null) {
            this.getItems().clear();
            if (!this.priorityOrdered) this.assignedSlots.clear();
            JsonElement element = data.get(key);
            if (element.isJsonArray()) {
                for (JsonElement entry : element.getAsJsonArray()) {
                    if (entry != null && !entry.isJsonNull()) {
                        if (entry.isJsonPrimitive()) {
                            String storageId = entry.getAsString();
                            if (storageId != null && !storageId.isEmpty() && !this.containsItem(storageId)) {
                                super.addItem(storageId);
                                if (!this.priorityOrdered) this.assignedSlots.put(storageId, DEFAULT_ASSIGNED_SLOT);
                            }
                        } else if (entry.isJsonObject()) {
                            JsonObject object = entry.getAsJsonObject();
                            if (object.has("id")) {
                                String storageId = object.get("id").getAsString();
                                if (storageId != null && !storageId.isEmpty() && !this.containsItem(storageId)) {
                                    super.addItem(storageId);
                                    if (!this.priorityOrdered) {
                                        int slot = DEFAULT_ASSIGNED_SLOT;
                                        if (object.has("slot")
                                                && object.get("slot").isJsonPrimitive()) {
                                            int configuredSlot =
                                                    object.get("slot").getAsInt();
                                            if (configuredSlot >= 1 && configuredSlot <= 9) {
                                                slot = configuredSlot;
                                            }
                                        }

                                        this.assignedSlots.put(storageId, slot);
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Override
    public JsonArray toJsonArray() {
        if (this.priorityOrdered) {
            return super.toJsonArray();
        }

        JsonArray array = new JsonArray();

        for (String storageId : this.getItems()) {
            JsonObject object = new JsonObject();
            object.addProperty("id", storageId);
            object.add("slot", new JsonPrimitive(this.getAssignedSlot(storageId)));
            array.add(object);
        }

        return array;
    }
}
