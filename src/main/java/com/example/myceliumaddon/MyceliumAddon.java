package com.example.myceliumaddon;

import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.systems.modules.Modules;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class MyceliumAddon extends MeteorAddon {
    public static final Logger LOG = LoggerFactory.getLogger("Mycelium Reclaimer");

    @Override
    public void onInitialize() {
        LOG.info("Initializing Mycelium Reclaimer");
        Modules.get().add(new MyceliumReclaimer());
    }

    @Override
    public String getPackage() {
        return "com.example.myceliumaddon";
    }
}
