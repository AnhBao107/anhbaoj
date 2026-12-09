package com.example.autofish;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.item.Items;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;

import java.nio.ByteBuffer;

public class AutoFishMinigameClient implements ClientModInitializer {

    private static KeyBinding toggleKey;
    private static boolean enabled = false;

    private static long hitCooldownMs = 260;
    private static long recastDelayMs = 650;
    private static final long CAST_INTERVAL_MS = 1200;
    private static int yOffset1080p = 20;

    private long lastHitTime = 0;
    private long lastCastTime = 0;
    private long lastCompletedTime = 0;
    private boolean sawMinigameActive = false;

    @Override
    public void onInitializeClient() {
        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.autofish_minigame.toggle",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_R,
                "category.autofish_minigame"
        ));

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            dispatcher.register(ClientCommandManager.literal("autofish")
                    .then(ClientCommandManager.literal("toggle")
                            .executes(ctx -> {
                                enabled = !enabled;
                                ctx.getSource().sendFeedback(Text.literal("[AutoFish] Trang thai: " + (enabled ? "BAT" : "TAT")));
                                return 1;
                            }))
                    .then(ClientCommandManager.literal("yoffset")
                            .then(ClientCommandManager.argument("pixels", IntegerArgumentType.integer(-400, 400))
                                    .executes(ctx -> {
                                        yOffset1080p = IntegerArgumentType.getInteger(ctx, "pixels");
                                        ctx.getSource().sendFeedback(Text.literal("[AutoFish] Da dat Y-Offset = " + yOffset1080p));
                                        return 1;
                                    })))
                    .then(ClientCommandManager.literal("cooldown")
                            .then(ClientCommandManager.argument("ms", IntegerArgumentType.integer(100, 1500))
                                    .executes(ctx -> {
                                        hitCooldownMs = IntegerArgumentType.getInteger(ctx, "ms");
                                        ctx.getSource().sendFeedback(Text.literal("[AutoFish] Da dat Cooldown = " + hitCooldownMs + "ms"));
                                        return 1;
                                    })))
            );
        });

        ClientTickEvents.END_CLIENT_TICK.register(this::onClientTick);
    }

    private void onClientTick(MinecraftClient client) {
        while (toggleKey.wasPressed()) {
            enabled = !enabled;
            if (client.player != null) {
                client.player.sendMessage(
                        Text.literal("[AutoFish] Trang thai: " + (enabled ? "BAT" : "TAT")),
                        true
                );
            }
        }

        if (!enabled || client.player == null || client.world == null || client.interactionManager == null) {
            return;
        }

        client.options.pauseOnLostFocus = false;

        if (!isHoldingFishingRod(client)) {
            return;
        }

        long now = System.currentTimeMillis();
        MinigameScanResult scan = scanMinigameBar(client);

        if (scan.minigameDetected) {
            sawMinigameActive = true;
            if (scan.indicatorOnGreen && (now - lastHitTime) >= hitCooldownMs) {
                rightClickRod(client);
                lastHitTime = now;
                lastCompletedTime = now;
            }
        } else {
            if (sawMinigameActive) {
                if ((now - lastCompletedTime) >= recastDelayMs && (now - lastCastTime) >= CAST_INTERVAL_MS) {
                    rightClickRod(client);
                    lastCastTime = now;
                    sawMinigameActive = false;
                }
            } else if (client.player.fishHook == null && (now - lastCastTime) >= CAST_INTERVAL_MS) {
                rightClickRod(client);
                lastCastTime = now;
            }
        }
    }

    private boolean isHoldingFishingRod(MinecraftClient client) {
        return client.player.getMainHandStack().isOf(Items.FISHING_ROD)
                || client.player.getOffHandStack().isOf(Items.FISHING_ROD);
    }

    private void rightClickRod(MinecraftClient client) {
        Hand hand = client.player.getMainHandStack().isOf(Items.FISHING_ROD) ? Hand.MAIN_HAND : Hand.OFF_HAND;
        client.interactionManager.interactItem(client.player, hand);
        client.player.swingHand(hand);
    }

    private MinigameScanResult scanMinigameBar(MinecraftClient client) {
        int fbWidth = client.getFramebuffer().textureWidth;
        int fbHeight = client.getFramebuffer().textureHeight;
        if (fbWidth <= 0 || fbHeight <= 0) {
            return new MinigameScanResult(false, false);
        }

        float scaleY = fbHeight / 1080.0f;
        int scanWidth = Math.max(1, (int) (fbWidth * 0.65));
        int scanHeight = Math.max(1, Math.min(fbHeight, (int) (48 * scaleY)));
        int startX = Math.max(0, (fbWidth - scanWidth) / 2);
        int startY = Math.max(0, Math.min(fbHeight - scanHeight, (fbHeight - scanHeight) / 2 + (int) (yOffset1080p * scaleY)));

        ByteBuffer buffer = ByteBuffer.allocateDirect(scanWidth * scanHeight * 4);

        RenderSystem.recordRenderCall(() -> {
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
            GL11.glReadPixels(startX, startY, scanWidth, scanHeight, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buffer);
        });

        boolean[] greenCol = new boolean[scanWidth];
        boolean[] highlightCol = new boolean[scanWidth];
        int totalGreenCols = 0;
        int totalCyanOrBlueCols = 0;
        int totalHighlightCols = 0;

        for (int x = 0; x < scanWidth; x++) {
            int greenInCol = 0;
            int blueInCol = 0;
            int whiteBorderInCol = 0;

            for (int y = 0; y < scanHeight; y++) {
                int idx = (y * scanWidth + x) * 4;
                int r = buffer.get(idx) & 0xFF;
                int g = buffer.get(idx + 1) & 0xFF;
                int b = buffer.get(idx + 2) & 0xFF;

                if (g > 140 && (g - r > 40) && (g - b > 20)) {
                    greenInCol++;
                }
                if (b > 170 && g > 150 && (b - r > 50)) {
                    blueInCol++;
                }
                if (r > 220 && g > 220 && b > 210) {
                    whiteBorderInCol++;
                }
            }

            if (greenInCol >= 4) {
                greenCol[x] = true;
                totalGreenCols++;
            }
            if (blueInCol >= 4) {
                totalCyanOrBlueCols++;
            }
            if (whiteBorderInCol >= 10) {
                highlightCol[x] = true;
                totalHighlightCols++;
            }
        }

        boolean barPresent = (totalGreenCols >= 8) && (totalCyanOrBlueCols >= 30) && (totalHighlightCols >= 2);
        if (!barPresent) {
            return new MinigameScanResult(false, false);
        }

        boolean overlap = false;
        for (int x = 0; x < scanWidth; x++) {
            if (greenCol[x]) {
                int from = Math.max(0, x - 4);
                int to = Math.min(scanWidth - 1, x + 4);
                for (int k = from; k <= to; k++) {
                    if (highlightCol[k]) {
                        overlap = true;
                        break;
                    }
                }
            }
            if (overlap) break;
        }

        return new MinigameScanResult(true, overlap);
    }

    private record MinigameScanResult(boolean minigameDetected, boolean indicatorOnGreen) {
    }
}
