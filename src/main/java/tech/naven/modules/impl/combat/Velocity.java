package tech.naven.modules.impl.combat;

import tech.naven.Naven;
import tech.naven.events.api.EventTarget;
import tech.naven.events.api.types.EventType;
import tech.naven.events.impl.EventHandlePacket;
import tech.naven.events.impl.EventMoveInput;
import tech.naven.events.impl.EventPositionItem;
import tech.naven.events.impl.EventRender2D;
import tech.naven.events.impl.EventRespawn;
import tech.naven.events.impl.EventRunTicks;
import tech.naven.modules.Category;
import tech.naven.modules.Module;
import tech.naven.modules.ModuleInfo;
import tech.naven.modules.impl.move.NoSlow;
import tech.naven.utils.ChatUtils;
import tech.naven.utils.PacketUtils;
import tech.naven.utils.RenderUtils;
import tech.naven.utils.SmoothAnimationTimer;
import tech.naven.utils.Vector2f;
import tech.naven.utils.network.ServerPacketManager;
import tech.naven.utils.rotation.Rotation;
import tech.naven.utils.rotation.RotationManager;
import tech.naven.utils.rotation.RotationUtils;
import tech.naven.values.ValueBuilder;
import tech.naven.values.impl.BooleanValue;
import tech.naven.values.impl.FloatValue;
import java.awt.Color;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundSwingPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.util.Mth;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

@ModuleInfo(
   name = "Velocity",
   description = "Reduce KnockBack",
   category = Category.COMBAT
)
public class Velocity extends Module {
   public final BooleanValue debugHud = ValueBuilder.create(this, "Delay HUD").setDefaultBooleanValue(false).build().getBooleanValue();
   public final BooleanValue fireballCooldown = ValueBuilder.create(this, "Fireball Cooldown").setDefaultBooleanValue(true).build().getBooleanValue();
   public final BooleanValue modernCombat = ValueBuilder.create(this, "1.9+").setDefaultBooleanValue(false).build().getBooleanValue();
   public final BooleanValue testFull = ValueBuilder.create(this, "Test Mode").setDefaultBooleanValue(true).build().getBooleanValue();
   public final BooleanValue delayTillGround = ValueBuilder.create(this, "Delay Till Ground").setDefaultBooleanValue(false).build().getBooleanValue();
   public final FloatValue targetMotion = ValueBuilder.create(this, "Target Motion")
      .setDefaultFloatValue(0.15F)
      .setFloatStep(0.05F)
      .setMinFloatValue(0.05F)
      .setMaxFloatValue(0.5F)
      .build()
      .getFloatValue();
   public final BooleanValue multiTargetFix = ValueBuilder.create(this, "Multi Target").setDefaultBooleanValue(true).build().getBooleanValue();
   public final FloatValue releaseDistance = ValueBuilder.create(this, "Release Distance")
      .setDefaultFloatValue(1.6F)
      .setFloatStep(0.1F)
      .setMinFloatValue(0.1F)
      .setMaxFloatValue(3.0F)
      .build()
      .getFloatValue();

   public static boolean gotKB;
   public boolean jump;
   int coolDownTicks;
   static int attack;
   Entity target;
   Vec3 motion = Vec3.ZERO;
   ClientboundSetEntityMotionPacket kbPacket = null;
   private int aimSkipTicks;

   private static final int mainColor = new Color(150, 45, 45, 255).getRGB();
   private final SmoothAnimationTimer progress = new SmoothAnimationTimer(0.0F, 0.2F);
   private boolean progressActive;
   private boolean inDelayWindow;

   @Override
   public void onEnable() {
      this.reset();
   }

   @Override
   public void onDisable() {
      this.reset();
      if (ServerPacketManager.deSyncing && !NoSlow.isDesyncing()) {
         ServerPacketManager.reset(false);
      }
      this.inDelayWindow = false;
   }

   @EventTarget
   public void onWorld(EventRespawn event) {
      this.target = null;
      this.coolDownTicks = 0;
      gotKB = false;
      attack = 0;
      this.jump = false;
      this.kbPacket = null;
      this.aimSkipTicks = 0;
      this.inDelayWindow = false;
      ServerPacketManager.stop();
   }

   public void reset() {
      if (gotKB) {
         this.target = null;
         if (!NoSlow.isDesyncing()) {
            ServerPacketManager.reset(false);
         }

         gotKB = false;
         attack = 0;
         this.jump = false;
         this.kbPacket = null;
         this.aimSkipTicks = 0;
         this.inDelayWindow = false;
         this.cancelProgressBar();
      }
   }

