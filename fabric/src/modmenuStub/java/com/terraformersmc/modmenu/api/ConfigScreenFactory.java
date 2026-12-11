package com.terraformersmc.modmenu.api;

import net.minecraft.client.gui.screens.Screen;

/** Stub de compilation de l'API Mod Menu (non inclus dans le jar). */
@FunctionalInterface
public interface ConfigScreenFactory<S extends Screen> {
    S create(Screen parent);
}
