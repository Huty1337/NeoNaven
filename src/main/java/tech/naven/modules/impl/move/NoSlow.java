package tech.naven.modules.impl.move;

import tech.naven.Naven;
import tech.naven.events.api.EventTarget;
import tech.naven.events.api.types.EventType;
import tech.naven.events.impl.EventPacket;
import tech.naven.events.impl.EventRespawn;
import tech.naven.events.impl.EventRunTicks;
import tech.naven.events.impl.EventSlowdown;
import tech.naven.modules.Category;
import tech.naven.modules.Module;
import tech.naven.modules.ModuleInfo;
import tech.naven.utils.NetworkUtils;
import tech.naven.values.ValueBuilder;
import tech.naven.values.impl.BooleanValue;

import java.lang.reflect.Field;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.game.*;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.HitResult;

@ModuleInfo(
        name = "NoSlow",
        description = "NoSlowDown",
        category = Category.MOVEMENT
)
public class NoSlow extends Module {

   public static final int HOLD_LIMIT_BASE = 32;
   public static final int HOLD_LIMIT_RANGED = 35;

   private final BooleanValue bowNoSlow = ValueBuilder.create(this, "Bow NoSlow")
           .setDefaultBooleanValue(true)
           .build()
           .getBooleanValue();
   private final BooleanValue waterCheck = ValueBuilder.create(this, "Water Check")
           .setDefaultBooleanValue(true)
           .build()
           .getBooleanValue();

   private final BooleanValue handSwap = ValueBuilder.create(this, "Hand Swap")
           .setDefaultBooleanValue(false)
           .build()
           .getBooleanValue();

   private static final Field sprintTriggerTimeField = resolveSprintTriggerTime();

   private final Queue<Packet<?>> buffered = new ConcurrentLinkedQueue<>();
   private boolean holding;
   private boolean buffering;
   private boolean swapPending;
   private boolean flushPending;
   private int holdCounter;
   private ItemUseAnimation activeAction = ItemUseAnimation.NONE;

   private static Field resolveSprintTriggerTime() {
      for (String candidate : new String[]{"sprintTriggerTime", "f_108583_"}) {
         try {
            Field field = net.minecraft.client.player.LocalPlayer.class.getDeclaredField(candidate);
            field.setAccessible(true);
            return field;
         } catch (Throwable ignored) {
         }
      }
      for (Field field : net.minecraft.client.player.LocalPlayer.class.getDeclaredFields()) {
         if (field.getType() != int.class) continue;
         if (field.getName().contains("sprint") || field.getName().startsWith("f_1085")) {
            try {
               field.setAccessible(true);
               return field;
            } catch (Throwable ignored) {
            }
         }
      }
      return null;
   }

   private void reset() {
      this.buffered.clear();
      this.holding = false;
      this.buffering = false;
      this.swapPending = false;
      this.flushPending = false;
      this.holdCounter = 0;
      this.activeAction = ItemUseAnimation.NONE;
   }

   private boolean isStew(ItemStack stack) {
      return stack.is(Items.MUSHROOM_STEW) || stack.is(Items.RABBIT_STEW)
              || stack.is(Items.BEETROOT_SOUP) || stack.is(Items.SUSPICIOUS_STEW);
   }

   public static boolean isDesyncing() {
      try {
         Module module = Naven.getInstance().getModuleManager().getModule(NoSlow.class);
         return module instanceof NoSlow noSlow && noSlow.buffering;
      } catch (Throwable ignored) {
         return false;
      }
   }

   private int limitTicks() {
      if (this.activeAction == ItemUseAnimation.BOW
              || this.activeAction == ItemUseAnimation.CROSSBOW
              || this.activeAction == ItemUseAnimation.SPEAR) {
         return HOLD_LIMIT_RANGED;
      }
      return HOLD_LIMIT_BASE;
   }

   private boolean shouldApplyNoSlow(ItemUseAnimation action) {
      if (action == ItemUseAnimation.EAT || action == ItemUseAnimation.DRINK || action == ItemUseAnimation.SPEAR) {
         return true;
      }
      if (action == ItemUseAnimation.BOW || action == ItemUseAnimation.CROSSBOW) {
         return this.bowNoSlow.getCurrentValue();
      }
      return false;
   }

   private void flushNow() {
      this.buffering = false;
      this.holding = false;
      this.holdCounter = 0;
      this.activeAction = ItemUseAnimation.NONE;
      ClientPacketListener listener = mc.getConnection();
      while (!this.buffered.isEmpty()) {
         Packet<?> packet = this.buffered.poll();
         if (packet == null) continue;
         try {
            replay(packet, listener);
         } catch (Throwable ignored) {
         }
      }
      this.restoreHands();
   }