   @EventTarget(4)
   public void onPacket(EventHandlePacket event) {
      if (mc.player == null || mc.level == null) {
         return;
      }

      boolean cancelled = event.isCancelled();
      Packet<ClientGamePacketListener> packet = event.getPacket();

      if (packet instanceof ClientboundSetEntityMotionPacket wrapper
         && wrapper.getId() == mc.player.getId()
         && this.coolDownTicks <= 0
         && this.shouldReduce(wrapper)
         && !NoSlow.isDesyncing()) {
         gotKB = true;
         this.kbPacket = wrapper;
         this.motion = wrapper.getMovement();
         this.inDelayWindow = true;
         if (!ServerPacketManager.deSyncing) {
            ServerPacketManager.setup();
         }
      }

      if (packet instanceof ClientboundPlayerPositionPacket && gotKB) {
         if (false) {
            this.warning("Flag Detected");
         }

         this.coolDownTicks = 2;
      }

      if (!cancelled && ServerPacketManager.onPacket(packet, mc.getConnection())) {
         event.setCancelled(true);
      }
   }

   private boolean shouldReduce(ClientboundSetEntityMotionPacket packet) {
      Vec3 movement = packet.getMovement();
      return this.aura().isEnabled()
         && !mc.player.isUsingItem()
         && new Vec3(movement.x, 0.0, movement.z).length() >= (double)this.targetMotion.getCurrentValue();
   }

   @EventTarget(3)
   public void onRotation(EventRunTicks event) {
      if (event.getType() != EventType.PRE) {
         return;
      }

      if (mc.player == null) {
         this.reset();
      } else if (this.coolDownTicks > 0) {
         this.coolDownTicks--;
         this.reset();
      } else {
         if (gotKB) {
            if (ServerPacketManager.deSyncing) {
               if (this.debugHud.getCurrentValue()) {
                  this.progressActive = true;
                  this.progress.target = Mth.clamp((float)ServerPacketManager.deSyncTick / 40.0F * 100.0F, 0.0F, 100.0F);
               }

               if (ServerPacketManager.deSyncTick >= 40) {
                  if (false) {
                     this.error("Time Out!");
                  }

                  this.reset();
               }

               if (this.aura().target == null) {
                  this.reset();
                  if (false) {
                     this.error("Reset, reason: aura no target.");
                  }

                  return;
               }

               if ((this.ready() || this.multiTargetFix.getCurrentValue() && Aura.targets.size() > 1) && this.checkAsyncTargets()) {
                  int tick = ServerPacketManager.deSyncTick;
                  if (this.testFull.getCurrentValue()) {
                     ServerPacketManager.releaseUntil(packet -> false, false);
                  } else {
                     ServerPacketManager.reset(false);
                  }

                  gotKB = false;
                  this.kbPacket = null;
                  this.inDelayWindow = false;
                  this.cancelProgressBar();
                  double strength = new Vec3(mc.player.getDeltaMovement().x, 0.0, mc.player.getDeltaMovement().z).length();
                  attack = this.calcAttacks(strength) + 1;
               if (attack > 0) {
                  this.setServerSprint(false);
               }
                  if (false) {
                     this.info("Sync, ticks used: " + tick + " calculated attacks: " + attack + ".");
                  }
               }
            } else {
               this.reset();
               if (false) {
                  this.error("Reset, reason: not desyncing.");
               }
            }
         }

         if (gotKB && attack > 0) {
            mc.options.keySprint.setDown(true);
         }
      }
   }

   @EventTarget(4)
   public void onInput(EventRunTicks event) {
      if (event.getType() != EventType.PRE) {
         return;
      }
      if (mc.player == null) {
         return;
      }

      if (this.coolDownTicks <= 0) {
         if (gotKB
            && ServerPacketManager.deSyncing
            && this.ready()
            && this.aura().target != null
            && this.inRaycast(Aura.target)
            && RotationUtils.getClosestPoint(mc.player.getEyePosition(), Aura.target.getBoundingBox())
                  .distanceTo(mc.player.getEyePosition())
               <= (double)this.releaseDistance.getCurrentValue()) {
            int tick = ServerPacketManager.deSyncTick;
            if (this.testFull.getCurrentValue()) {
               ServerPacketManager.releaseUntil(packet -> packet == this.kbPacket, false);
            } else {
               ServerPacketManager.reset(false);
            }

            gotKB = false;
            this.kbPacket = null;
            this.inDelayWindow = false;
            this.cancelProgressBar();
            double strength = new Vec3(mc.player.getDeltaMovement().x, 0.0, mc.player.getDeltaMovement().z).length();
            attack = this.calcAttacks(strength) + 1;
               if (attack > 0) {
                  this.setServerSprint(false);
               }
            if (false) {
               this.info("Sync, ticks used: " + tick + " calculated attacks: " + attack + ".");
            }
         }

         if (attack > 0) {
            Entity aimTarget = this.target != null ? this.target : this.findTarget();
            this.target = aimTarget;

            if (aimTarget == null || !this.serverAimValid(aimTarget)) {
               if (++this.aimSkipTicks > 5) {
                  this.aimSkipTicks = 0;
                  attack--;
               }

               return;
            }

            this.aimSkipTicks = 0;
            attack--;
            if (this.modernCombat.getCurrentValue()) {
               this.runReduceModern();
            } else {
               this.runReduce(1);
               this.jump = true;
            }
         }
      }
   }

