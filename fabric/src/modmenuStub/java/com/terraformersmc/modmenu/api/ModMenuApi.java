package com.terraformersmc.modmenu.api;

/** Stub de compilation de l'API Mod Menu (non inclus dans le jar ; Mod Menu fournit la vraie classe). */
public interface ModMenuApi {
    default ConfigScreenFactory<?> getModConfigScreenFactory() { return parent -> null; }
}