   private boolean waterBlocked() {
      if (!this.waterCheck.getCurrentValue() || mc.player == null) {
         return false;
      }
      return mc.player.isInWater() || mc.player.isSwimming();
   }

   private boolean scaffoldActive() {
      try {
         Module scaffold = Naven.getInstance().getModuleManager().getModule(Scaffold.class);
         return scaffold != null && scaffold.isEnabled();
      } catch (Throwable ignored) {
         return false;
      }
   }

   private void restoreHands() {
      if (this.swapPending) {
         this.sendSwap();
         this.swapPending = false;
      }
   }

   private boolean hasUsableBothHands() {
      ItemStack main = mc.player.getMainHandItem();
      ItemStack off = mc.player.getOffhandItem();
      if (main.isEmpty() || off.isEmpty()) {
         return false;
      }
      if (main.getItem() == off.getItem()) {
         return true;
      }
      return this.isConsumableAction(main.getUseAnimation())
              && this.isConsumableAction(off.getUseAnimation());
   }

   private void sendSwap() {
      NetworkUtils.sendPacketNoEvent(new ServerboundPlayerActionPacket(
              ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND, BlockPos.ZERO, Direction.DOWN));
   }

   private static void replay(Packet<?> packet, ClientPacketListener listener) {
      if (listener == null) {
         return;
      }
      ((Packet<? super ClientPacketListener>) packet).handle(listener);
   }

   private boolean isLiveWhileUsing(Packet<?> packet) {
      if (packet instanceof ClientboundEntityEventPacket entityEvent
              && entityEvent.getEventId() == 9
              && mc.level != null
              && entityEvent.getEntity(mc.level) == mc.player) {
         return true;
      }
      if (packet instanceof ClientboundKeepAlivePacket
              || packet instanceof ClientboundLoginPacket
              || packet instanceof ClientboundRespawnPacket
              || packet instanceof ClientboundDisconnectPacket
              || packet instanceof ClientboundLevelChunkWithLightPacket
              || packet instanceof ClientboundForgetLevelChunkPacket
              || packet instanceof ClientboundPlayerPositionPacket) {
         return true;
      }
      if (packet instanceof ClientboundSetEntityDataPacket data) {
         return data.id() == mc.player.getId();
      }
      if (packet instanceof ClientboundSetEntityMotionPacket motion) {
         return motion.getId() == mc.player.getId();
      }
      return packet instanceof ClientboundPlayerChatPacket
              || packet instanceof ClientboundSystemChatPacket
              || packet instanceof ClientboundDisguisedChatPacket
              || packet instanceof ClientboundSetDisplayObjectivePacket
              || packet instanceof ClientboundSetEquipmentPacket
              || packet instanceof ClientboundAddEntityPacket
              || packet instanceof ClientboundRemoveEntitiesPacket
              || packet instanceof ClientboundSetHealthPacket
              || packet instanceof ClientboundBossEventPacket
              || packet instanceof ClientboundSetObjectivePacket
              || packet instanceof ClientboundSetScorePacket
              || packet instanceof ClientboundSetTitleTextPacket
              || packet instanceof ClientboundSetSubtitleTextPacket
              || packet instanceof ClientboundSetTitlesAnimationPacket
              || packet instanceof ClientboundClearTitlesPacket
              || packet instanceof ClientboundMoveEntityPacket
              || packet instanceof ClientboundTeleportEntityPacket
              || packet instanceof ClientboundRotateHeadPacket
              || packet instanceof ClientboundDamageEventPacket
              || packet instanceof ClientboundSoundPacket
              || packet instanceof ClientboundSoundEntityPacket
              || packet instanceof ClientboundBundlePacket;
   }

   private boolean handleUseItem(ServerboundUseItemPacket packet) {
      if (this.buffering || this.waterBlocked()) {
         return false;
      }
      ItemStack stack = mc.player.getItemInHand(packet.getHand());
      if (CrossbowItem.isCharged(stack) || this.isStew(stack)) {
         return false;
      }
      ItemUseAnimation action = stack.getUseAnimation();
      if (!this.shouldApplyNoSlow(action)) {
         return false;
      }
      if (mc.hitResult != null && mc.hitResult.getType() != HitResult.Type.MISS) {
         return false;
      }
      this.holding = true;
      this.buffering = true;
      this.activeAction = action;
      this.holdCounter = 0;
      this.flushPending = false;
      this.buffered.clear();
      if (this.handSwap.getCurrentValue()
              && !(this.hasUsableBothHands() || action != ItemUseAnimation.EAT && action != ItemUseAnimation.DRINK)) {
         this.sendSwap();
         this.swapPending = true;
         InteractionHand opposite = packet.getHand() == InteractionHand.MAIN_HAND
                 ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
         NetworkUtils.sendPacketNoEvent(new ServerboundUseItemPacket(
                 opposite, packet.getSequence(), mc.player.getYRot(), mc.player.getXRot()));
         return true;
      }
      return false;
   }

