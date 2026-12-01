package net.bullettrain.xenopixelsmod.block.custom;

import com.mojang.serialization.MapCodec;
import net.bullettrain.xenopixelsmod.aero.seat.XenoPilotSeatEntity;
import net.bullettrain.xenopixelsmod.missile.ModEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.bullettrain.xenopixelsmod.block.entity.ModBlockEntities;
import net.bullettrain.xenopixelsmod.block.entity.PilotSeatBlockEntity;
import dev.ryanhcode.sable.mixinterface.entity.entities_stick_sublevels.EntityStickExtension;
import dev.ryanhcode.sable.mixinterface.entity.entity_sublevel_collision.EntityMovementExtension;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.util.List;

/**
 * Pilot seat. Right-click to sit; sitting is what makes you the pilot of the nearest flight
 * controller, so this block is the entry point to the whole seated-flight control path.
 *
 * <p>The block itself holds no flight state. It spawns (or re-uses) a
 * {@link XenoPilotSeatEntity}, which is what the player actually rides and which forwards
 * validated control frames to the controller. Keeping authority in the controller means a seat
 * cannot do anything the flight GUI would have refused.
 */
public class PilotSeatBlock extends BaseEntityBlock {

    public static final MapCodec<PilotSeatBlock> CODEC = simpleCodec(PilotSeatBlock::new);
    public static final DirectionProperty FACING = BlockStateProperties.HORIZONTAL_FACING;

    private static final VoxelShape SHAPE = Block.box(2, 0, 2, 14, 9, 14);

