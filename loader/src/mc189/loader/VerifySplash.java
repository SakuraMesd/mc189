package mc189.loader;

import java.io.File;

import org.lwjgl.opengl.GL11;

/** Проверка экрана загрузки без игры: вставки на месте, картинка рисуется в Pbuffer, состояние GL возвращается. */
final class VerifySplash {
    static int run() {
        int fail = 0;
        System.out.println("VERIFY: экран загрузки: вставок " + HookTransformer.injectedSplash + (HookTransformer.injectedSplash == 2 ? " — верно" : " — НЕВЕРНО"));
        if (HookTransformer.injectedSplash != 2) fail++;
        int[][] sizes = {{1280, 720}, {854, 480}, {800, 900}};
        org.lwjgl.opengl.Pbuffer pb;
        try {
            pb = new org.lwjgl.opengl.Pbuffer(1280, 900, new org.lwjgl.opengl.PixelFormat(8, 24, 0), null);
            pb.makeCurrent();
        } catch (Throwable t) {
            System.out.println("VERIFY: экран загрузки: картинку не снять (" + t + ") — пропуск");
            return fail;
        }
        try {
            Splash.load();
            long now = System.currentTimeMillis();
            for (int i = 0; i < sizes.length; i++) {
                int w = sizes[i][0], h = sizes[i][1];
                Splash.stage = i == 0 ? 2 : i == 1 ? 0 : 4;
                Splash.stageAt = now - 1500;
                Splash.shown = 0;
                for (int k = 0; k < 30; k++) Splash.progress(now);
                GL11.glDisable(GL11.GL_TEXTURE_2D);
                GL11.glEnable(GL11.GL_DEPTH_TEST);
                GL11.glColor4f(1, 0, 0, 1);
                GL11.glViewport(0, 0, 33, 44);
                long t = System.nanoTime();
                Splash.draw(w, h, 1, now);
                GL11.glFinish();
                long us = (System.nanoTime() - t) / 1000;
                boolean back = GL11.glIsEnabled(GL11.GL_DEPTH_TEST) && !GL11.glIsEnabled(GL11.GL_TEXTURE_2D) && !GL11.glIsEnabled(GL11.GL_BLEND)
                        && GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D) == 0 && GL11.glGetInteger(GL11.GL_MODELVIEW_STACK_DEPTH) == 1 && GL11.glGetError() == 0;
                java.nio.ByteBuffer buf = org.lwjgl.BufferUtils.createByteBuffer(w * h * 4);
                GL11.glReadPixels(0, 0, w, h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
                java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB);
                java.util.Set<Integer> colors = new java.util.HashSet<Integer>();
                for (int y = 0; y < h; y++)
                    for (int x = 0; x < w; x++) {
                        int o = ((h - 1 - y) * w + x) * 4, c = (buf.get(o) & 255) << 16 | (buf.get(o + 1) & 255) << 8 | (buf.get(o + 2) & 255);
                        img.setRGB(x, y, c);
                        colors.add(c);
                    }
                javax.imageio.ImageIO.write(img, "png", new File(net.minecraft.launchwrapper.Launch.minecraftHome, "splash-test-" + i + ".png"));
                boolean ok = back && colors.size() > 1000;
                System.out.println("VERIFY: экран загрузки " + w + "×" + h + ": цветов " + colors.size() + ", кадр " + us + " мкс, состояние GL " + (back ? "вернулось" : "ИСПОРЧЕНО") + (ok ? " — верно" : " — НЕВЕРНО"));
                if (!ok) fail++;
            }
        } catch (Throwable t) {
            System.out.println("VERIFY: экран загрузки: " + t + " — НЕВЕРНО");
            t.printStackTrace(System.out);
            fail++;
        } finally {
            Splash.stage = 0;
            Splash.shown = 0;
            pb.destroy();
        }
        return fail;
    }

    private VerifySplash() {}
}