   private Entity findTarget() {
      return this.aura().target != null && this.inRaycast(Aura.target) ? Aura.target : null;
   }

   private boolean serverAimValid(Entity entity) {
      if (entity == null) {
         return false;
      }

      if (mc.player.getEyePosition() == null) {
         return true;
      }

      Rotation rotation;
      if (Aura.rotation != null) {
         rotation = this.currentRotation();
      } else {
         rotation = new Rotation(mc.player.getYRot(), mc.player.getXRot());
      }

      if (rotation == null) {
         return true;
      }

      double range = Math.max(3.0, (double)this.releaseDistance.getCurrentValue() + 1.0);
      return RotationUtils.didHitEntity(rotation.getYaw(), rotation.getPitch(), range, entity);
   }

   private boolean inRaycast(Entity entity) {
      if (entity == null) {
         return false;
      }

      Rotation rotation = this.currentRotation();
      if (rotation == null) {
         return false;
      }

      return RotationUtils.didHitEntity(rotation.getYaw(), rotation.getPitch(), (double)this.aura().getAimRange(), entity) && mc.screen == null;
   }

   private Rotation currentRotation() {
      if (Aura.rotation != null) {
         return new Rotation(Aura.rotation.x, Aura.rotation.y);
      }

      if (mc.player != null) {
         return new Rotation(mc.player.getYRot(), mc.player.getXRot());
      }

      return null;
   }

   @EventTarget(4)
   public void onItemUse(EventPositionItem event) {
      if (this.fireballCooldown.getCurrentValue()
         && !event.isCancelled()
         && event.getPacket() instanceof ServerboundUseItemPacket
         && mc.player != null
         && (mc.player.getOffhandItem().is(Items.FIRE_CHARGE) || mc.player.getMainHandItem().is(Items.FIRE_CHARGE))) {
         this.coolDownTicks = 10;
      }
   }

   private boolean checkAsyncTargets() {
      Aura aura = this.aura();
      if (aura.target != null) {
         for (Entity entity : mc.level.entitiesForRendering()) {
            if (entity instanceof Player) {
               AABB box = entity.getBoundingBox();
               if (aura.isValidTarget(entity)
                  && RotationUtils.getClosestPoint(mc.player.getEyePosition(), box).distanceTo(mc.player.getEyePosition())
                     <= (double)this.releaseDistance.getCurrentValue()) {
                  Rotation rotTo = new Rotation(mc.player.getEyePosition(), RotationUtils.getClosestPoint(mc.player.getEyePosition(), box));
                  if (RotationUtils.rayHitsBox(rotTo.getYaw(), rotTo.getPitch(), 3.0, box)) {
                     Aura.targets.add(entity);
                     Aura.target = entity;
                     Aura.rotation = new Vector2f(rotTo.getYaw(), rotTo.getPitch());
                     RotationManager.setRotations(Aura.rotation);
                     return true;
                  }
               }
            }
         }
      }

      return false;
   }

   public void runReduce(int times) {
      if (attack <= 0) {
         this.setServerSprint(true);
      }

      if (attack == 0 && this.testFull.getCurrentValue() && !gotKB) {
         if (false) {
            this.info("Hit complete.");
         }

         ServerPacketManager.reset(false);
      }

      if (times <= 0) {
         this.target = null;
      } else {
         if (this.target == null) {
            this.target = this.findTarget();
         }

         if (this.target != null) {
            if (mc.player.isSprinting()) {
               PacketUtils.sendPacket(ServerboundInteractPacket.createAttackPacket(this.target, mc.player.isShiftKeyDown()));
               Vec3 movement = mc.player.getDeltaMovement();
               mc.player.setDeltaMovement(movement.x * 0.6, movement.y, movement.z * 0.6);
               mc.player.swing(InteractionHand.MAIN_HAND);
               if (false) {
                  this.info("Reduce.");
               }
            } else {
               ChatUtils.addChatMessage("§c[Velocity] not sprinting.");
            }

            this.target = null;
         } else {
            Entity auraTarget = this.aura().target;
            double dist = auraTarget == null
               ? -1.0
               : RotationUtils.getClosestPoint(mc.player.getEyePosition(), auraTarget.getBoundingBox()).distanceTo(mc.player.getEyePosition());
            ChatUtils.addChatMessage("§c[Velocity] target is null. dist: " + dist);
         }
      }
   }

