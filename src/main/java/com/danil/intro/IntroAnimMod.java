package com.danil.intro;

import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.RegistryObject;

@Mod(IntroAnimMod.MODID)
@Mod.EventBusSubscriber(
        modid = IntroAnimMod.MODID,
        value = Dist.CLIENT,
        bus = Mod.EventBusSubscriber.Bus.FORGE
)
public class IntroAnimMod {

    public static final String MODID = "introanim";

    private static boolean introPlayed = false;

    public static final DeferredRegister<SoundEvent> SOUNDS =
            DeferredRegister.create(Registries.SOUND_EVENT, MODID);

    public static final RegistryObject<SoundEvent> INTRO_SOUND =
            SOUNDS.register(
                    "intro",
                    () -> SoundEvent.createVariableRangeEvent(
                            new ResourceLocation(MODID, "intro")
                    )
            );

    public IntroAnimMod() {
        SOUNDS.register(FMLJavaModLoadingContext.get().getModEventBus());
    }

    @SubscribeEvent
    public static void onScreenOpening(ScreenEvent.Opening event) {

        if (!introPlayed && event.getNewScreen() instanceof TitleScreen) {
            introPlayed = true;
            event.setNewScreen(new IntroScreen());
        }
    }
}
