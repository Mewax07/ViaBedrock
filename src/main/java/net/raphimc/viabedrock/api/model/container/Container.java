/*
 * This file is part of ViaBedrock - https://github.com/RaphiMC/ViaBedrock
 * Copyright (C) 2023-2026 RK_01/RaphiMC and contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package net.raphimc.viabedrock.api.model.container;

import com.viaversion.viaversion.api.connection.UserConnection;
import com.viaversion.viaversion.api.minecraft.BlockPosition;
import com.viaversion.viaversion.api.minecraft.item.Item;
import com.viaversion.viaversion.libs.mcstructs.text.TextComponent;
import net.raphimc.viabedrock.ViaBedrock;
import net.raphimc.viabedrock.api.model.container.player.InventoryContainer;
import net.raphimc.viabedrock.api.model.inventory.ItemStackRequestInfo;
import net.raphimc.viabedrock.api.util.PacketFactory;
import net.raphimc.viabedrock.protocol.data.enums.bedrock.generated.ContainerType;
import net.raphimc.viabedrock.protocol.data.enums.bedrock.generated.TextProcessingEventOrigin;
import net.raphimc.viabedrock.protocol.data.enums.java.generated.ClickType;
import net.raphimc.viabedrock.protocol.model.BedrockItem;
import net.raphimc.viabedrock.protocol.model.FullContainerName;
import net.raphimc.viabedrock.api.model.inventory.ItemStackRequestAction;
import net.raphimc.viabedrock.api.model.inventory.ItemStackRequestSlotInfo;
import net.raphimc.viabedrock.protocol.rewriter.ItemRewriter;
import net.raphimc.viabedrock.protocol.storage.InventoryRequestStorage;
import net.raphimc.viabedrock.protocol.storage.InventoryRequestTracker;
import net.raphimc.viabedrock.protocol.storage.InventoryTracker;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;

public abstract class Container {

	protected final UserConnection user;
	protected final byte containerId;
	protected final ContainerType type;
	protected final TextComponent title;
	protected final BlockPosition position;
	protected final BedrockItem[] items;
	protected final Set<String> validBlockTags;

	public Container(final UserConnection user, final byte containerId, final ContainerType type, final TextComponent title, final BlockPosition position, final int size, final String... validBlockTags) {
		this.user = user;
		this.containerId = containerId;
		this.type = type;
		this.title = title;
		this.position = position;
		this.items = BedrockItem.emptyArray(size);
		this.validBlockTags = Set.of(validBlockTags);
	}

	protected Container(final UserConnection user, final byte containerId, final ContainerType type, final TextComponent title, final BlockPosition position, final BedrockItem[] items, final Set<String> validBlockTags) {
		this.user = user;
		this.containerId = containerId;
		this.type = type;
		this.title = title;
		this.position = position;
		this.items = items;
		this.validBlockTags = validBlockTags;
	}

	public abstract FullContainerName getFullContainerName(int slot);

	public boolean handleClick(final int revision, final short javaSlot, final byte button, final ClickType action) {
		return this.handleClickOnContainer(revision, this, this.bedrockSlot(javaSlot), javaSlot, button, action, false);
	}

	protected boolean handleClickOnContainer(final int revision, Container container, int bedrockSlot, final short originalJavaSlot, final byte button, final ClickType action, final boolean slotAlreadyResolved) {
		InventoryTracker inventoryTracker = user.get(InventoryTracker.class);
		InventoryRequestTracker inventoryRequestTracker = user.get(InventoryRequestTracker.class);

		List<Container> prevContainers = new ArrayList<>();
		prevContainers.add(container.copy());
		Container prevCursorContainer = inventoryTracker.getHudContainer().copy();

		ItemStackRequestAction itemAction = switch (action) {
			case PICKUP -> {
				BedrockItem cursorItem = inventoryTracker.getHudContainer().getItem(0);

				if (originalJavaSlot == -999) {
					if (cursorItem.isEmpty()) yield null;
					int amountToDrop = button == 0 ? cursorItem.amount() : 1;
					BedrockItem finalCursorItem = cursorItem.copy();
					if (amountToDrop >= cursorItem.amount()) {
						finalCursorItem = BedrockItem.empty();
					} else {
						finalCursorItem.setAmount(cursorItem.amount() - amountToDrop);
					}
					inventoryTracker.getHudContainer().setItem(0, finalCursorItem);
					yield new ItemStackRequestAction.DropAction(
							amountToDrop,
							new ItemStackRequestSlotInfo(inventoryTracker.getHudContainer().getFullContainerName(0), (byte) 0, cursorItem.netId()),
							false
					);
				}

				// Fallback vers l'inventaire du joueur pour les containers externes (coffres, etc.)
				// Seulement si le slot n'a pas déjà été résolu par InventoryContainer
				if (!slotAlreadyResolved && !(container instanceof InventoryContainer) && (bedrockSlot < 0 || bedrockSlot >= container.getItems().length)) {
					Container inventoryContainer = inventoryTracker.getInventoryContainer();
					int invSlot = inventoryContainer.bedrockSlot(originalJavaSlot - container.getItems().length + 9);
					if (invSlot < 0 || invSlot >= inventoryContainer.getItems().length) {
						ViaBedrock.getPlatform().getLogger().log(Level.WARNING, "Tried to handle click for " + container.type() + ", but slot was out of bounds (" + originalJavaSlot + ")");
						yield null;
					}
					bedrockSlot = invSlot;
					container = inventoryContainer;
					prevContainers.add(container.copy());
				} else if (bedrockSlot < 0 || bedrockSlot >= container.getItems().length) {
					ViaBedrock.getPlatform().getLogger().log(Level.WARNING, "Tried to handle click for " + container.type() + ", but bedrockSlot was out of bounds (" + bedrockSlot + ")");
					yield null;
				}

				BedrockItem item = container.getItem(bedrockSlot);
				if (item.isEmpty() && cursorItem.isEmpty()) yield null;

				if (cursorItem.isEmpty()) {
					int amountToTake = button == 0 ? item.amount() : (item.amount() + 1) / 2;
					BedrockItem finalCursorItem = item.copy();
					finalCursorItem.setAmount(amountToTake);
					inventoryTracker.getHudContainer().setItem(0, finalCursorItem);
					BedrockItem finalContainerItem = item.copy();
					if (amountToTake >= item.amount()) {
						finalContainerItem = BedrockItem.empty();
					} else {
						finalContainerItem.setAmount(item.amount() - amountToTake);
					}
					container.setItem(bedrockSlot, finalContainerItem);
					yield new ItemStackRequestAction.TakeAction(
							amountToTake,
							new ItemStackRequestSlotInfo(container.getFullContainerName(bedrockSlot), (byte) bedrockSlot, finalCursorItem.netId()),
							new ItemStackRequestSlotInfo(inventoryTracker.getHudContainer().getFullContainerName(0), (byte) 0, 0)
					);
				} else {
					if (item.isEmpty() || (!item.isDifferent(cursorItem) && item.amount() < 64)) {
						int amt = button == 0 ? cursorItem.amount() : 1;
						int amountToPlace = item.isDifferent(cursorItem) ? amt : Math.min(64 - item.amount(), cursorItem.amount());
						final int containerNetId = item.netId() != null ? item.netId() : 0;
						BedrockItem finalContainerItem = item.copy();
						if (item.isDifferent(cursorItem)) {
							finalContainerItem = cursorItem.copy();
							finalContainerItem.setAmount(amountToPlace);
						} else {
							finalContainerItem.setAmount(item.amount() + amountToPlace);
						}
						container.setItem(bedrockSlot, finalContainerItem);
						final int cursorNetId = cursorItem.netId();
						BedrockItem finalCursorItem = cursorItem.copy();
						if (amountToPlace >= cursorItem.amount()) {
							finalCursorItem = BedrockItem.empty();
						} else {
							finalCursorItem.setAmount(cursorItem.amount() - amountToPlace);
						}
						inventoryTracker.getHudContainer().setItem(0, finalCursorItem);
						yield new ItemStackRequestAction.PlaceAction(
								amountToPlace,
								new ItemStackRequestSlotInfo(inventoryTracker.getHudContainer().getFullContainerName(0), (byte) 0, cursorNetId),
								new ItemStackRequestSlotInfo(container.getFullContainerName(bedrockSlot), (byte) bedrockSlot, containerNetId)
						);
					} else {
						BedrockItem cursorCopy = cursorItem.copy();
						BedrockItem itemCopy = item.copy();
						container.setItem(bedrockSlot, cursorCopy);
						inventoryTracker.getHudContainer().setItem(0, itemCopy);
						yield new ItemStackRequestAction.SwapAction(
								new ItemStackRequestSlotInfo(inventoryTracker.getHudContainer().getFullContainerName(0), (byte) 0, cursorItem.netId()),
								new ItemStackRequestSlotInfo(container.getFullContainerName(bedrockSlot), (byte) bedrockSlot, item.netId())
						);
					}
				}
			}
			case SWAP -> {
				if (button < 0 || button > 8) yield null;

				Container hotbarContainer = inventoryTracker.getInventoryContainer();

				// Fallback vers l'inventaire pour les containers externes
				if (!slotAlreadyResolved && !(container instanceof InventoryContainer) && (bedrockSlot < 0 || bedrockSlot >= container.getItems().length)) {
					ViaBedrock.getPlatform().getLogger().log(Level.WARNING, "Tried to handle swap for " + container.type() + ", but slot was out of bounds (" + originalJavaSlot + ")");
					yield null;
				} else if (bedrockSlot < 0 || bedrockSlot >= container.getItems().length) {
					ViaBedrock.getPlatform().getLogger().log(Level.WARNING, "Tried to handle swap for " + container.type() + ", but bedrockSlot was out of bounds (" + bedrockSlot + ")");
					yield null;
				}

				BedrockItem item = container.getItem(bedrockSlot).copy();
				BedrockItem hotbarItem = hotbarContainer.getItem(button).copy();

				if (item.isEmpty() && hotbarItem.isEmpty()) yield null;

				container.setItem(bedrockSlot, hotbarItem);
				hotbarContainer.setItem(button, item);

				if (hotbarItem.isEmpty()) {
					yield new ItemStackRequestAction.PlaceAction(
							item.amount(),
							new ItemStackRequestSlotInfo(container.getFullContainerName(bedrockSlot), (byte) bedrockSlot, item.netId()),
							new ItemStackRequestSlotInfo(hotbarContainer.getFullContainerName(button), button, 0)
					);
				} else if (item.isEmpty()) {
					yield new ItemStackRequestAction.PlaceAction(
							hotbarItem.amount(),
							new ItemStackRequestSlotInfo(hotbarContainer.getFullContainerName(button), button, hotbarItem.netId()),
							new ItemStackRequestSlotInfo(container.getFullContainerName(bedrockSlot), (byte) bedrockSlot, 0)
					);
				} else {
					yield new ItemStackRequestAction.SwapAction(
							new ItemStackRequestSlotInfo(hotbarContainer.getFullContainerName(button), (byte) button, hotbarItem.netId()),
							new ItemStackRequestSlotInfo(container.getFullContainerName(bedrockSlot), (byte) bedrockSlot, item.netId())
					);
				}
			}
			case QUICK_MOVE -> {
				if (true) yield null;
				yield null;
			}
			case THROW -> {
				if (originalJavaSlot == -999) {
					BedrockItem cursorItem = inventoryTracker.getHudContainer().getItem(0);
					if (cursorItem.isEmpty()) yield null;
					int amountToDrop = button == 0 ? cursorItem.amount() : 1;
					BedrockItem finalCursorItem = cursorItem.copy();
					if (amountToDrop >= cursorItem.amount()) {
						finalCursorItem = BedrockItem.empty();
					} else {
						finalCursorItem.setAmount(cursorItem.amount() - amountToDrop);
					}
					inventoryTracker.getHudContainer().setItem(0, finalCursorItem);
					yield new ItemStackRequestAction.DropAction(
							amountToDrop,
							new ItemStackRequestSlotInfo(inventoryTracker.getHudContainer().getFullContainerName(0), (byte) 0, cursorItem.netId()),
							false
					);
				}

				// Fallback vers l'inventaire pour les containers externes
				if (!slotAlreadyResolved && !(container instanceof InventoryContainer) && (bedrockSlot < 0 || bedrockSlot >= container.getItems().length)) {
					Container inventoryContainer = inventoryTracker.getInventoryContainer();
					int invSlot = inventoryContainer.bedrockSlot(originalJavaSlot - container.getItems().length + 9);
					if (invSlot < 0 || invSlot >= inventoryContainer.getItems().length) {
						ViaBedrock.getPlatform().getLogger().log(Level.WARNING, "Tried to handle throw for " + container.type() + ", but slot was out of bounds (" + originalJavaSlot + ")");
						yield null;
					}
					bedrockSlot = invSlot;
					container = inventoryContainer;
					prevContainers.add(container.copy());
				} else if (bedrockSlot < 0 || bedrockSlot >= container.getItems().length) {
					ViaBedrock.getPlatform().getLogger().log(Level.WARNING, "Tried to handle throw for " + container.type() + ", but bedrockSlot was out of bounds (" + bedrockSlot + ")");
					yield null;
				}

				BedrockItem item = container.getItem(bedrockSlot);
				if (item.isEmpty()) yield null;

				int amountToDrop = button == 0 ? 1 : item.amount();
				BedrockItem finalContainerItem = item.copy();
				if (amountToDrop >= item.amount()) {
					finalContainerItem = BedrockItem.empty();
				} else {
					finalContainerItem.setAmount(item.amount() - amountToDrop);
				}
				container.setItem(bedrockSlot, finalContainerItem);
				yield new ItemStackRequestAction.DropAction(
						amountToDrop,
						new ItemStackRequestSlotInfo(container.getFullContainerName(bedrockSlot), (byte) bedrockSlot, item.netId()),
						false
				);
			}
			default -> null;
		};

		if (itemAction == null) return false;

		ItemStackRequestInfo request = new ItemStackRequestInfo(
				inventoryRequestTracker.nextRequestId(),
				List.of(itemAction),
				List.of(),
				TextProcessingEventOrigin.unknown
		);

		inventoryRequestTracker.addRequest(new InventoryRequestStorage(request, revision, prevCursorContainer, prevContainers));
		PacketFactory.sendBedrockInventoryRequest(user, new ItemStackRequestInfo[]{request});
		return true;
	}

	public boolean handleButtonClick(final int button) {
		return false;
	}

	public void clearItems() {
		for (int i = 0; i < this.items.length; i++) {
			this.items[i] = BedrockItem.empty();
		}
	}

	public Item getJavaItem(final int slot) {
		return this.user.get(ItemRewriter.class).javaItem(this.getItem(slot));
	}

	public Item[] getJavaItems() {
		return this.user.get(ItemRewriter.class).javaItems(this.items);
	}

	public BedrockItem getItem(final int slot) {
		return this.items[slot];
	}

	public BedrockItem[] getItems() {
		return Arrays.copyOf(this.items, this.items.length);
	}

	public boolean setItem(final int bedrockSlot, final BedrockItem item) {
		if (bedrockSlot < 0 || bedrockSlot >= this.items.length) {
			ViaBedrock.getPlatform().getLogger().log(Level.WARNING, "Tried to set item for " + this.type + ", but bedrockSlot was out of bounds (" + bedrockSlot + ")");
			return false;
		}

		final BedrockItem oldItem = this.items[bedrockSlot];
		this.items[bedrockSlot] = item;
		this.onSlotChanged(bedrockSlot, oldItem, item);
		return true;
	}

	public boolean setItems(final BedrockItem[] items) {
		if (items.length != this.items.length) {
			ViaBedrock.getPlatform().getLogger().log(Level.WARNING, "Tried to set items for " + this.type + ", but items array length was not correct (" + items.length + " != " + this.items.length + ")");
			return false;
		}

		for (int i = 0; i < items.length; i++) {
			this.setItem(i, items[i]);
		}
		return true;
	}

	public int javaSlot(final int bedrockSlot) {
		return bedrockSlot;
	}

	public int bedrockSlot(final int javaSlot) {
		return javaSlot;
	}

	public byte javaContainerId() {
		return this.containerId();
	}

	public int size() {
		return this.items.length;
	}

	public byte containerId() {
		return this.containerId;
	}

	public ContainerType type() {
		return this.type;
	}

	public TextComponent title() {
		return this.title;
	}

	public BlockPosition position() {
		return this.position;
	}

	public boolean isValidBlockTag(final String tag) {
		if (tag == null) {
			return false;
		} else {
			return this.validBlockTags.contains(tag);
		}
	}

	protected void onSlotChanged(final int slot, final BedrockItem oldItem, final BedrockItem newItem) {
	}

	public Container copy() { // TODO: This probably isnt the best way to do this
		BedrockItem[] itemsCopy = Arrays.copyOf(this.items, this.items.length);
		return new Container(this.user, this.containerId, this.type, this.title, this.position, itemsCopy, this.validBlockTags) {
			@Override
			public FullContainerName getFullContainerName(int slot) {
				return Container.this.getFullContainerName(slot);
			}
		};
	}

	public short translateContainerData(int containerData) {
		ViaBedrock.getPlatform().getLogger().log(Level.WARNING, "translateContainerData not implemented for container type: " + this.type);
		return -1;
	}
}