   private void runReduceModern() {
      if (attack <= 0) {
         this.setServerSprint(true);
      }

      if (this.target == null) {
         this.target = this.findTarget();
      }

      if (this.target == null) {
         return;
      }

      if (mc.player.getAttackStrengthScale(0.0F) < 1.0F) {
         attack = 1;
      } else {
         PacketUtils.sendPacket(ServerboundInteractPacket.createAttackPacket(this.target, false));
         PacketUtils.sendPacket(new ServerboundSwingPacket(InteractionHand.MAIN_HAND));
         Vec3 movement = mc.player.getDeltaMovement();
         mc.player.setDeltaMovement(movement.x * 0.6, movement.y, movement.z * 0.6);
         if (false) {
            this.info("1.9+ Reduced!");
         }

         this.target = null;
      }
   }

   @EventTarget
   public void onMove(EventMoveInput event) {
      if (mc.screen == null && (gotKB && ServerPacketManager.deSyncing || attack > 0)) {
         event.setForward(1.0F);
         event.setStrafe(0.0F);
         mc.options.keySprint.setDown(true);
         if (!mc.player.isSprinting()) {
            mc.player.setSprinting(true);
         }
      }

      if (attack > 0) {
         this.jump = false;
         event.setJump(false);
      }
   }

   @EventTarget(0)
   public void onClientTick(EventRunTicks event) {
      if (event.getType() == EventType.PRE) {
         ServerPacketManager.onTick();
      } else {
         ServerPacketManager.postTick();
      }
   }

   @EventTarget
   public void onRender2D(EventRender2D event) {
      if (!this.progressActive) {
         return;
      }

      if (!this.debugHud.getCurrentValue()) {
         this.progressActive = false;
         return;
      }

      int x = mc.getWindow().getGuiScaledWidth() / 2 - 50;
      int y = mc.getWindow().getGuiScaledHeight() / 2 + 15;
      this.progress.update(true);
      RenderUtils.drawRoundedRect(event.getGuiGraphics(), (float)x, (float)y, 100.0F, 5.0F, 2.0F, Integer.MIN_VALUE);
      RenderUtils.drawRoundedRect(event.getGuiGraphics(), (float)x, (float)y, this.progress.value, 5.0F, 2.0F, mainColor);
   }

   private void cancelProgressBar() {
      this.progressActive = false;
      this.progress.target = 0.0F;
      this.progress.value = 0.0F;
   }

   private int calcAttacks(double strength) {
      if (strength < (double)this.targetMotion.getCurrentValue()) {
         return -1;
      } else {
         for (int i = 0; i < 8; i++) {
            strength *= 0.6;
            if (strength < (double)this.targetMotion.getCurrentValue()) {
               return i;
            }
         }

         return 8;
      }
   }

   private boolean ready() {
      if (mc.player == null) {
         return false;
      } else {
         return mc.player.isUsingItem() ? false : this.checkSprint() && (mc.player.onGround() || !this.delayTillGround.getCurrentValue());
      }
   }

   private boolean checkSprint() {
      return mc.player.isSprinting();
   }

   public boolean isInDelayWindow() {
      return this.inDelayWindow;
   }

   private void setServerSprint(boolean sprinting) {
      if (mc.getConnection() == null || mc.player == null) {
         return;
      }

      mc.getConnection().send(new ServerboundPlayerCommandPacket(mc.player, sprinting ? ServerboundPlayerCommandPacket.Action.START_SPRINTING : ServerboundPlayerCommandPacket.Action.STOP_SPRINTING));
   }

   private Aura aura() {
      return (Aura)Naven.getInstance().getModuleManager().getModule(Aura.class);
   }

   private void info(String message) {
      ChatUtils.addChatMessage("§7[Velocity] §f" + message);
   }

   private void warning(String message) {
      ChatUtils.addChatMessage("§7[Velocity] §e" + message);
   }

   private void error(String message) {
      ChatUtils.addChatMessage("§7[Velocity] §c" + message);
   }
}
