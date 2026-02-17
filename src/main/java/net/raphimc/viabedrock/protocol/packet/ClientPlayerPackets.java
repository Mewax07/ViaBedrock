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
package net.raphimc.viabedrock.protocol.packet;

import com.viaversion.viaversion.api.minecraft.BlockFace;
import com.viaversion.viaversion.api.minecraft.BlockPosition;
import com.viaversion.viaversion.api.protocol.packet.PacketWrapper;
import com.viaversion.viaversion.api.protocol.remapper.PacketHandler;
import com.viaversion.viaversion.api.protocol.remapper.PacketHandlers;
import com.viaversion.viaversion.api.type.Types;
import com.viaversion.viaversion.protocols.v1_21_5to1_21_6.packet.ServerboundPackets1_21_6;
import com.viaversion.viaversion.protocols.v1_21_9to1_21_11.packet.ClientboundPackets1_21_11;
import com.viaversion.viaversion.util.Pair;
import net.raphimc.viabedrock.ViaBedrock;
import net.raphimc.viabedrock.api.model.container.Container;
import net.raphimc.viabedrock.api.model.container.block.AnvilContainer;
import net.raphimc.viabedrock.api.model.container.block.BeaconContainer;
import net.raphimc.viabedrock.api.model.container.player.InventoryContainer;
import net.raphimc.viabedrock.api.model.entity.ClientPlayerEntity;
import net.raphimc.viabedrock.api.model.entity.Entity;
import net.raphimc.viabedrock.api.model.inventory.*;
import net.raphimc.viabedrock.api.model.map.MapDecoration;
import net.raphimc.viabedrock.api.model.map.MapObject;
import net.raphimc.viabedrock.api.model.map.MapTrackedObject;
import net.raphimc.viabedrock.api.util.BitSets;
import net.raphimc.viabedrock.api.util.EnumUtil;
import net.raphimc.viabedrock.api.util.MathUtil;
import net.raphimc.viabedrock.api.util.PacketFactory;
import net.raphimc.viabedrock.protocol.BedrockProtocol;
import net.raphimc.viabedrock.protocol.ClientboundBedrockPackets;
import net.raphimc.viabedrock.protocol.ServerboundBedrockPackets;
import net.raphimc.viabedrock.protocol.data.ProtocolConstants;
import net.raphimc.viabedrock.protocol.data.enums.Direction;
import net.raphimc.viabedrock.protocol.data.enums.bedrock.ItemUseInventoryTransaction_TriggerType;
import net.raphimc.viabedrock.protocol.data.enums.bedrock.generated.*;
import net.raphimc.viabedrock.protocol.data.enums.java.*;
import net.raphimc.viabedrock.protocol.data.enums.java.generated.*;
import net.raphimc.viabedrock.protocol.model.BedrockItem;
import net.raphimc.viabedrock.protocol.model.Position2f;
import net.raphimc.viabedrock.protocol.model.Position3f;
import net.raphimc.viabedrock.protocol.rewriter.GameTypeRewriter;
import net.raphimc.viabedrock.protocol.rewriter.InventoryTransactionRewriter;
import net.raphimc.viabedrock.protocol.rewriter.ItemRewriter;
import net.raphimc.viabedrock.protocol.storage.*;
import net.raphimc.viabedrock.protocol.types.BedrockTypes;
import net.raphimc.viabedrock.protocol.util.JavaMapPaletteUtil;
import net.raphimc.viabedrock.protocol.util.ProtocolUtil;

import java.util.*;
import java.util.logging.Level;

public class ClientPlayerPackets {

	private static final int MAP_FLAGS_ALL = ClientboundMapItemDataPacket_Type.Creation.getValue() | ClientboundMapItemDataPacket_Type.DecorationUpdate.getValue() | ClientboundMapItemDataPacket_Type.TextureUpdate.getValue();

	private static final PacketHandler CLIENT_PLAYER_GAME_MODE_INFO_UPDATE = wrapper -> {
		final ClientPlayerEntity clientPlayer = wrapper.user().get(EntityTracker.class).getClientPlayer();

		final PacketWrapper playerInfoUpdate = PacketWrapper.create(ClientboundPackets1_21_11.PLAYER_INFO_UPDATE, wrapper.user());
		playerInfoUpdate.write(Types.PROFILE_ACTIONS_ENUM1_21_4, BitSets.create(8, PlayerInfoUpdateAction.UPDATE_GAME_MODE)); // actions
		playerInfoUpdate.write(Types.VAR_INT, 1); // length
		playerInfoUpdate.write(Types.UUID, clientPlayer.javaUuid()); // uuid
		playerInfoUpdate.write(Types.VAR_INT, clientPlayer.javaGameMode().ordinal()); // game mode
		playerInfoUpdate.send(BedrockProtocol.class);
	};

	private static final PacketHandler CLIENT_PLAYER_GAME_MODE_UPDATE = wrapper -> {
		final ClientPlayerEntity clientPlayer = wrapper.user().get(EntityTracker.class).getClientPlayer();
		PacketFactory.sendJavaGameEvent(wrapper.user(), GameEventType.CHANGE_GAME_MODE, clientPlayer.javaGameMode().ordinal());
	};

