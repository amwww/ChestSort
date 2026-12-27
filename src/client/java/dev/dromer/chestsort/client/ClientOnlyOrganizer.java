package dev.dromer.chestsort.client;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import dev.dromer.chestsort.net.payload.SortResultPayload;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

public final class ClientOnlyOrganizer {
    private ClientOnlyOrganizer() {
    }

    public static void organizeOpenContainer(Minecraft client, AbstractContainerMenu handler) {
        if (client == null || handler == null || client.player == null) return;

        if (ClientClickQueue.isActive() || ClientQuickMoveQueue.isActive()) {
            client.player.sendSystemMessage(Component.literal("ChestSort: Busy (action queue running)."));
            return;
        }

        if (!handler.getCarried().isEmpty()) {
            client.player.sendSystemMessage(Component.literal("ChestSort: Clear your cursor stack first."));
            return;
        }

        Inventory playerInv = client.player.getInventory();

        List<Slot> containerSlots = new ArrayList<>();
        for (Slot slot : handler.slots) {
            if (slot == null) continue;
            if (slot.container == playerInv) continue;
            containerSlots.add(slot);
        }

        containerSlots.sort(Comparator.comparingInt((Slot s) -> s.y).thenComparingInt(s -> s.x));

        int n = containerSlots.size();
        ItemStack[] sim = new ItemStack[n];
        for (int i = 0; i < n; i++) {
            ItemStack item = containerSlots.get(i).getItem();
            sim[i] = item.isEmpty() ? ItemStack.EMPTY : item.copy();
        }

        List<ClientClickQueue.ClickAction> actions = new ArrayList<>();
        int moveCount = 0;

        // Pass 1: merge identical partial stacks into earlier slots, updating simulated state.
        for (int targetIndex = 0; targetIndex < n; targetIndex++) {
            ItemStack targetStack = sim[targetIndex];
            if (targetStack.isEmpty()) continue;

            Slot targetSlot = containerSlots.get(targetIndex);
            int targetMax = Math.min(targetSlot.getMaxStackSize(targetStack), targetStack.getMaxStackSize());
            if (targetStack.getCount() >= targetMax) continue;

            for (int sourceIndex = targetIndex + 1; sourceIndex < n; sourceIndex++) {
                ItemStack sourceStack = sim[sourceIndex];
                if (sourceStack.isEmpty()) continue;
                if (!ItemStack.isSameItemSameComponents(targetStack, sourceStack)) continue;

                int space = targetMax - targetStack.getCount();
                if (space <= 0) break;

                int sourceCount = sourceStack.getCount();
                int move = Math.min(space, sourceCount);
                Slot sourceSlot = containerSlots.get(sourceIndex);

                actions.add(new ClientClickQueue.ClickAction(sourceSlot.index, 0, ContainerInput.PICKUP));
                actions.add(new ClientClickQueue.ClickAction(targetSlot.index, 0, ContainerInput.PICKUP));
                if (sourceCount > space) {
                    actions.add(new ClientClickQueue.ClickAction(sourceSlot.index, 0, ContainerInput.PICKUP));
                }
                moveCount++;

                targetStack.grow(move);
                if (sourceCount == move) {
                    sim[sourceIndex] = ItemStack.EMPTY;
                } else {
                    sourceStack.shrink(move);
                }

                if (targetStack.getCount() >= targetMax) break;
            }
        }

        // Build desired layout: group matching items together in first-seen order (full stacks first),
        // packed contiguously from the start of the container.
        List<List<ItemStack>> groups = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            ItemStack stack = sim[i];
            if (stack.isEmpty()) continue;

            List<ItemStack> matchedGroup = null;
            for (List<ItemStack> group : groups) {
                if (ItemStack.isSameItemSameComponents(group.get(0), stack)) {
                    matchedGroup = group;
                    break;
                }
            }
            if (matchedGroup == null) {
                matchedGroup = new ArrayList<>();
                groups.add(matchedGroup);
            }
            matchedGroup.add(stack.copy());
        }

        List<ItemStack> desired = new ArrayList<>(n);
        for (List<ItemStack> group : groups) {
            group.sort(Comparator.comparingInt(ItemStack::getCount).reversed());
            desired.addAll(group);
        }

        // Pass 2: move/swap stacks in `sim` to match `desired` contiguously from index 0.
        for (int targetIndex = 0; targetIndex < desired.size(); targetIndex++) {
            ItemStack want = desired.get(targetIndex);
            ItemStack current = sim[targetIndex];
            if (!current.isEmpty()
                    && current.getCount() == want.getCount()
                    && ItemStack.isSameItemSameComponents(current, want)) {
                continue;
            }

            int sourceIndex = -1;
            for (int i = targetIndex + 1; i < n; i++) {
                ItemStack candidate = sim[i];
                if (!candidate.isEmpty()
                        && candidate.getCount() == want.getCount()
                        && ItemStack.isSameItemSameComponents(candidate, want)) {
                    sourceIndex = i;
                    break;
                }
            }
            if (sourceIndex == -1) continue;

            Slot sourceSlot = containerSlots.get(sourceIndex);
            Slot targetSlot = containerSlots.get(targetIndex);

            actions.add(new ClientClickQueue.ClickAction(sourceSlot.index, 0, ContainerInput.PICKUP));
            actions.add(new ClientClickQueue.ClickAction(targetSlot.index, 0, ContainerInput.PICKUP));
            if (!current.isEmpty()) {
                actions.add(new ClientClickQueue.ClickAction(sourceSlot.index, 0, ContainerInput.PICKUP));
            }
            moveCount++;

            sim[targetIndex] = sim[sourceIndex];
            sim[sourceIndex] = current;
        }

        if (actions.isEmpty()) {
            client.player.sendSystemMessage(Component.literal("ChestSort: Nothing to organize."));
            return;
        }

        final int totalMoves = moveCount;
        String dimId = ClientContainerContext.dimensionId();
        long posLong = ClientContainerContext.posLong();

        ClientClickQueue.start(handler, actions, () -> {
            ClientSortNotificationState.set(new SortResultPayload(dimId, posLong, SortResultPayload.KIND_ORGANIZE, "", false, 0L, totalMoves, List.of()));

            if (client.player != null) {
                client.player.sendSystemMessage(Component.literal("ChestSort: Organize complete."));
            }
        });

        client.player.sendSystemMessage(Component.literal("ChestSort: Organizing..."));
    }
}