   private boolean isConsumableAction(ItemUseAnimation action) {
      return action == ItemUseAnimation.EAT || action == ItemUseAnimation.DRINK
              || action == ItemUseAnimation.BOW || action == ItemUseAnimation.CROSSBOW;
   }

   @Override
   public void onEnable() {
      this.reset();
   }

   @Override
   public void onDisable() {
      this.flushNow();
      this.reset();
   }

   @EventTarget
   public void onRespawn(EventRespawn event) {
      this.flushNow();
      this.reset();
   }

   @EventTarget
   public void onRunTicks(EventRunTicks event) {
      if (event.getType() == EventType.PRE) {
         this.handlePreTick();
      } else if (event.getType() == EventType.POST) {
         this.handlePostTick();
      }
   }

   private void handlePreTick() {
      if (mc.player == null) {
         this.reset();
         return;
      }
      if (this.waterBlocked()) {
         if (this.holding || this.buffering) {
            this.flushNow();
         }
         return;
      }
      if (this.buffering && this.scaffoldActive()) {
         this.flushNow();
         return;
      }
      if (this.buffering && mc.player.getMainHandItem().is(Items.MILK_BUCKET)) {
         this.flushNow();
         return;
      }
      if (this.flushPending) {
         this.flushNow();
         this.flushPending = false;
      }
      if (!this.buffering) {
         if (this.swapPending && !mc.player.isUsingItem()) {
            this.restoreHands();
         }
         return;
      }
      this.holdCounter++;
      boolean ranged = this.activeAction == ItemUseAnimation.BOW
              || this.activeAction == ItemUseAnimation.CROSSBOW
              || this.activeAction == ItemUseAnimation.SPEAR;
      if (ranged && this.holdCounter >= HOLD_LIMIT_RANGED) {
         this.flushPending = true;
         mc.options.keyUse.setDown(false);
         return;
      }
      if (!mc.player.isUsingItem()) {
         this.flushPending = true;
         return;
      }
      if (this.holdCounter >= HOLD_LIMIT_BASE * 2) {
         this.flushPending = true;
         mc.options.keyUse.setDown(false);
      }
   }

   private void handlePostTick() {
      if (mc.player == null) {
         return;
      }
      if (!this.holding || !this.buffering || this.waterBlocked()) {
         return;
      }
      if (!mc.player.input.hasForwardImpulse()) {
         return;
      }
      if (!mc.player.isSprinting()) {
         mc.player.setSprinting(true);
      }
      if (sprintTriggerTimeField != null) {
         try {
            sprintTriggerTimeField.setInt(mc.player, 0);
         } catch (Throwable ignored) {
         }
      }
   }

   @EventTarget
   public void onPacket(EventPacket event) {
      if (event.getType() == EventType.RECEIVE) {
         if (mc.player == null || !this.buffering || this.waterBlocked()) {
            return;
         }
         Packet<?> packet = event.getPacket();
         if (this.isLiveWhileUsing(packet)) {
            return;
         }
         event.setCancelled(true);
         this.buffered.add(packet);
         return;
      }
      if (event.getType() == EventType.SEND) {
         if (mc.player == null || this.waterBlocked()) {
            return;
         }
         Packet<?> packet = event.getPacket();
         if (packet instanceof ServerboundPlayerActionPacket action) {
            if (action.getAction() == ServerboundPlayerActionPacket.Action.RELEASE_USE_ITEM && this.holding) {
               this.flushPending = true;
            }
            return;
         }
         if (packet instanceof ServerboundUseItemOnPacket) {
            if (this.buffering) {
               this.flushPending = true;
            }
            return;
         }
         if (packet instanceof ServerboundUseItemPacket use) {
            if (this.handleUseItem(use)) {
               event.setCancelled(true);
            }
         }
      }
   }

   @EventTarget
   public void onSlowdown(EventSlowdown event) {
      if (mc.player == null || this.waterBlocked()) {
         return;
      }
      ItemStack active = mc.player.getUseItem();
      if (active.isEmpty() || this.isStew(active)) {
         return;
      }
      if (!this.shouldApplyNoSlow(active.getUseAnimation())) {
         return;
      }
      event.setSlowdown(false);
      if (mc.player.input.hasForwardImpulse()) {
         mc.player.setSprinting(true);
      }
   }
}
