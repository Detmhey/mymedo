
package com.danil.intro;

import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod(IntroAnimMod.MODID)
@Mod.EventBusSubscriber(
        modid = IntroAnimMod.MODID,
        value = Dist.CLIENT,
        bus = Mod.EventBusSubscriber.Bus.FORGE
)
public class IntroAnimMod {

    public static final String MODID = "introanim";

    private static boolean played = false;

    @SubscribeEvent
    public static void onScreenOpening(ScreenEvent.Opening event) {
        if (!played && event.getNewScreen() instanceof TitleScreen) {
            played = true;
            event.setNewScreen(new IntroScreen());
        }
    }
}