    public PilotSeatBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(FACING, net.minecraft.core.Direction.NORTH));
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() {
        return CODEC;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Override
    public @Nullable BlockState getStateForPlacement(BlockPlaceContext context) {
        return defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite());
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Override
    public @Nullable BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new PilotSeatBlockEntity(pos, state);
    }

    @Override
    public <T extends BlockEntity> @Nullable BlockEntityTicker<T> getTicker(Level level, BlockState state,
                                                                            BlockEntityType<T> type) {
        if (level.isClientSide) return null;
        return createTickerHelper(type, ModBlockEntities.PILOT_SEAT.get(), PilotSeatBlockEntity::serverTick);
    }

    @Override
    protected VoxelShape getShape(BlockState state, net.minecraft.world.level.BlockGetter level,
                                  BlockPos pos, CollisionContext context) {
        return SHAPE;
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player,
                                               BlockHitResult hit) {
        if (level.isClientSide) return InteractionResult.SUCCESS;
        return mountPlayerAt(level, pos, state, player)
                ? InteractionResult.CONSUME
                : player.isPassenger() ? InteractionResult.CONSUME : InteractionResult.FAIL;
    }

    /** Uses the same server-side mount path for scripted craft launches as for a right-click. */
    public boolean mountPlayerAt(Level level, BlockPos pos, BlockState state, Player player) {
        return mountPlayerAt(level, pos, state, player, null);
    }

    /** Launch path passes the retained body explicitly; ordinary clicks resolve it from the seat block position. */
    public boolean mountPlayerAt(Level level, BlockPos pos, BlockState state, Player player,
                                 @Nullable ServerSubLevel explicitBody) {
        if (level == null || level.isClientSide || pos == null || state == null || player == null
                || player.level() != level || player.isPassenger()) {
            net.bullettrain.xenopixelsmod.XenoPixelsMod.LOGGER.warn(
                    "Pilot-seat mount precondition failed: levelNull={}, clientSide={}, pos={}, stateNull={}, playerNull={}, sameLevel={}, alreadyPassenger={}, playerPos={}",
                    level == null, level != null && level.isClientSide, pos, state == null, player == null,
                    player != null && player.level() == level, player != null && player.isPassenger(),
                    player == null ? null : player.position());
            return false;
        }

        ServerSubLevel trackedBody = explicitBody != null ? explicitBody
                : net.bullettrain.xenopixelsmod.vs.VsShipHelper.getLoadedShipAtFast(
                        level instanceof net.minecraft.server.level.ServerLevel server ? server : null, pos);
        if (trackedBody != null && (trackedBody.isRemoved() || trackedBody.getLevel() != level)) return false;
        BlockPos localSeatBlock = null;
        Vec3 seatPlotPosition = null;
        Vec3 seatWorldPosition = new Vec3(pos.getX() + 0.5, pos.getY() + 0.35, pos.getZ() + 0.5);
        if (trackedBody != null) {
            if (trackedBody.getLevel() != level) return false;
            BlockPos storageCenter = trackedBody.getPlot().getCenterBlock();
            localSeatBlock = pos.subtract(storageCenter);
            BlockState embeddedState = trackedBody.getPlot().getEmbeddedLevelAccessor().getBlockState(localSeatBlock);
            if (!embeddedState.is(state.getBlock())) {
                net.bullettrain.xenopixelsmod.XenoPixelsMod.LOGGER.warn(
                        "Pilot-seat mount rejected: tracked Sable body has no matching seat block; storageBlock={}, localBlock={}, embeddedState={}",
                        pos, localSeatBlock, embeddedState);
                return false;
            }
            // Pose3d's rotationPoint is the plot's stored center in parent-level block
            // coordinates. Feed the stored block coordinate through the pose; a plot-relative
            // coordinate loses that pivot offset and places the retained seat far from the hull.
            seatPlotPosition = new Vec3(pos.getX() + 0.5, pos.getY() + 0.35, pos.getZ() + 0.5);
            Vector3d world = trackedBody.logicalPose().transformPosition(
                    new Vector3d(seatPlotPosition.x, seatPlotPosition.y, seatPlotPosition.z), new Vector3d());
            seatWorldPosition = new Vec3(world.x, world.y, world.z);
            net.bullettrain.xenopixelsmod.XenoPixelsMod.LOGGER.info(
                    "P15 seat frame before spawn: storageBlock={}, embeddedBlock={}, storageCenter={}, plotSeat={}, pose={}, transformedWorld={}, riderWorld={}",
                    pos, localSeatBlock, storageCenter, seatPlotPosition, trackedBody.logicalPose(),
                    seatWorldPosition, player.position());
        }

        XenoPilotSeatEntity seat = seatAt(level, pos, seatWorldPosition);
        boolean created = false;
        if (seat == null) {
            seat = seatType().create(level);
            if (seat == null) {
                net.bullettrain.xenopixelsmod.XenoPixelsMod.LOGGER.warn(
                        "Pilot-seat mount failed: registered seat entity could not be created at {}", pos);
                return false;
            }
            seat.setPos(seatWorldPosition.x, seatWorldPosition.y, seatWorldPosition.z);
            seat.setYRot(state.getValue(FACING).toYRot());
            seat.bind(pos, localSeatBlock, XenoPilotSeatEntity.findController(level, pos));
            if (trackedBody != null) {
                ((EntityMovementExtension) seat).sable$setTrackingSubLevel(trackedBody);
                ((EntityStickExtension) seat).sable$setPlotPosition(seatPlotPosition);
                seat.setPos(seatWorldPosition.x, seatWorldPosition.y, seatWorldPosition.z);
            }
            net.bullettrain.xenopixelsmod.XenoPixelsMod.LOGGER.info(
                    "P15 seat frame after Sable bind: seatPos={}, riderPos={}, seatPlot={}, trackedSameBody={}",
                    seat.position(), player.position(), seatPlotPosition,
                    trackedBody == null || ((EntityMovementExtension) seat).sable$getTrackingSubLevel() == trackedBody);
            if (!level.addFreshEntity(seat)) {
                net.bullettrain.xenopixelsmod.XenoPixelsMod.LOGGER.warn(
                        "Pilot-seat mount failed: Level.addFreshEntity rejected seat at block={}, playerPos={}, playerLevelMatches={}",
                        pos, player.position(), player.level() == level);
                return false;
            }
            created = true;
        } else if (!seat.getPassengers().isEmpty()) {
            net.bullettrain.xenopixelsmod.XenoPixelsMod.LOGGER.warn(
                    "Pilot-seat mount rejected occupied seat at {}: passengerCount={}, player={}",
                    pos, seat.getPassengers().size(), player.getScoreboardName());
            player.displayClientMessage(Component.literal("§7That seat is taken"), true);
            return false;
        } else {
            // Re-resolve on every fresh mount: the controller may have been added, moved or broken.
            seat.bind(pos, localSeatBlock, XenoPilotSeatEntity.findController(level, pos));
        }

        // The body-frame match above is the authority for this Sable mount. Vanilla's generic
        // ride predicate does not understand a player and retained seat explicitly attached to
        // the same sub-level, so only that validated case uses the forced mount path.
        if (player.startRiding(seat, trackedBody != null)) return true;
        net.bullettrain.xenopixelsmod.XenoPixelsMod.LOGGER.warn(
                "Pilot-seat mount failed: startRiding returned false; block={}, seatAlive={}, seatRemoved={}, seatPos={}, playerPos={}, sameLevel={}, alreadyPassenger={}, vehicle={}, playerRemoved={}, playerAlive={}, created={}",
                pos, seat.isAlive(), seat.isRemoved(), seat.position(), player.position(), player.level() == level,
                player.isPassenger(), player.getVehicle(), player.isRemoved(), player.isAlive(), created);
        if (created) seat.discard();
        return false;
    }

    protected EntityType<XenoPilotSeatEntity> seatType() {
        return ModEntities.PILOT_SEAT.get();
    }

    /** The seat entity already serving this block, if one is still alive. */
    private static @Nullable XenoPilotSeatEntity seatAt(Level level, BlockPos storagePos, Vec3 worldPos) {
        AABB search = new AABB(worldPos.x - 0.35, worldPos.y - 0.35, worldPos.z - 0.35,
                worldPos.x + 0.35, worldPos.y + 0.35, worldPos.z + 0.35);
        List<XenoPilotSeatEntity> found = level.getEntitiesOfClass(XenoPilotSeatEntity.class, search,
                seat -> seat.belongsToSeatBlock(storagePos));
        return found.isEmpty() ? null : found.get(0);
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean moved) {
        if (!state.is(newState.getBlock()) && !level.isClientSide) {
            Vec3 blockCenter = Vec3.atBottomCenterOf(pos).add(0, 0.35, 0);
            XenoPilotSeatEntity seat = seatAt(level, pos, blockCenter);
            if (seat != null) {
                seat.ejectPassengers();
                seat.discard();
            }
        }
        super.onRemove(state, level, pos, newState, moved);
    }
}