	public static void register(final BedrockProtocol protocol) {
		protocol.registerClientbound(ClientboundBedrockPackets.RESPAWN, ClientboundPackets1_21_11.RESPAWN, wrapper -> {
			final Position3f position = wrapper.read(BedrockTypes.POSITION_3F); // position
			final byte rawState = wrapper.read(Types.BYTE); // state
			final PlayerRespawnState state = PlayerRespawnState.getByValue(rawState);
			if (state == null) {
				ViaBedrock.getPlatform().getLogger().log(Level.WARNING, "Unknown PlayerRespawnState: " + rawState);
				wrapper.cancel();
				return;
			}
			wrapper.read(BedrockTypes.UNSIGNED_VAR_LONG); // entity runtime id

			switch (state) {
				case ReadyToSpawn -> {
					final ClientPlayerEntity clientPlayer = wrapper.user().get(EntityTracker.class).getClientPlayer();
					clientPlayer.setPosition(position);

					if (clientPlayer.isInitiallySpawned()) {
						final GameSessionStorage gameSession = wrapper.user().get(GameSessionStorage.class);
						final GameRulesStorage gameRulesStorage = wrapper.user().get(GameRulesStorage.class);
						final ChunkTracker chunkTracker = wrapper.user().get(ChunkTracker.class);
						final InventoryTracker inventoryTracker = wrapper.user().get(InventoryTracker.class);

						if (clientPlayer.isDead() && !gameRulesStorage.<Boolean>getGameRule("keepInventory")) {
							inventoryTracker.getInventoryContainer().clearItems();
							inventoryTracker.getOffhandContainer().clearItems();
							inventoryTracker.getArmorContainer().clearItems();
							inventoryTracker.getHudContainer().clearItems();
							// TODO: InventoryTransactionPacket(legacyRequestId=0, legacySlots=[], actions=[], transactionType=INVENTORY_MISMATCH, actionType=0, entityRuntimeId=0, blockPosition=null, blockFace=0, hotbarSlot=0, itemInHand=null, playerPosition=null, clickPosition=null, headPosition=null, usingNetIds=false, blockDefinition=null)
						}
						clientPlayer.clearEffects();

						clientPlayer.setHealth(clientPlayer.attributes().get("minecraft:health").maxValue());
						clientPlayer.sendPlayerActionPacketToServer(PlayerActionType.Respawn, -1);
						wrapper.write(Types.VAR_INT, chunkTracker.getDimension().ordinal()); // dimension id
						wrapper.write(Types.STRING, chunkTracker.getDimension().getKey()); // dimension name
						wrapper.write(Types.LONG, 0L); // hashed seed
						wrapper.write(Types.BYTE, (byte) clientPlayer.javaGameMode().ordinal()); // game mode
						wrapper.write(Types.BYTE, (byte) -1); // previous game mode
						wrapper.write(Types.BOOLEAN, false); // is debug
						wrapper.write(Types.BOOLEAN, gameSession.isFlatGenerator()); // is flat
						wrapper.write(Types.OPTIONAL_GLOBAL_POSITION, null); // last death position
						wrapper.write(Types.VAR_INT, 0); // portal cooldown
						wrapper.write(Types.VAR_INT, 64); // sea level
						wrapper.write(Types.BYTE, (byte) 0x03); // keep data mask
						wrapper.send(BedrockProtocol.class);
						clientPlayer.sendAttribute("minecraft:health"); // Ensure health is synced
						clientPlayer.setAbilities(clientPlayer.abilities()); // Java client always resets abilities on respawn. Resend them
						PacketFactory.sendJavaGameEvent(wrapper.user(), GameEventType.LEVEL_CHUNKS_LOAD_START, 0F);
						if (gameRulesStorage.getGameRule("keepInventory")) {
							PacketFactory.sendJavaContainerSetContent(wrapper.user(), inventoryTracker.getInventoryContainer()); // Java client always resets inventory on respawn. Resend it
						}
						inventoryTracker.getInventoryContainer().sendSelectedHotbarSlotToClient(); // Java client always resets selected hotbar slot on respawn. Resend it
					}
					wrapper.cancel();

					clientPlayer.sendPlayerPositionPacketToClient(Relative.NONE);
				}
				case SearchingForSpawn, ClientReadyToSpawn -> wrapper.cancel();
				default -> throw new IllegalStateException("Unhandled PlayerRespawnState: " + state);
			}
		});
		protocol.registerClientbound(ClientboundBedrockPackets.PLAYER_ACTION, null, wrapper -> {
			wrapper.cancel();
			wrapper.read(BedrockTypes.UNSIGNED_VAR_LONG); // entity runtime id
			final int rawAction = wrapper.read(BedrockTypes.VAR_INT); // action
			final PlayerActionType action = PlayerActionType.getByValue(rawAction);
			if (action == null) {
				ViaBedrock.getPlatform().getLogger().log(Level.WARNING, "Unknown PlayerActionType: " + rawAction);
				return;
			}
			wrapper.read(BedrockTypes.BLOCK_POSITION); // block position
			wrapper.read(BedrockTypes.BLOCK_POSITION); // result position
			wrapper.read(BedrockTypes.VAR_INT); // face

			if (action == PlayerActionType.ChangeDimensionAck) {
				final ClientPlayerEntity clientPlayer = wrapper.user().get(EntityTracker.class).getClientPlayer();
				if (clientPlayer.dimensionChangeInfo() != null) {
					clientPlayer.sendPlayerActionPacketToServer(PlayerActionType.ChangeDimensionAck);
					PacketFactory.sendBedrockLoadingScreen(wrapper.user(), ServerboundLoadingScreenPacketType.EndLoadingScreen, clientPlayer.dimensionChangeInfo().loadingScreenId());
					clientPlayer.sendPlayerPositionPacketToClient(Relative.NONE);
					PacketFactory.sendJavaGameEvent(wrapper.user(), GameEventType.LEVEL_CHUNKS_LOAD_START, 0F);
					clientPlayer.setDimensionChangeInfo(null);
				}
			}
		});
		protocol.registerClientbound(ClientboundBedrockPackets.CORRECT_PLAYER_MOVE_PREDICTION, ClientboundPackets1_21_11.PLAYER_POSITION, wrapper -> {
			final GameSessionStorage gameSession = wrapper.user().get(GameSessionStorage.class);

			final byte rawRewindType = wrapper.read(Types.BYTE); // rewind type
			final RewindType rewindType = RewindType.getByValue(rawRewindType);
			if (rewindType == null) {
				ViaBedrock.getPlatform().getLogger().log(Level.WARNING, "Unknown RewindType: " + rawRewindType);
				return;
			}
			final Position3f position = wrapper.read(BedrockTypes.POSITION_3F); // position
			wrapper.read(BedrockTypes.POSITION_3F); // position delta
			wrapper.read(BedrockTypes.POSITION_2F); // vehicle rotation
			if (wrapper.read(Types.BOOLEAN)) {
				wrapper.read(BedrockTypes.FLOAT_LE); // vehicle angular velocity
			}
			switch (rewindType) {
				case Player -> {
					final ClientPlayerEntity clientPlayer = wrapper.user().get(EntityTracker.class).getClientPlayer();
					final boolean onGround = wrapper.read(Types.BOOLEAN); // on ground
					final long tick = wrapper.read(BedrockTypes.UNSIGNED_VAR_LONG); // tick
					if (tick > clientPlayer.age() || tick < clientPlayer.age() - gameSession.getMovementRewindHistorySize()) {
						wrapper.cancel();
						return;
					}

					clientPlayer.setPosition(position);
					clientPlayer.setOnGround(onGround);
					clientPlayer.writePlayerPositionPacketToClient(wrapper, Relative.union(Relative.ROTATION, Relative.VELOCITY), true);
				}
				case Vehicle -> wrapper.cancel();
				default -> throw new IllegalStateException("Unhandled RewindType: " + rewindType);
			}
		});
		protocol.registerClientbound(ClientboundBedrockPackets.SET_PLAYER_GAME_TYPE, null, new PacketHandlers() {
			@Override
			protected void register() {
				handler(wrapper -> {
					wrapper.cancel();
					wrapper.user().get(EntityTracker.class).getClientPlayer().setGameType(GameType.getByValue(wrapper.read(BedrockTypes.VAR_INT), GameType.Undefined)); // game type
				});
				handler(CLIENT_PLAYER_GAME_MODE_INFO_UPDATE);
				handler(CLIENT_PLAYER_GAME_MODE_UPDATE);
			}
		});
		protocol.registerClientbound(ClientboundBedrockPackets.SET_DEFAULT_GAME_TYPE, null, new PacketHandlers() {
			@Override
			protected void register() {
				handler(wrapper -> {
					wrapper.cancel();
					wrapper.user().get(GameSessionStorage.class).setLevelGameType(GameType.getByValue(wrapper.read(BedrockTypes.VAR_INT), GameType.Undefined)); // game type
					wrapper.user().get(EntityTracker.class).getClientPlayer().updateJavaGameMode();
				});
				handler(CLIENT_PLAYER_GAME_MODE_INFO_UPDATE);
				handler(CLIENT_PLAYER_GAME_MODE_UPDATE);
			}
		});
		protocol.registerClientbound(ClientboundBedrockPackets.UPDATE_PLAYER_GAME_TYPE, ClientboundPackets1_21_11.PLAYER_INFO_UPDATE, wrapper -> {
			final GameSessionStorage gameSession = wrapper.user().get(GameSessionStorage.class);
			final ClientPlayerEntity clientPlayer = wrapper.user().get(EntityTracker.class).getClientPlayer();
			final PlayerListStorage playerList = wrapper.user().get(PlayerListStorage.class);

			final GameType gameType = GameType.getByValue(wrapper.read(BedrockTypes.VAR_INT), GameType.Undefined); // game type
			final long entityUniqueId = wrapper.read(BedrockTypes.VAR_LONG); // entity unique id
			wrapper.read(BedrockTypes.UNSIGNED_VAR_LONG); // tick

			final Pair<UUID, String> playerListEntry = playerList.getPlayer(entityUniqueId);
			if (playerListEntry == null) {
				wrapper.cancel();
				return;
			}

			wrapper.write(Types.PROFILE_ACTIONS_ENUM1_21_4, BitSets.create(8, PlayerInfoUpdateAction.UPDATE_GAME_MODE)); // actions
			wrapper.write(Types.VAR_INT, 1); // length
			wrapper.write(Types.UUID, playerListEntry.key()); // uuid
			wrapper.write(Types.VAR_INT, GameTypeRewriter.getEffectiveGameMode(gameType, gameSession.getLevelGameType()).ordinal()); // game mode

			if (playerListEntry.key().equals(clientPlayer.javaUuid())) {
				clientPlayer.setGameType(gameType);
				CLIENT_PLAYER_GAME_MODE_UPDATE.handle(wrapper);
			}
		});
		protocol.registerClientbound(ClientboundBedrockPackets.UPDATE_ADVENTURE_SETTINGS, null, wrapper -> {
			wrapper.cancel();
			wrapper.read(Types.BOOLEAN); // no player vs mobs
			wrapper.read(Types.BOOLEAN); // no mobs vs player
			wrapper.user().get(GameSessionStorage.class).setImmutableWorld(wrapper.read(Types.BOOLEAN)); // immutable world
			wrapper.read(Types.BOOLEAN); // show name tags
			wrapper.read(Types.BOOLEAN); // auto jump
		});
		protocol.registerClientbound(ClientboundBedrockPackets.OPEN_SIGN, ClientboundPackets1_21_11.OPEN_SIGN_EDITOR, new PacketHandlers() {
			@Override
			protected void register() {
				map(BedrockTypes.BLOCK_POSITION, Types.BLOCK_POSITION1_14); // position
				map(Types.BOOLEAN); // front
			}
		});

		protocol.registerServerbound(ServerboundPackets1_21_6.CLIENT_COMMAND, ServerboundBedrockPackets.RESPAWN, wrapper -> {
			final ClientPlayerEntity clientPlayer = wrapper.user().get(EntityTracker.class).getClientPlayer();
			final ClientCommandAction action = ClientCommandAction.values()[wrapper.read(Types.VAR_INT)]; // action

			switch (action) {
				case PERFORM_RESPAWN -> {
					wrapper.write(BedrockTypes.POSITION_3F, Position3f.ZERO); // position
					wrapper.write(Types.BYTE, (byte) PlayerRespawnState.ClientReadyToSpawn.getValue()); // state
					wrapper.write(BedrockTypes.UNSIGNED_VAR_LONG, clientPlayer.runtimeId()); // entity runtime id
				}
				case REQUEST_STATS -> wrapper.cancel();
				default -> throw new IllegalStateException("Unhandled ClientCommandAction: " + action);
			}
		});
		protocol.registerServerbound(ServerboundPackets1_21_6.PLAYER_COMMAND, null, wrapper -> {
			wrapper.cancel();
			final ClientPlayerEntity clientPlayer = wrapper.user().get(EntityTracker.class).getClientPlayer();
			wrapper.read(Types.VAR_INT); // entity id
			final PlayerCommandAction action = PlayerCommandAction.values()[wrapper.read(Types.VAR_INT)]; // action
			final int data = wrapper.read(Types.VAR_INT); // data

			switch (action) {
				case START_SPRINTING -> {
					clientPlayer.setSprinting(true);
					clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.StartSprinting);
				}
				case STOP_SPRINTING -> {
					clientPlayer.setSprinting(false);
					clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.StopSprinting);
				}
				default -> throw new IllegalStateException("Unhandled PlayerCommandAction: " + action);
			}
		});
		protocol.registerServerbound(ServerboundPackets1_21_6.PLAYER_ACTION, null, wrapper -> {
			wrapper.cancel();
			final GameSessionStorage gameSession = wrapper.user().get(GameSessionStorage.class);
			final ClientPlayerEntity clientPlayer = wrapper.user().get(EntityTracker.class).getClientPlayer();
			final ChunkTracker chunkTracker = wrapper.user().get(ChunkTracker.class);
			final InventoryTransactionRewriter inventoryTransactionRewriter = wrapper.user().get(InventoryTransactionRewriter.class);
			final InventoryTracker inventoryTracker = wrapper.user().get(InventoryTracker.class);
			final PlayerActionAction action = PlayerActionAction.values()[wrapper.read(Types.VAR_INT)]; // action
			final BlockPosition position = wrapper.read(Types.BLOCK_POSITION1_14); // block position
			final Direction direction = Direction.values()[wrapper.read(Types.UNSIGNED_BYTE)]; // face
			final int sequence = wrapper.read(Types.VAR_INT); // sequence number

			final boolean isMining = action == PlayerActionAction.START_DESTROY_BLOCK || action == PlayerActionAction.ABORT_DESTROY_BLOCK || action == PlayerActionAction.STOP_DESTROY_BLOCK;
			if (isMining && (gameSession.isImmutableWorld() || !clientPlayer.abilities().getBooleanValue(AbilitiesIndex.Mine))) {
				// TODO: Prevent breaking and cancel any packets that would be sent (swing, player action)
				BedrockProtocol.kickForIllegalState(wrapper.user(), "Breaking blocks in protected areas is not handled yet by ViaBedrock");
				PacketFactory.sendJavaBlockUpdate(wrapper.user(), position, chunkTracker.getJavaBlockState(position));
				PacketFactory.sendJavaBlockChangedAck(wrapper.user(), sequence);
				return;
			}

			// TODO: Block breaking: Send correct inventory transactions

			switch (action) {
				case START_DESTROY_BLOCK -> {
					clientPlayer.sendSwingPacketToServer();
					clientPlayer.cancelNextSwingPacket();
					clientPlayer.setBlockBreakingInfo(new ClientPlayerEntity.BlockBreakingInfo(position, direction));
					// TODO: Handle instant breaking
					// TODO: Handle creative mode mining
					// TODO: Test breaking fire
					// TODO: The java client keeps spamming swing packets while waiting for the block break cooldown. Those need to be cancelled

					clientPlayer.addAuthInputBlockAction(new ClientPlayerEntity.AuthInputBlockAction(PlayerActionType.StartDestroyBlock, position, direction.ordinal()));
				}
				case ABORT_DESTROY_BLOCK -> {
					clientPlayer.setBlockBreakingInfo(null);
					clientPlayer.addAuthInputBlockAction(new ClientPlayerEntity.AuthInputBlockAction(PlayerActionType.AbortDestroyBlock, position, 0/*TODO: Figure this value out*/));
				}
				case STOP_DESTROY_BLOCK -> {
					clientPlayer.cancelNextSwingPacket();
					clientPlayer.setBlockBreakingInfo(null);

					if (!gameSession.isBlockBreakingServerAuthoritative()) {
						clientPlayer.addAuthInputBlockAction(new ClientPlayerEntity.AuthInputBlockAction(PlayerActionType.StopDestroyBlock));
						clientPlayer.addAuthInputBlockAction(new ClientPlayerEntity.AuthInputBlockAction(PlayerActionType.CrackBlock, position, direction.ordinal()));
						clientPlayer.addAuthInputBlockAction(new ClientPlayerEntity.AuthInputBlockAction(PlayerActionType.AbortDestroyBlock, position, 0));
					} else {
						clientPlayer.addAuthInputBlockAction(new ClientPlayerEntity.AuthInputBlockAction(PlayerActionType.ContinueDestroyBlock, position, direction.ordinal()));
						clientPlayer.addAuthInputBlockAction(new ClientPlayerEntity.AuthInputBlockAction(PlayerActionType.PredictDestroyBlock, position, direction.ordinal()));
						clientPlayer.addAuthInputBlockAction(new ClientPlayerEntity.AuthInputBlockAction(PlayerActionType.AbortDestroyBlock, position, 0));
					}

					chunkTracker.handleBlockChange(position, 0, chunkTracker.airId());
					PacketFactory.sendJavaBlockUpdate(wrapper.user(), position, 0);
				}
				case DROP_ALL_ITEMS, DROP_ITEM -> {
					// TODO: Implement DROP_ALL_ITEMS, DROP_ITEM (Currently experimental)
					final BedrockItem currentItem = inventoryTracker.getInventoryContainer().getSelectedHotbarItem();

					wrapper.cancel();
					if (currentItem.isEmpty()) {
						return;
					}

					BedrockItem predictedAmount = currentItem.copy();
					if (action == PlayerActionAction.DROP_ITEM) {
						predictedAmount.setAmount(1); // Drop a single item
					}

					BedrockItem predictedToItem = currentItem.copy();
					if (action == PlayerActionAction.DROP_ITEM) {
						if (predictedToItem.amount() > 1) {
							predictedToItem.setAmount(currentItem.amount() - 1);
						} else {
							predictedToItem = BedrockItem.empty();
						}
					} else {
						predictedToItem = BedrockItem.empty();
					}

					final PacketWrapper transactionPacket = PacketWrapper.create(ServerboundBedrockPackets.INVENTORY_TRANSACTION, wrapper.user());

					BedrockInventoryTransaction inventoryTransaction = new BedrockInventoryTransaction(
							0,
							null,
							List.of(
									new InventoryActionData(
											new InventorySource(InventorySourceType.WorldInteraction, ContainerID.CONTAINER_ID_NONE.getValue(), InventorySource_InventorySourceFlags.NoFlag),
											0,
											BedrockItem.empty(),
											predictedAmount
									),
									new InventoryActionData(
											new InventorySource(InventorySourceType.ContainerInventory, ContainerID.CONTAINER_ID_INVENTORY.getValue(), InventorySource_InventorySourceFlags.NoFlag),
											inventoryTracker.getInventoryContainer().getSelectedHotbarSlot(),
											currentItem,
											predictedToItem
									)
							),

							ComplexInventoryTransaction_Type.NormalTransaction,
							new InventoryTransactionData.NormalTransactionData()
					);

					transactionPacket.write(inventoryTransactionRewriter.getInventoryTransactionType(), inventoryTransaction);

					transactionPacket.sendToServer(BedrockProtocol.class);

					PacketFactory.sendJavaContainerSetContent(wrapper.user(), wrapper.user().get(InventoryTracker.class).getInventoryContainer());
				}
				case RELEASE_USE_ITEM -> {
					// TODO: Implement RELEASE_USE_ITEM (missing inventory)
					final InventoryContainer inventoryContainer = inventoryTracker.getInventoryContainer();

					wrapper.clearPacket();
					wrapper.setPacketType(ServerboundBedrockPackets.INVENTORY_TRANSACTION);

					BedrockInventoryTransaction inventoryTransaction = new BedrockInventoryTransaction(
							0, // legacy request id
							null,
							null,
							ComplexInventoryTransaction_Type.ItemReleaseTransaction,
							new InventoryTransactionData.ReleaseItemTransactionData(
									ItemReleaseInventoryTransaction_ActionType.Release,
									inventoryContainer.getSelectedHotbarSlot(),
									inventoryContainer.getSelectedHotbarItem(),
									wrapper.user().get(EntityTracker.class).getClientPlayer().position()
							)
					);
					wrapper.write(inventoryTransactionRewriter.getInventoryTransactionType(), inventoryTransaction);

					wrapper.sendToServer(BedrockProtocol.class);
					wrapper.cancel();

					PacketFactory.sendJavaContainerSetContent(wrapper.user(), wrapper.user().get(InventoryTracker.class).getInventoryContainer());
				}
				case SWAP_ITEM_WITH_OFFHAND, STAB -> {
				}
				default -> throw new IllegalStateException("Unhandled PlayerActionAction: " + action);
			}

			if (sequence > 0) {
				PacketFactory.sendJavaBlockChangedAck(wrapper.user(), sequence);
			}
		});
		protocol.registerServerbound(ServerboundPackets1_21_6.USE_ITEM, ServerboundBedrockPackets.INVENTORY_TRANSACTION, wrapper -> {
			final EntityTracker entityTracker = wrapper.user().get(EntityTracker.class);
			final InventoryContainer inventoryContainer = wrapper.user().get(InventoryTracker.class).getInventoryContainer();
			final InventoryTransactionRewriter inventoryTransactionRewriter = wrapper.user().get(InventoryTransactionRewriter.class);

			final int hand = wrapper.read(Types.VAR_INT); // hand
			wrapper.read(Types.VAR_INT); // sequence
			wrapper.read(Types.FLOAT); // yaw
			wrapper.read(Types.FLOAT); // pitch

			// Bedrock can't hold the majority of item in offhand and can't use any either.
			// TODO: We need to handle cases where the item changes, or it affect player movement (eg: eating/blocking/etc)
			if (hand != InteractionHand.MAIN_HAND.ordinal()) {
				wrapper.cancel();
				return;
			}

			BedrockInventoryTransaction inventoryTransaction = new BedrockInventoryTransaction(
					0, // legacy request id
					null,
					null,
					ComplexInventoryTransaction_Type.ItemUseTransaction,
					new InventoryTransactionData.UseItemTransactionData(
							ItemUseInventoryTransaction_ActionType.Use,
							ItemUseInventoryTransaction_TriggerType.Unknown,
							new BlockPosition(0, 0, 0), // block position
							255, // block face
							inventoryContainer.getSelectedHotbarSlot(),
							inventoryContainer.getSelectedHotbarItem(),
							entityTracker.getClientPlayer().position(),
							Position3f.ZERO, // click position
							0, // block runtime id
							ItemUseInventoryTransaction_PredictedResult.Failure
					)
			);
			wrapper.write(inventoryTransactionRewriter.getInventoryTransactionType(), inventoryTransaction);
		});
		protocol.registerServerbound(ServerboundPackets1_21_6.USE_ITEM_ON, null, wrapper -> {
			wrapper.cancel();

			final ClientPlayerEntity clientPlayer = wrapper.user().get(EntityTracker.class).getClientPlayer();
			final InventoryTracker inventoryTracker = wrapper.user().get(InventoryTracker.class);
			final ChunkTracker chunkTracker = wrapper.user().get(ChunkTracker.class);
			final InventoryTransactionRewriter inventoryTransactionRewriter = wrapper.user().get(InventoryTransactionRewriter.class);

			final InteractionHand hand = InteractionHand.values()[wrapper.read(Types.VAR_INT)]; // hand

			BlockPosition position = wrapper.read(Types.BLOCK_POSITION1_14); // block position
			int faceInt = wrapper.read(Types.UNSIGNED_BYTE); // face
			Direction direction = Direction.getFromVerticalId(faceInt);
			if (direction == null) {
				ViaBedrock.getPlatform().getLogger().log(Level.WARNING, "Unknown block face id: " + faceInt);
				return;
			}
			BlockFace face = direction.blockFace();
			Position3f clickPosition = new Position3f(
					wrapper.read(Types.FLOAT), // x
					wrapper.read(Types.FLOAT), // y
					wrapper.read(Types.FLOAT)  // z
			);
			boolean insideBlock = wrapper.read(Types.BOOLEAN); // inside block
			wrapper.read(Types.BOOLEAN); // world border, this doesn't exist on Bedrock.

			// Send back block changed ack with the sequence, this will help with ghost blocks.
			PacketFactory.sendJavaBlockChangedAck(wrapper.user(), wrapper.read(Types.VAR_INT));

			// The player can only interact using the main hand on Bedrock!
			if (hand != InteractionHand.MAIN_HAND) {
				return;
			}

			// The bedrock client will send a start item use on action to the server first.
			PacketFactory.sendBedrockPlayerAction(
					wrapper.user(),
					clientPlayer.runtimeId(),
					PlayerActionType.StartItemUseOn,
					position,
					insideBlock ? position : position.getRelative(face),
					faceInt
			);

			// This is the main packet that the bedrock client use to interact with block.The rest of the
			final PacketWrapper transactionPacket = PacketWrapper.create(ServerboundBedrockPackets.INVENTORY_TRANSACTION, wrapper.user());

			BedrockItem predictedToItem = inventoryTracker.getInventoryContainer().getSelectedHotbarItem().copy();
			// This is not entirely correct, but at least it's more accurate than not sending actions or sending the original item data.
			if (predictedToItem.blockRuntimeId() != 0 && clientPlayer.javaGameMode() != GameMode.CREATIVE) {
				predictedToItem.setAmount(predictedToItem.amount() - 1);
			}
			if (predictedToItem.amount() <= 0) {
				predictedToItem = BedrockItem.empty();
			}

			BedrockInventoryTransaction inventoryTransaction = new BedrockInventoryTransaction(
					0, // legacy request id
					null,
					List.of(
							new InventoryActionData(
									new InventorySource(InventorySourceType.ContainerInventory, ContainerID.CONTAINER_ID_INVENTORY.getValue(), InventorySource_InventorySourceFlags.NoFlag),
									inventoryTracker.getInventoryContainer().getSelectedHotbarSlot(),
									inventoryTracker.getInventoryContainer().getSelectedHotbarItem(),
									predictedToItem
							)
					),
					ComplexInventoryTransaction_Type.ItemUseTransaction,
					new InventoryTransactionData.UseItemTransactionData(
							ItemUseInventoryTransaction_ActionType.Place,
							ItemUseInventoryTransaction_TriggerType.PlayerInput,
							position,
							faceInt,
							inventoryTracker.getInventoryContainer().getSelectedHotbarSlot(),
							inventoryTracker.getInventoryContainer().getSelectedHotbarItem(),
							clientPlayer.position(),
							clickPosition,
							chunkTracker.getBlockState(position),
							ItemUseInventoryTransaction_PredictedResult.Success
					)
			);
			transactionPacket.write(inventoryTransactionRewriter.getInventoryTransactionType(), inventoryTransaction);

			transactionPacket.sendToServer(BedrockProtocol.class);

			// Bedrock sends a stop item use on after the transaction packet
			PacketFactory.sendBedrockPlayerAction(
					wrapper.user(),
					clientPlayer.runtimeId(),
					PlayerActionType.StopItemUseOn,
					position,
					new BlockPosition(0, 0, 0),
					0
			);
		});
		protocol.appendServerbound(ServerboundPackets1_21_6.INTERACT, wrapper -> {
			final InventoryContainer inventoryContainer = wrapper.user().get(InventoryTracker.class).getInventoryContainer();
			wrapper.set(BedrockTypes.VAR_INT, 1, (int) inventoryContainer.getSelectedHotbarSlot()); // hotbar slot
			wrapper.set(wrapper.user().get(ItemRewriter.class).itemType(), 0, inventoryContainer.getSelectedHotbarItem()); // held item
		});
		protocol.registerServerbound(ServerboundPackets1_21_6.SET_BEACON, null, wrapper -> {
			wrapper.cancel();
			if (!ViaBedrock.getConfig().shouldEnableExperimentalFeatures()) return;

			int primaryPower = -1;
			int secondaryPower = -1;

			final boolean hasPrimary = wrapper.read(Types.BOOLEAN);
			if (hasPrimary) {
				primaryPower = wrapper.read(Types.VAR_INT);
			}
			final boolean hasSecondary = wrapper.read(Types.BOOLEAN);
			if (hasSecondary) {
				secondaryPower = wrapper.read(Types.VAR_INT);
			}

			final InventoryTracker inventoryTracker = wrapper.user().get(InventoryTracker.class);
			if (inventoryTracker.isContainerOpen() && inventoryTracker.getCurrentContainer() instanceof BeaconContainer beaconContainer) {
				beaconContainer.updateEffects(primaryPower, secondaryPower);
			}
		});
		protocol.registerServerbound(ServerboundPackets1_21_6.RENAME_ITEM, null, wrapper -> {
			wrapper.cancel();
			InventoryTracker inventoryTracker = wrapper.user().get(InventoryTracker.class);
			final String newName = wrapper.read(Types.STRING);

			if (inventoryTracker.isContainerOpen() && inventoryTracker.getCurrentContainer() instanceof AnvilContainer anvilContainer) {
				anvilContainer.setRenameText(newName);
			}
		});
		protocol.registerClientbound(ClientboundBedrockPackets.ITEM_STACK_RESPONSE, null, wrapper -> {
			wrapper.cancel();
			InventoryTracker inventoryTracker = wrapper.user().get(InventoryTracker.class);
			InventoryRequestTracker inventoryRequestTracker = wrapper.user().get(InventoryRequestTracker.class);
			ItemStackResponseInfo[] infoList = wrapper.read(BedrockTypes.ITEM_STACK_RESPONSES);

			// Resync the inventory content based on the response
			for (ItemStackResponseInfo info : infoList) {

				InventoryRequestStorage requestInfo = inventoryRequestTracker.getRequest(info.requestId());
				if (requestInfo == null) {
					ViaBedrock.getPlatform().getLogger().warning("Received item stack response for unknown request ID: " + info.requestId());
					continue;
				}
				inventoryRequestTracker.removeRequest(info.requestId());

				if (info.result() != ItemStackNetResult.Success) {
					ViaBedrock.getPlatform().getLogger().warning("Received unsuccessful item stack response: " + info.result());
					inventoryTracker.getHudContainer().setItems(requestInfo.prevCursorContainer().getItems().clone());
					for (Container container : requestInfo.prevContainers()) {
						Container newContainer = inventoryTracker.getContainerServerbound(container.javaContainerId());
						if (newContainer == null) continue;
						newContainer.setItems(container.getItems().clone());
						PacketFactory.sendJavaContainerSetContent(wrapper.user(), newContainer);  // Resync the container content on Java side
					}
					continue;
				}

				//TODO: This is required for crafting so that the cursor item net id is updated properly
				//TODO: Check that the items match the request, if not resync the container (We probably should do this anyway to be safe)
				List<Container> mismatchedContainers = new ArrayList<>();
				for (ItemStackResponseContainerInfo containerInfo : info.containers()) {
					for (ItemStackResponseSlotInfo slotInfo : containerInfo.slots()) {
						Container container = inventoryTracker.getContainerFromName(containerInfo.containerName(), slotInfo.slot());
						if (container == null) {
							ViaBedrock.getPlatform().getLogger().warning("Received item stack response for unknown container: " + containerInfo.containerName());
							continue;
						}

						// Check if the item matches the expected item
						BedrockItem expectedItem = container.getItem(slotInfo.slot());
						if (expectedItem.isEmpty()) continue; //TODO
						if (expectedItem.netId() == null || expectedItem.netId() != slotInfo.itemNetId() || expectedItem.amount() != slotInfo.amount()) {
							BedrockItem newItem = expectedItem.copy();
							newItem.setNetId(slotInfo.itemNetId());
							newItem.setAmount(slotInfo.amount());
							container.setItem(slotInfo.slot(), newItem);
							if (container.getFullContainerName(slotInfo.slot()).name() != ContainerEnumName.CursorContainer) {
								mismatchedContainers.add(container);
							}
						}
						// TODO:  Handle custom name and durability
					}
				}

				for (Container container : mismatchedContainers) {
					PacketFactory.sendJavaContainerSetContent(wrapper.user(), container);  // Resync the container content on Java side
				}
				// Force resync cursor
				PacketFactory.sendJavaContainerSetContent(wrapper.user(), inventoryTracker.getInventoryContainer());
			}
		});
		protocol.registerClientbound(ClientboundBedrockPackets.CONTAINER_SET_DATA, ClientboundPackets1_21_11.CONTAINER_SET_DATA, wrapper -> {
			byte containerId = wrapper.read(Types.BYTE);
			int id = wrapper.read(BedrockTypes.VAR_INT);
			int value = wrapper.read(BedrockTypes.VAR_INT);

			Container container = wrapper.user().get(InventoryTracker.class).getContainerClientbound(containerId, null, null);
			if (container == null) {
				// TODO: This throws every time we open a container
				// Unknown container, ignore
				wrapper.cancel();
				ViaBedrock.getPlatform().getLogger().warning("Received ContainerSetData packet for unknown container: containerId=" + containerId + ", id=" + id + ", value=" + value);
				return;
			}
			int windowId = container.javaContainerId();
			if (windowId == -1) {
				// Unknown container, ignore
				wrapper.cancel();
				ViaBedrock.getPlatform().getLogger().warning("Received ContainerSetData packet for unknown container: containerId=" + containerId + ", id=" + id + ", value=" + value);
				return;
			}

			short javaId = container.translateContainerData(id);
			if (javaId == -1) {
				ViaBedrock.getPlatform().getLogger().warning("Received ContainerSetData packet with unknown id: containerId=" + containerId + ", id=" + id + ", value=" + value);
				wrapper.cancel();
				return;
			}

			wrapper.write(Types.VAR_INT, windowId);
			wrapper.write(Types.SHORT, javaId);
			wrapper.write(Types.SHORT, (short) value);
		});
		protocol.registerClientbound(ClientboundBedrockPackets.PLAYER_ENCHANT_OPTIONS, ClientboundPackets1_21_11.CONTAINER_SET_DATA, wrapper -> {
			wrapper.cancel();
			// TODO
		});
		ProtocolUtil.prependServerbound(protocol, ServerboundPackets1_21_6.PLAYER_ACTION, wrapper -> {
			final InventoryTransactionRewriter inventoryTransactionRewriter = wrapper.user().get(InventoryTransactionRewriter.class);
			final InventoryTracker inventoryTracker = wrapper.user().get(InventoryTracker.class);

			final PlayerActionAction action = PlayerActionAction.values()[wrapper.passthrough(Types.VAR_INT)]; // action
			wrapper.passthrough(Types.BLOCK_POSITION1_14); // block position
			wrapper.passthrough(Types.UNSIGNED_BYTE); // face
			wrapper.passthrough(Types.VAR_INT); // sequence number

			if (action == PlayerActionAction.RELEASE_USE_ITEM) {
				final InventoryContainer inventoryContainer = inventoryTracker.getInventoryContainer();

				wrapper.clearPacket();
				wrapper.setPacketType(ServerboundBedrockPackets.INVENTORY_TRANSACTION);

				BedrockInventoryTransaction inventoryTransaction = new BedrockInventoryTransaction(
						0, // legacy request id
						null,
						null,
						ComplexInventoryTransaction_Type.ItemReleaseTransaction,
						new InventoryTransactionData.ReleaseItemTransactionData(
								ItemReleaseInventoryTransaction_ActionType.Release,
								inventoryContainer.getSelectedHotbarSlot(),
								inventoryContainer.getSelectedHotbarItem(),
								wrapper.user().get(EntityTracker.class).getClientPlayer().position()
						)
				);
				wrapper.write(inventoryTransactionRewriter.getInventoryTransactionType(), inventoryTransaction);

				wrapper.sendToServer(BedrockProtocol.class);
				wrapper.cancel();
			} else if (action == PlayerActionAction.DROP_ITEM || action == PlayerActionAction.DROP_ALL_ITEMS) {
				final BedrockItem currentItem = inventoryTracker.getInventoryContainer().getSelectedHotbarItem();

				wrapper.cancel();
				if (currentItem.isEmpty()) {
					return;
				}

				BedrockItem predictedAmount = currentItem.copy();
				if (action == PlayerActionAction.DROP_ITEM) {
					predictedAmount.setAmount(1); // Drop a single item
				}

				BedrockItem predictedToItem = currentItem.copy();
				if (action == PlayerActionAction.DROP_ITEM) {
					if (predictedToItem.amount() > 1) {
						predictedToItem.setAmount(currentItem.amount() - 1);
					} else {
						predictedToItem = BedrockItem.empty();
					}
				} else {
					predictedToItem = BedrockItem.empty();
				}

				final PacketWrapper transactionPacket = PacketWrapper.create(ServerboundBedrockPackets.INVENTORY_TRANSACTION, wrapper.user());

				BedrockInventoryTransaction inventoryTransaction = new BedrockInventoryTransaction(
						0,
						null,
						List.of(
								new InventoryActionData(
										new InventorySource(InventorySourceType.WorldInteraction, ContainerID.CONTAINER_ID_NONE.getValue(), InventorySource_InventorySourceFlags.NoFlag),
										0,
										BedrockItem.empty(),
										predictedAmount
								),
								new InventoryActionData(
										new InventorySource(InventorySourceType.ContainerInventory, ContainerID.CONTAINER_ID_INVENTORY.getValue(), InventorySource_InventorySourceFlags.NoFlag),
										inventoryTracker.getInventoryContainer().getSelectedHotbarSlot(),
										currentItem,
										predictedToItem
								)
						),

						ComplexInventoryTransaction_Type.NormalTransaction,
						new InventoryTransactionData.NormalTransactionData()
				);

				transactionPacket.write(inventoryTransactionRewriter.getInventoryTransactionType(), inventoryTransaction);

				transactionPacket.sendToServer(BedrockProtocol.class);

				//TODO: I think vanilla client also sends these and im not sure what their purposes are but it works without them
                    /*final PacketWrapper interactPacket = PacketWrapper.create(ServerboundBedrockPackets.INTERACT, wrapper.user());

                    interactPacket.write(Types.BYTE, (byte) InteractPacket_Action.InteractUpdate.getValue());
                    interactPacket.write(BedrockTypes.UNSIGNED_VAR_LONG, clientPlayer.runtimeId());
                    interactPacket.write(BedrockTypes.POSITION_3F, new Position3f(0, 0, 0));

                    interactPacket.sendToServer(BedrockProtocol.class);

                    final PacketWrapper mobEquipPacket = PacketWrapper.create(ServerboundBedrockPackets.MOB_EQUIPMENT, wrapper.user());

                    mobEquipPacket.write(BedrockTypes.UNSIGNED_VAR_LONG, clientPlayer.runtimeId());
                    mobEquipPacket.write(itemRewriter.itemType(), predictedToItem);
                    mobEquipPacket.write(Types.BYTE, inventoryTracker.getInventoryContainer().getSelectedHotbarSlot());
                    mobEquipPacket.write(Types.BYTE, inventoryTracker.getInventoryContainer().getSelectedHotbarSlot());
                    mobEquipPacket.write(Types.BYTE, (byte) ContainerID.CONTAINER_ID_INVENTORY.getValue());

                    mobEquipPacket.sendToServer(BedrockProtocol.class);*/
			}
		});
		protocol.registerServerbound(ServerboundPackets1_21_6.INTERACT, ServerboundBedrockPackets.INVENTORY_TRANSACTION, wrapper -> {
			final EntityTracker entityTracker = wrapper.user().get(EntityTracker.class);
			final InventoryContainer inventoryContainer = wrapper.user().get(InventoryTracker.class).getInventoryContainer();
			final int entityId = wrapper.read(Types.VAR_INT); // entity id
			final InteractActionType action = InteractActionType.values()[wrapper.read(Types.VAR_INT)]; // action
			final Entity entity = entityTracker.getEntityByJid(entityId);
			if (entity == null) {
				wrapper.cancel();
				return;
			}

			wrapper.write(BedrockTypes.VAR_INT, 0); // legacy request id
			wrapper.write(BedrockTypes.UNSIGNED_VAR_INT, ComplexInventoryTransaction_Type.ItemUseOnEntityTransaction.getValue()); // transaction type
			wrapper.write(BedrockTypes.UNSIGNED_VAR_INT, 0); // actions count
			wrapper.write(BedrockTypes.UNSIGNED_VAR_LONG, entity.runtimeId()); // entity runtime id
			wrapper.write(BedrockTypes.UNSIGNED_VAR_INT, (switch (action) {
				case INTERACT, INTERACT_AT -> ItemUseOnActorInventoryTransaction_ActionType.Interact;
				case ATTACK -> ItemUseOnActorInventoryTransaction_ActionType.Attack;
				default -> throw new IllegalStateException("Unhandled InteractActionType: " + action);
			}).getValue()); // action type
			wrapper.write(BedrockTypes.VAR_INT, (int) inventoryContainer.getSelectedHotbarSlot()); // hotbar slot
			wrapper.write(wrapper.user().get(ItemRewriter.class).itemType(), inventoryContainer.getSelectedHotbarItem()); // held item
			wrapper.write(BedrockTypes.POSITION_3F, entityTracker.getClientPlayer().position()); // player position

			// TODO: Bedrock client sends INTERACT packet when hovered entity changes. Might be used by anticheats

			switch (action) {
				case INTERACT -> wrapper.cancel();
				case ATTACK -> {
					wrapper.read(Types.BOOLEAN); // secondary action
					wrapper.write(BedrockTypes.POSITION_3F, Position3f.ZERO); // click position

					entityTracker.getClientPlayer().sendSwingPacketToServer();
					entityTracker.getClientPlayer().cancelNextSwingPacket();
				}
				case INTERACT_AT -> {
					final float x = wrapper.read(Types.FLOAT); // x
					final float y = wrapper.read(Types.FLOAT); // y
					final float z = wrapper.read(Types.FLOAT); // z
					final InteractionHand hand = InteractionHand.values()[wrapper.read(Types.VAR_INT)]; // hand
					if (hand != InteractionHand.MAIN_HAND) {
						wrapper.cancel();
						return;
					}
					wrapper.read(Types.BOOLEAN); // secondary action
					wrapper.write(BedrockTypes.POSITION_3F, entity.position().add(x, y, z)); // click position
				}
				default -> throw new IllegalStateException("Unhandled InteractActionType: " + action);
			}
		});
		protocol.registerClientbound(ClientboundBedrockPackets.INVENTORY_TRANSACTION, null, wrapper -> {
			final InventoryTransactionRewriter inventoryTransactionRewriter = wrapper.user().get(InventoryTransactionRewriter.class);
			InventoryTracker inventoryTracker = wrapper.user().get(InventoryTracker.class);

			wrapper.cancel();
			BedrockInventoryTransaction inventoryTransaction = wrapper.read(inventoryTransactionRewriter.getInventoryTransactionType());

			if (inventoryTransaction.legacyRequestId() != 0) {
				// Ignore legacy inventory transactions for now
				return;
			}

			if (inventoryTransaction.actions() != null && !inventoryTransaction.actions().isEmpty()) {
				for (InventoryActionData action : inventoryTransaction.actions()) {
					if (action.source().type() == InventorySourceType.ContainerInventory) {
						Container container = inventoryTracker.getContainerClientbound((byte) action.source().containerId(), null, null);

						if (container != null) {
							container.setItem(action.slot(), action.toItem());
							PacketFactory.sendJavaContainerSetContent(wrapper.user(),  container);
						} else {
							ViaBedrock.getPlatform().getLogger().log(Level.WARNING, "Received inventory action for unknown container ID: " + action.source().containerId());
						}
					}
				}
			}

			switch (inventoryTransaction.transactionType()) {
				case NormalTransaction -> {
					break; // Nothing to do here for now
				}
				default -> {
					ViaBedrock.getPlatform().getLogger().log(Level.WARNING, "Received unsupported inventory transaction type: " + inventoryTransaction.transactionType());
				}
			}
		});
		protocol.registerClientbound(ClientboundBedrockPackets.MAP_ITEM_DATA, ClientboundPackets1_21_11.MAP_ITEM_DATA, wrapper -> {
			MapTracker mapTracker = wrapper.user().get(MapTracker.class);

			final long mapId = wrapper.read(BedrockTypes.VAR_LONG); // map id
			final int typeFlags = wrapper.read(BedrockTypes.UNSIGNED_VAR_INT); // type flags
			final byte dimension = wrapper.read(Types.BYTE); // dimension
			final boolean locked = wrapper.read(Types.BOOLEAN); // locked
			final BlockPosition origin = wrapper.read(BedrockTypes.BLOCK_POSITION); // origin

			final List<Long> trackedEntities = new ArrayList<>();
			if ((typeFlags & ClientboundMapItemDataPacket_Type.Creation.getValue()) != 0) {
				final int length = wrapper.read(BedrockTypes.UNSIGNED_VAR_INT); // length
				for (int i = 0; i < length; i++) {
					trackedEntities.add(wrapper.read(BedrockTypes.VAR_LONG));
				}
			}

			byte scale = 0;
			if ((typeFlags & MAP_FLAGS_ALL) != 0) {
				scale = wrapper.read(Types.BYTE); // scale
			}

			final List<MapDecoration> decorations = new ArrayList<>();
			final List<MapTrackedObject> trackedObjects = new ArrayList<>();
			if ((typeFlags & ClientboundMapItemDataPacket_Type.DecorationUpdate.getValue()) != 0) {
				final int length = wrapper.read(BedrockTypes.UNSIGNED_VAR_INT); // length
				for (int i = 0; i < length; i++) {
					MapTrackedObject.Type objectType = MapTrackedObject.Type.values()[wrapper.read(BedrockTypes.INT_LE)]; //TODO: Error logging
					switch (objectType) {
						case BLOCK:
							trackedObjects.add(new MapTrackedObject(wrapper.read(BedrockTypes.BLOCK_POSITION)));
							break;
						case ENTITY:
							trackedObjects.add(new MapTrackedObject(wrapper.read(BedrockTypes.VAR_LONG)));
							break;
					}
				}

				final int decorLength = wrapper.read(BedrockTypes.UNSIGNED_VAR_INT); // length
				for (int i = 0; i < decorLength; i++) {
					final byte iconType = wrapper.read(Types.BYTE);
					final byte rotation = wrapper.read(Types.BYTE);
					final byte x = wrapper.read(Types.BYTE);
					final byte y = wrapper.read(Types.BYTE);
					final String name = wrapper.read(BedrockTypes.STRING); // name
					final int color = wrapper.read(BedrockTypes.UNSIGNED_VAR_INT); // color

					decorations.add(new MapDecoration(iconType, rotation, x, y, name, color));
				}
			}

			int width = 0;
			int height = 0;
			int xOffset = 0;
			int yOffset = 0;
			int[] colors = new int[0];
			if ((typeFlags & ClientboundMapItemDataPacket_Type.TextureUpdate.getValue()) != 0) {
				width = wrapper.read(BedrockTypes.VAR_INT); // width
				height = wrapper.read(BedrockTypes.VAR_INT); // height
				xOffset = wrapper.read(BedrockTypes.VAR_INT); // x offset
				yOffset = wrapper.read(BedrockTypes.VAR_INT); // y offset

				final int colorsLength = wrapper.read(BedrockTypes.UNSIGNED_VAR_INT); // colors length
				colors = new int[colorsLength];
				for (int i = 0; i < colorsLength; i++) {
					colors[i] = wrapper.read(BedrockTypes.UNSIGNED_VAR_INT);
				}
			}

			//TODO: Clean this up
			int nextJavaId = mapTracker.getNextMapId();
			if ((typeFlags & ClientboundMapItemDataPacket_Type.Creation.getValue()) != 0) {
				MapObject existingMap = mapTracker.getMapObjects().get(mapId);
				if (existingMap != null) {
					existingMap.getTrackedEntities().clear();
					existingMap.getTrackedEntities().addAll(trackedEntities);
				} else {
					MapObject mapObject = new MapObject(
							mapId,
							dimension,
							locked,
							origin,
							trackedEntities,
							scale,
							trackedObjects,
							decorations,
							width,
							height,
							xOffset,
							yOffset,
							colors,
							nextJavaId
					);
					mapTracker.getMapObjects().put(mapId, mapObject);
				}
			}
			if ((typeFlags & ClientboundMapItemDataPacket_Type.DecorationUpdate.getValue()) != 0) {
				MapObject existingMap = mapTracker.getMapObjects().get(mapId);
				if (existingMap != null) {
					existingMap.getTrackedObjects().clear();
					existingMap.getTrackedObjects().addAll(trackedObjects);
					existingMap.getDecorations().clear();
					existingMap.getDecorations().addAll(decorations);
				} else {
					ViaBedrock.getPlatform().getLogger().log(Level.WARNING, "Received map decoration update for unknown map id: " + mapId);
					MapObject mapObject = new MapObject(
							mapId,
							dimension,
							locked,
							origin,
							trackedEntities,
							scale,
							trackedObjects,
							decorations,
							0,
							0,
							0,
							0,
							new int[0],
							nextJavaId
					);
					mapTracker.getMapObjects().put(mapId, mapObject);
				}
			}
			if ((typeFlags & ClientboundMapItemDataPacket_Type.TextureUpdate.getValue()) != 0) {
				MapObject existingMap = mapTracker.getMapObjects().get(mapId);
				if (existingMap != null) {
					existingMap.setWidth(width);
					existingMap.setHeight(height);
					existingMap.setXOffset(xOffset);
					existingMap.setYOffset(yOffset);
					existingMap.setColors(colors);
				} else {
					ViaBedrock.getPlatform().getLogger().log(Level.WARNING, "Received map texture update for unknown map id: " + mapId);
					MapObject mapObject = new MapObject(
							mapId,
							dimension,
							locked,
							origin,
							trackedEntities,
							scale,
							new ArrayList<>(),
							new ArrayList<>(),
							width,
							height,
							xOffset,
							yOffset,
							colors,
							nextJavaId
					);
					mapTracker.getMapObjects().put(mapId, mapObject);
				}
			}

			MapObject mapObject = mapTracker.getMapObjects().get(mapId);
			if (mapObject == null) {
				ViaBedrock.getPlatform().getLogger().log(Level.WARNING, "Received map item data for unknown map id: " + mapId);
				wrapper.cancel();
				return;
			}

			wrapper.write(Types.VAR_INT, mapObject.getJavaId()); // map id
			wrapper.write(Types.BYTE, mapObject.getScale()); // scale
			wrapper.write(Types.BOOLEAN, mapObject.isLocked()); // locked

			wrapper.write(Types.BOOLEAN, false); // Icons (Prefixed Optional, TODO: Implement)
			wrapper.write(Types.UNSIGNED_BYTE, (short) mapObject.getWidth()); // width
			if (mapObject.getWidth() > 0) {
				wrapper.write(Types.UNSIGNED_BYTE, (short) mapObject.getHeight()); // height
				wrapper.write(Types.BYTE, (byte) mapObject.getXOffset()); // xOffset
				wrapper.write(Types.BYTE, (byte) mapObject.getYOffset()); // yOffset

				wrapper.write(Types.VAR_INT, mapObject.getColors().length);
				for (short color : JavaMapPaletteUtil.convertToJavaPalette(mapObject.getColors())) {
					wrapper.write(Types.UNSIGNED_BYTE, color);
				}

			} else {
				//ViaBedrock.getPlatform().getLogger().warning("Sent empty map data for map id: " + mapId);
				//TODO: Bedrock requests map data if it doesnt have it, so we need to send something
			}
		});
		protocol.registerServerbound(ServerboundPackets1_21_6.MOVE_PLAYER_STATUS_ONLY, null, wrapper -> {
			wrapper.cancel();
			final ClientPlayerEntity clientPlayer = wrapper.user().get(EntityTracker.class).getClientPlayer();
			clientPlayer.updatePlayerPosition(wrapper.read(Types.UNSIGNED_BYTE));
		});
		protocol.registerServerbound(ServerboundPackets1_21_6.MOVE_PLAYER_POS, null, wrapper -> {
			wrapper.cancel();
			final ClientPlayerEntity clientPlayer = wrapper.user().get(EntityTracker.class).getClientPlayer();
			clientPlayer.updatePlayerPosition(wrapper.read(Types.DOUBLE), wrapper.read(Types.DOUBLE), wrapper.read(Types.DOUBLE), wrapper.read(Types.UNSIGNED_BYTE));
		});
		protocol.registerServerbound(ServerboundPackets1_21_6.MOVE_PLAYER_POS_ROT, null, wrapper -> {
			wrapper.cancel();
			final ClientPlayerEntity clientPlayer = wrapper.user().get(EntityTracker.class).getClientPlayer();
			clientPlayer.updatePlayerPosition(wrapper.read(Types.DOUBLE), wrapper.read(Types.DOUBLE), wrapper.read(Types.DOUBLE), MathUtil.wrapDegrees(wrapper.read(Types.FLOAT)), wrapper.read(Types.FLOAT), wrapper.read(Types.UNSIGNED_BYTE));
		});
		protocol.registerServerbound(ServerboundPackets1_21_6.MOVE_PLAYER_ROT, null, wrapper -> {
			wrapper.cancel();
			final ClientPlayerEntity clientPlayer = wrapper.user().get(EntityTracker.class).getClientPlayer();
			clientPlayer.updatePlayerPosition(MathUtil.wrapDegrees(wrapper.read(Types.FLOAT)), wrapper.read(Types.FLOAT), wrapper.read(Types.UNSIGNED_BYTE));
		});
		protocol.registerServerbound(ServerboundPackets1_21_6.ACCEPT_TELEPORTATION, null, wrapper -> {
			wrapper.cancel();
			final ClientPlayerEntity clientPlayer = wrapper.user().get(EntityTracker.class).getClientPlayer();
			clientPlayer.confirmTeleport(wrapper.read(Types.VAR_INT)); // teleport id
		});
		protocol.registerServerbound(ServerboundPackets1_21_6.PLAYER_INPUT, null, wrapper -> {
			wrapper.cancel();
			final ClientPlayerEntity clientPlayer = wrapper.user().get(EntityTracker.class).getClientPlayer();
			final Set<InputFlag> inputFlags = EnumUtil.getEnumSetFromBitmask(InputFlag.class, wrapper.read(Types.BYTE), InputFlag::ordinal); // input flags
			clientPlayer.setInputFlags(inputFlags);
		});
		protocol.registerServerbound(ServerboundPackets1_21_6.CLIENT_TICK_END, ServerboundBedrockPackets.PLAYER_AUTH_INPUT, wrapper -> {
			final ClientPlayerEntity clientPlayer = wrapper.user().get(EntityTracker.class).getClientPlayer();
			final Position3f prevPosition = clientPlayer.prevPosition();
			final boolean prevOnGround = clientPlayer.prevOnGround();
			final Set<InputFlag> prevInputFlags = clientPlayer.prevInputFlags();
			clientPlayer.tick();

			if (prevOnGround && clientPlayer.inputFlags().contains(InputFlag.JUMP)) {
				clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.StartJumping);
			}

			if (!clientPlayer.isInitiallySpawned() || clientPlayer.isDead()) {
				wrapper.cancel();
				return;
			}

			clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.BlockBreakingDelayEnabled);
			if (clientPlayer.isOnGround()) {
				clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.VerticalCollision);
			}
			if (clientPlayer.horizontalCollision()) {
				clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.HorizontalCollision);
			}
			if (clientPlayer.inputFlags().contains(InputFlag.FORWARD)) {
				clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.Up);
			}
			if (clientPlayer.inputFlags().contains(InputFlag.BACKWARD)) {
				clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.Down);
			}
			if (clientPlayer.inputFlags().contains(InputFlag.LEFT)) {
				clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.Left);
			}
			if (clientPlayer.inputFlags().contains(InputFlag.RIGHT)) {
				clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.Right);
			}
			if (clientPlayer.inputFlags().contains(InputFlag.JUMP)) {
				clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.JumpDown, PlayerAuthInputPacket_InputData.Jumping, PlayerAuthInputPacket_InputData.WantUp, PlayerAuthInputPacket_InputData.JumpCurrentRaw);
			}
			if (clientPlayer.inputFlags().contains(InputFlag.SHIFT)) {
				clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.SneakDown, PlayerAuthInputPacket_InputData.Sneaking, PlayerAuthInputPacket_InputData.WantDown, PlayerAuthInputPacket_InputData.SneakCurrentRaw);
			}
			if (clientPlayer.inputFlags().contains(InputFlag.SPRINT)) {
				clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.SprintDown, PlayerAuthInputPacket_InputData.Sprinting);
			}
			if (clientPlayer.inputFlags().contains(InputFlag.JUMP) && !prevInputFlags.contains(InputFlag.JUMP)) {
				clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.JumpPressedRaw);
			}
			if (prevInputFlags.contains(InputFlag.JUMP) && !clientPlayer.inputFlags().contains(InputFlag.JUMP)) {
				clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.JumpReleasedRaw);
			}
			if (clientPlayer.inputFlags().contains(InputFlag.SHIFT) && !prevInputFlags.contains(InputFlag.SHIFT)) {
				clientPlayer.setSneaking(true);
				clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.SneakPressedRaw, PlayerAuthInputPacket_InputData.StartSneaking);
			}
			if (prevInputFlags.contains(InputFlag.SHIFT) && !clientPlayer.inputFlags().contains(InputFlag.SHIFT)) {
				clientPlayer.setSneaking(false);
				clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.SneakReleasedRaw, PlayerAuthInputPacket_InputData.StopSneaking);
			}

			final Position3f positionDelta = clientPlayer.position().subtract(prevPosition);
			final Position3f velocity;
			if (!clientPlayer.isInitiallySpawned() || clientPlayer.dimensionChangeInfo() != null || clientPlayer.abilities().getBooleanValue(AbilitiesIndex.Flying)) {
				velocity = positionDelta;
			} else {
				float dx = positionDelta.x() * 0.98F;
				float dy = positionDelta.y();
				float dz = positionDelta.z() * 0.98F;
				final float friction = clientPlayer.isOnGround() ? ProtocolConstants.BLOCK_FRICTION : 1F;
				dx *= friction;
				dz *= friction;

				if (clientPlayer.effects().containsKey("minecraft:levitation")) {
					dy += (0.05F * (clientPlayer.effects().get("minecraft:levitation").amplifier() + 1)) * 0.2F;
				} else {
					dy -= ProtocolConstants.PLAYER_GRAVITY;
				}
				// Slow falling does not change the velocity when standing still

				velocity = new Position3f(dx * 0.91F, dy * 0.98F, dz * 0.91F);
			}

			wrapper.write(BedrockTypes.FLOAT_LE, clientPlayer.rotation().x()); // pitch
			wrapper.write(BedrockTypes.FLOAT_LE, clientPlayer.rotation().y()); // yaw
			wrapper.write(BedrockTypes.POSITION_3F, clientPlayer.position()); // position
			wrapper.write(BedrockTypes.POSITION_2F, MathUtil.calculateMovementDirections(clientPlayer.authInputData(), clientPlayer.isSneaking())); // move vector
			wrapper.write(BedrockTypes.FLOAT_LE, clientPlayer.rotation().z()); // head yaw
			wrapper.write(BedrockTypes.UNSIGNED_VAR_BIG_INTEGER, EnumUtil.getBigBitmaskFromEnumSet(clientPlayer.authInputData(), PlayerAuthInputPacket_InputData::getValue)); // input flags
			wrapper.write(BedrockTypes.UNSIGNED_VAR_INT, InputMode.Mouse.getValue()); // input mode
			wrapper.write(BedrockTypes.UNSIGNED_VAR_INT, ClientPlayMode.Screen.getValue()); // play mode
			wrapper.write(BedrockTypes.UNSIGNED_VAR_INT, NewInteractionModel.Touch.getValue()); // interaction mode
			wrapper.write(BedrockTypes.FLOAT_LE, clientPlayer.rotation().x()); // interact pitch
			wrapper.write(BedrockTypes.FLOAT_LE, clientPlayer.rotation().y()); // interact yaw
			wrapper.write(BedrockTypes.UNSIGNED_VAR_LONG, (long) clientPlayer.age()); // tick
			wrapper.write(BedrockTypes.POSITION_3F, velocity); // delta
			if (clientPlayer.authInputData().contains(PlayerAuthInputPacket_InputData.PerformBlockActions)) {
				wrapper.write(BedrockTypes.VAR_INT, clientPlayer.authInputBlockActions().size()); // player block actions count
				for (ClientPlayerEntity.AuthInputBlockAction blockAction : clientPlayer.authInputBlockActions()) {
					wrapper.write(BedrockTypes.VAR_INT, blockAction.action().getValue()); // action
					switch (blockAction.action()) {
						// StopDestroyBlock does not have additional data even tho bedrock protocol docs claim it does
						case StartDestroyBlock, AbortDestroyBlock, CrackBlock, PredictDestroyBlock,
							 ContinueDestroyBlock -> {
							wrapper.write(BedrockTypes.POSITION_3I, blockAction.position()); // position
							wrapper.write(BedrockTypes.VAR_INT, blockAction.direction()); // facing
						}
					}
				}
			}
			wrapper.write(BedrockTypes.POSITION_2F, new Position2f(0F, 0F)); // analog move vector
			wrapper.write(BedrockTypes.POSITION_3F, MathUtil.calculateCameraOrientation(clientPlayer.rotation().y(), clientPlayer.rotation().x())); // camera orientation
			wrapper.write(BedrockTypes.POSITION_2F, MathUtil.calculateMovementDirections(clientPlayer.authInputData(), false)); // raw move vector

			clientPlayer.authInputData().clear();
			clientPlayer.authInputBlockActions().clear();
		});
		protocol.registerServerbound(ServerboundPackets1_21_6.PLAYER_ABILITIES, null, wrapper -> {
			wrapper.cancel();
			final ClientPlayerEntity clientPlayer = wrapper.user().get(EntityTracker.class).getClientPlayer();
			final byte flags = wrapper.read(Types.BYTE); // flags
			final boolean flying = (flags & AbilitiesFlag.FLYING.getBit()) != 0;
			if (flying != clientPlayer.abilities().getBooleanValue(AbilitiesIndex.Flying)) {
				clientPlayer.abilities().getOrCreateCacheLayer().setAbility(AbilitiesIndex.Flying, flying);
				clientPlayer.addAuthInputData(flying ? PlayerAuthInputPacket_InputData.StartFlying : PlayerAuthInputPacket_InputData.StopFlying);
			}
		});
		protocol.registerServerbound(ServerboundPackets1_21_6.CHANGE_GAME_MODE, ServerboundBedrockPackets.SET_PLAYER_GAME_TYPE, new PacketHandlers() {
			@Override
			protected void register() {
				handler(wrapper -> {
					final GameMode gameMode = GameMode.values()[wrapper.read(Types.VAR_INT)]; // game mode
					final GameType gameType = switch (gameMode) {
						case SURVIVAL -> GameType.Survival;
						case CREATIVE -> GameType.Creative;
						case ADVENTURE -> GameType.Adventure;
						case SPECTATOR -> GameType.Spectator;
						default -> throw new IllegalStateException("Unhandled GameMode: " + gameMode);
					};
					wrapper.write(BedrockTypes.VAR_INT, gameType.getValue()); // game type
					wrapper.user().get(EntityTracker.class).getClientPlayer().setGameType(gameType);
				});
				handler(CLIENT_PLAYER_GAME_MODE_INFO_UPDATE);
				handler(CLIENT_PLAYER_GAME_MODE_UPDATE);
			}
		});
		protocol.registerServerbound(ServerboundPackets1_21_6.SWING, ServerboundBedrockPackets.ANIMATE, wrapper -> {
			final GameSessionStorage gameSession = wrapper.user().get(GameSessionStorage.class);
			final ClientPlayerEntity clientPlayer = wrapper.user().get(EntityTracker.class).getClientPlayer();
			final InteractionHand hand = InteractionHand.values()[wrapper.read(Types.VAR_INT)]; // hand
			if (hand != InteractionHand.MAIN_HAND || clientPlayer.checkCancelSwingPacket()) {
				wrapper.cancel();
				return;
			}

			wrapper.write(Types.UNSIGNED_BYTE, (short) AnimatePacketPayload_Action.Swing.getValue()); // action
			wrapper.write(BedrockTypes.UNSIGNED_VAR_LONG, clientPlayer.runtimeId()); // entity runtime id
			wrapper.write(BedrockTypes.FLOAT_LE, 0F); // data
			wrapper.write(BedrockTypes.OPTIONAL_STRING, ActorSwingSource.Attack.name().toLowerCase(Locale.ROOT)); // swing source // TODO: 1.21.130

			if (clientPlayer.blockBreakingInfo() != null) {
				if (!gameSession.isBlockBreakingServerAuthoritative()) {
					final ClientPlayerEntity.BlockBreakingInfo blockBreakingInfo = clientPlayer.blockBreakingInfo();
					clientPlayer.addAuthInputBlockAction(new ClientPlayerEntity.AuthInputBlockAction(PlayerActionType.CrackBlock, blockBreakingInfo.position(), blockBreakingInfo.direction().ordinal()));
				}
			} else {
				clientPlayer.addAuthInputData(PlayerAuthInputPacket_InputData.MissedSwing);
			}
		});
	}

}
