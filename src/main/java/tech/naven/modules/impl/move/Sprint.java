package tech.naven.modules.impl.move;

import tech.naven.events.api.EventTarget;
import tech.naven.events.api.types.EventType;
import tech.naven.events.impl.EventAttack;
import tech.naven.events.impl.EventSprint;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import tech.naven.modules.Category;
import tech.naven.modules.Module;
import tech.naven.modules.ModuleInfo;

@ModuleInfo(
   name = "Sprint",
   description = "Automatically sprints",
   category = Category.MOVEMENT
)
public class Sprint extends Module {
   private int sprintCooldown;

   @EventTarget
   public void onAttack(EventAttack event) {
      if (mc.player == null) {
         return;
      }

      if (event.getType() != EventType.PRE) {
         return;
      }

      this.sprintCooldown = 3;
      mc.options.keySprint.setDown(false);
      mc.player.setSprinting(false);
      if (mc.getConnection() != null) {
         mc.getConnection().send(new ServerboundPlayerCommandPacket(mc.player, ServerboundPlayerCommandPacket.Action.STOP_SPRINTING));
      }
   }

   @EventTarget
   public void onSprint(EventSprint event) {
      if (mc.player == null || mc.screen != null) {
         return;
      }

      if (this.sprintCooldown > 0) {
         this.sprintCooldown--;
         mc.options.keySprint.setDown(false);
         return;
      }

      mc.options.toggleSprint().set(false);
      mc.options.keySprint.setDown(true);
   }

   @Override
   public void onDisable() {
      boolean physicallyDown = com.mojang.blaze3d.platform.InputConstants.isKeyDown(
         mc.getWindow(), mc.options.keySprint.getKey().getValue()
      );
      mc.options.keySprint.setDown(physicallyDown);
   }
}